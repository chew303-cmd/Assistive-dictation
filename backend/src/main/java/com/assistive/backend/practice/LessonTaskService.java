package com.assistive.backend.practice;

import com.assistive.backend.practice.PracticeService.AnswerResult;
import com.assistive.backend.practice.TextbookCatalogService.LessonMeta;
import com.assistive.backend.practice.TextbookCatalogService.WordRow;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 网页发起按课听写，设备来领。判分仍走 PracticeService。语文和「只念不答」不收语音作答。
 * 每一轮同时留下一份待拍照批改的词语清单。
 */
@Service
@Transactional
public class LessonTaskService {
    static final String READ_ONLY = "READ_ONLY";
    static final String VOICE = "VOICE";
    private static final String PENDING = "PENDING";
    private static final String PLAYING = "PLAYING";
    private static final String PAUSED = "PAUSED";
    private static final String FINISHED = "FINISHED";
    private static final String CANCELLED = "CANCELLED";
    private static final Set<String> OPEN = Set.of(PENDING, PLAYING, PAUSED);
    private static final Set<String> COMMANDS = Set.of("PAUSE", "RESUME", "REPEAT", "FINISH");
    private static final Set<String> EVENTS = Set.of("word_played", "paused", "resumed", "repeated", "finished");
    private static final String UNCLASSIFIED = "unclassified";

    private final JdbcClient jdbc;
    private final TextbookCatalogService textbooks;
    private final DeviceBindingService bindings;
    private final PracticeService practice;

    public LessonTaskService(JdbcClient jdbc, TextbookCatalogService textbooks, DeviceBindingService bindings,
                             PracticeService practice) {
        this.jdbc = jdbc;
        this.textbooks = textbooks;
        this.bindings = bindings;
        this.practice = practice;
    }

    public TaskView start(long userId, long lessonId, String requestedMode) {
        LessonMeta lesson = textbooks.meta(lessonId);
        List<WordRow> words = textbooks.words(lessonId);
        if (words.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这一课的词语表是空的，先核对教材后再听写");
        }
        String mode = modeOf(lesson.subjectCode(), requestedMode);
        var binding = bindings.current(userId);
        if (!binding.bound() || binding.deviceId() == null || binding.deviceId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "当前账号还没有绑定小智设备。请先打开「设备绑定」，填上设备 ID，再开始听写。");
        }
        long active = jdbc.sql("""
                SELECT COUNT(*) FROM lesson_task
                WHERE user_id = :userId AND status IN ('PENDING', 'PLAYING', 'PAUSED')
                """).param("userId", userId).query(Long.class).single();
        if (active > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已经有一轮按课听写还没结束");
        }
        long sessionId = createSession(userId, lesson, mode, words);
        LocalDateTime now = now();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO lesson_task
                    (user_id, device_id, lesson_id, session_id, subject_code, mode, status,
                     current_index, played_count, command, textbook_label, created_at, updated_at)
                VALUES
                    (:userId, :deviceId, :lessonId, :sessionId, :subject, :mode, 'PENDING',
                     0, 0, 'NONE', :label, :now, :now)
                """).param("userId", userId).param("deviceId", binding.deviceId()).param("lessonId", lessonId)
                .param("sessionId", sessionId).param("subject", lesson.subjectCode()).param("mode", mode)
                .param("label", lesson.textbookLabel()).param("now", now).update(key, "id");
        long taskId = key.getKey().longValue();
        jdbc.sql("""
                INSERT INTO grading_sheet (task_id, session_id, user_id, lesson_id, status, created_at)
                VALUES (:taskId, :sessionId, :userId, :lessonId, 'AWAITING_PHOTO', :now)
                """).param("taskId", taskId).param("sessionId", sessionId).param("userId", userId)
                .param("lessonId", lessonId).param("now", now).update();
        return view(taskId);
    }

    @Transactional(readOnly = true)
    public TaskView task(long userId, long taskId) {
        TaskRow row = owned(userId, taskId);
        return view(row);
    }

    @Transactional(readOnly = true)
    public TaskView current(long userId) {
        return jdbc.sql("""
                SELECT id FROM lesson_task
                WHERE user_id = :userId AND status IN ('PENDING', 'PLAYING', 'PAUSED')
                ORDER BY id DESC LIMIT 1
                """).param("userId", userId).query(Long.class).optional().map(this::view).orElse(null);
    }

    @Transactional(readOnly = true)
    public List<TaskSummary> history(long userId) {
        return jdbc.sql("""
                SELECT t.id, t.session_id, t.textbook_label, t.mode, t.status, t.played_count,
                       (SELECT COUNT(*) FROM textbook_word w WHERE w.lesson_id = t.lesson_id) AS word_count,
                       g.status AS grading_status, t.created_at
                FROM lesson_task t
                LEFT JOIN grading_sheet g ON g.task_id = t.id
                WHERE t.user_id = :userId
                ORDER BY t.id DESC LIMIT 30
                """).param("userId", userId).query(HistoryRow.class).list().stream()
                .map(row -> new TaskSummary(id(row.id()), id(row.sessionId()), row.textbookLabel(), row.mode(),
                        row.status(), row.playedCount(), row.wordCount(),
                        row.gradingStatus() == null ? "" : row.gradingStatus(), time(row.createdAt())))
                .toList();
    }

    public TaskView command(long userId, long taskId, String action) {
        String command = action == null ? "" : action.strip().toUpperCase(Locale.ROOT);
        if (!COMMANDS.contains(command)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不认识这个操作");
        }
        TaskRow row = owned(userId, taskId);
        if (!OPEN.contains(row.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这轮听写已经结束");
        }
        String status = switch (command) {
            case "PAUSE" -> PAUSED;
            case "RESUME" -> PLAYING;
            case "FINISH" -> FINISHED;
            default -> row.status();
        };
        LocalDateTime now = now();
        jdbc.sql("""
                UPDATE lesson_task
                SET command = :command, status = :status, updated_at = :now,
                    finished_at = CASE WHEN :status = 'FINISHED' THEN :now ELSE finished_at END
                WHERE id = :id
                """).param("command", command).param("status", status).param("now", now).param("id", taskId).update();
        if (FINISHED.equals(status)) {
            completeSession(row.sessionId(), now);
        }
        return view(taskId);
    }

    @Transactional(readOnly = true)
    public TaskView nextForDevice(String deviceId) {
        String key = deviceKey(deviceId);
        if (key.isEmpty()) {
            return null;
        }
        return jdbc.sql("""
                SELECT id FROM lesson_task
                WHERE device_id = :deviceId AND (
                    status IN ('PENDING', 'PLAYING', 'PAUSED')
                    OR (status = 'FINISHED' AND command = 'FINISH')
                )
                ORDER BY id DESC LIMIT 1
                """).param("deviceId", key).query(Long.class).optional().map(this::view).orElse(null);
    }

    public TaskView claim(long taskId, String deviceId) {
        TaskRow row = forDevice(taskId, deviceId);
        if (PLAYING.equals(row.status()) || PAUSED.equals(row.status())) {
            return view(row);
        }
        if (!PENDING.equals(row.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这轮听写已经结束");
        }
        LocalDateTime now = now();
        jdbc.sql("""
                UPDATE lesson_task
                SET status = 'PLAYING', started_at = :now, updated_at = :now
                WHERE id = :id AND status = 'PENDING'
                """).param("now", now).param("id", taskId).update();
        return view(taskId);
    }

    public TaskView progress(long taskId, String deviceId, String event, int index) {
        String kind = event == null ? "" : event.strip();
        if (!EVENTS.contains(kind)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不认识这个进度");
        }
        TaskRow row = forDevice(taskId, deviceId);
        if (FINISHED.equals(row.status()) || CANCELLED.equals(row.status())) {
            if ("finished".equals(kind)) {
                jdbc.sql("UPDATE lesson_task SET command = 'NONE', updated_at = :now WHERE id = :id")
                        .param("now", now()).param("id", taskId).update();
            }
            return view(taskId);
        }
        int wordCount = wordCount(row.lessonId());
        int safeIndex = Math.max(0, Math.min(index, Math.max(0, wordCount - 1)));
        LocalDateTime now = now();
        int played = row.playedCount();
        String status = row.status();
        String command = row.command();
        if ("word_played".equals(kind)) {
            played = Math.max(played, safeIndex + 1);
            status = PLAYING;
            command = "NONE";
            markOpened(row.sessionId(), safeIndex + 1, now);
        } else if ("paused".equals(kind)) {
            status = PAUSED;
            command = "NONE";
        } else if ("resumed".equals(kind)) {
            status = PLAYING;
            command = "NONE";
        } else if ("repeated".equals(kind)) {
            command = "NONE";
            jdbc.sql("""
                    UPDATE practice_item SET repeat_count = repeat_count + 1
                    WHERE session_id = :sessionId AND position = :position
                    """).param("sessionId", row.sessionId()).param("position", safeIndex + 1).update();
        } else if ("finished".equals(kind)) {
            status = FINISHED;
            command = "NONE";
        }
        jdbc.sql("""
                UPDATE lesson_task
                SET current_index = :index, played_count = :played, status = :status, command = :command,
                    updated_at = :now, finished_at = CASE WHEN :status = 'FINISHED' THEN :now ELSE finished_at END
                WHERE id = :id
                """).param("index", safeIndex).param("played", played).param("status", status)
                .param("command", command).param("now", now).param("id", taskId).update();
        if (FINISHED.equals(status)) {
            completeSession(row.sessionId(), now);
        }
        saveEvent(row, kind, safeIndex, now);
        return view(taskId);
    }

    public AnswerResult answer(long taskId, String deviceId, String answer, String asrText, ProcessInput process) {
        TaskRow row = forDevice(taskId, deviceId);
        if (READ_ONLY.equals(row.mode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这一轮只念词语，不收语音作答。写好后请在网页上拍照。");
        }
        if (!PLAYING.equals(row.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "听写还没在念，或已经暂停");
        }
        int position = row.currentIndex() + 1;
        Long itemId = jdbc.sql("""
                SELECT id FROM practice_item WHERE session_id = :sessionId AND position = :position
                """).param("sessionId", row.sessionId()).param("position", position).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到当前这题"));
        return practice.gradeLessonItem(row.userId(), row.sessionId(), itemId, answer, asrText, process);
    }

    private long createSession(long userId, LessonMeta lesson, String mode, List<WordRow> words) {
        long unitId = lessonUnitId();
        ensureUnclassified();
        long wordId = placeholderWord(unitId);
        LocalDateTime now = now();
        String unitName = fit(lesson.shortLabel(), 80);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO practice_session
                    (user_id, unit_id, unit_name, created_at, lesson_id, textbook_label, answer_mode)
                VALUES (:userId, :unitId, :unitName, :created, :lessonId, :label, :mode)
                """).param("userId", userId).param("unitId", unitId).param("unitName", unitName)
                .param("created", now).param("lessonId", lesson.id()).param("label", fit(lesson.textbookLabel(), 200))
                .param("mode", mode).update(key, "id");
        long sessionId = key.getKey().longValue();
        int position = 1;
        for (WordRow word : words) {
            String prompt = promptOf(lesson.subjectCode(), word);
            jdbc.sql("""
                    INSERT INTO practice_item
                        (session_id, word_id, position, prompt, expected_spelling, knowledge_code, source)
                    VALUES (:sessionId, :wordId, :position, :prompt, :spelling, :knowledge, 'DEVICE')
                    """).param("sessionId", sessionId).param("wordId", wordId).param("position", position++)
                    .param("prompt", fit(prompt, 420)).param("spelling", fit(word.word(), 64))
                    .param("knowledge", UNCLASSIFIED).update();
        }
        return sessionId;
    }

    private static String promptOf(String subject, WordRow word) {
        if ("yuwen".equals(subject)) {
            return word.word();
        }
        String meaning = word.meaning() == null ? "" : word.meaning().strip();
        return meaning.isEmpty() ? word.word() : meaning;
    }

    private void markOpened(long sessionId, int position, LocalDateTime now) {
        jdbc.sql("""
                UPDATE practice_item SET opened_at = COALESCE(opened_at, :now)
                WHERE session_id = :sessionId AND position = :position
                """).param("now", now).param("sessionId", sessionId).param("position", position).update();
    }

    private void completeSession(long sessionId, LocalDateTime now) {
        jdbc.sql("""
                UPDATE practice_session
                SET status = 'COMPLETED', completed_at = COALESCE(completed_at, :now)
                WHERE id = :id AND status = 'IN_PROGRESS'
                """).param("now", now).param("id", sessionId).update();
    }

    private void saveEvent(TaskRow row, String kind, int index, LocalDateTime now) {
        String payload = "{\"type\":\"" + kind + "\",\"sessionId\":\"" + row.sessionId()
                + "\",\"taskId\":" + row.id() + ",\"index\":" + index + ",\"deviceId\":\""
                + jsonEscape(row.deviceId()) + "\"}";
        jdbc.sql("""
                INSERT INTO practice_event (user_id, session_key, event_type, occurred_at, source, payload, created_at)
                VALUES (:userId, :sessionKey, :eventType, :occurredAt, 'DEVICE', :payload, :createdAt)
                """).param("userId", row.userId()).param("sessionKey", Long.toString(row.sessionId()))
                .param("eventType", fit(kind, 40)).param("occurredAt", now).param("payload", payload)
                .param("createdAt", now).update();
    }

    private TaskRow owned(long userId, long taskId) {
        return jdbc.sql(TASK_SQL + " WHERE id = :id AND user_id = :userId FOR UPDATE")
                .param("id", taskId).param("userId", userId).query(TaskRow.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这轮按课听写"));
    }

    private TaskRow forDevice(long taskId, String deviceId) {
        String key = deviceKey(deviceId);
        if (key.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少设备 ID");
        }
        TaskRow row = jdbc.sql(TASK_SQL + " WHERE id = :id FOR UPDATE")
                .param("id", taskId).query(TaskRow.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这轮按课听写"));
        if (!row.deviceId().equals(key)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这轮听写不属于这台设备");
        }
        return row;
    }

    private TaskView view(long taskId) {
        TaskRow row = jdbc.sql(TASK_SQL + " WHERE id = :id").param("id", taskId).query(TaskRow.class).single();
        return view(row);
    }

    private TaskView view(TaskRow row) {
        List<WordRow> words = textbooks.words(row.lessonId());
        List<WordProgress> progress = new java.util.ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            WordRow word = words.get(i);
            progress.add(new WordProgress(i, word.word(), word.meaning(), i < row.playedCount(),
                    i == row.currentIndex() && OPEN.contains(row.status())));
        }
        String grading = jdbc.sql("SELECT status FROM grading_sheet WHERE task_id = :id")
                .param("id", row.id()).query(String.class).optional().orElse("");
        boolean listens = VOICE.equals(row.mode()) && PLAYING.equals(row.status());
        return new TaskView(id(row.id()), id(row.sessionId()), id(row.lessonId()), row.subjectCode(), row.mode(),
                row.status(), row.currentIndex(), row.playedCount(), words.size(), row.textbookLabel(),
                row.command(), listens, grading, progress);
    }

    private int wordCount(long lessonId) {
        return jdbc.sql("SELECT COUNT(*) FROM textbook_word WHERE lesson_id = :id")
                .param("id", lessonId).query(Integer.class).single();
    }

    private long lessonUnitId() {
        List<Long> ids = jdbc.sql("SELECT id FROM practice_unit WHERE name = :name ORDER BY id LIMIT 1")
                .param("name", PracticeService.LESSON_UNIT).query(Long.class).list();
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO practice_unit (name, description, sort_order)
                VALUES (:name, :description, 110)
                """).param("name", PracticeService.LESSON_UNIT)
                .param("description", "按课听写占位，不出现在词表练习里。").update(key, "id");
        return key.getKey().longValue();
    }

    private long placeholderWord(long unitId) {
        List<Long> ids = jdbc.sql("""
                SELECT id FROM practice_word WHERE unit_id = :unitId AND spelling = :spelling LIMIT 1
                """).param("unitId", unitId).param("spelling", "lesson-item").query(Long.class).list();
        if (!ids.isEmpty()) {
            return ids.get(0);
        }
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO practice_word (unit_id, spelling, meaning, prompt, knowledge_code, sort_order, enabled)
                VALUES (:unitId, 'lesson-item', '按课听写', '按课听写', :knowledge, 0, FALSE)
                """).param("unitId", unitId).param("knowledge", UNCLASSIFIED).update(key, "id");
        return key.getKey().longValue();
    }

    private void ensureUnclassified() {
        jdbc.sql("""
                INSERT IGNORE INTO practice_knowledge (code, name, description, error_notes, enabled)
                VALUES ('unclassified', '未归类', '按课听写里还没归到六个知识点的词。', '', TRUE)
                """).update();
    }

    private static String modeOf(String subject, String requested) {
        if ("yuwen".equals(subject)) {
            return READ_ONLY;
        }
        if (requested == null || requested.isBlank() || VOICE.equalsIgnoreCase(requested.strip())) {
            return VOICE;
        }
        if (READ_ONLY.equalsIgnoreCase(requested.strip())) {
            return READ_ONLY;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "听写方式只能是语音作答或只念不答");
    }

    private static String deviceKey(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.length() > 128 || "unknown-device".equals(text)) {
            return "";
        }
        return text;
    }

    private static String fit(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.strip();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String jsonEscape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static Instant time(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static String id(Long value) {
        return value == null ? null : Long.toString(value);
    }

    private static final String TASK_SQL = """
            SELECT id, user_id, device_id, lesson_id, session_id, subject_code, mode, status,
                   current_index, played_count, command, textbook_label
            FROM lesson_task
            """;

    public record TaskView(String taskId, String sessionId, String lessonId, String subjectCode, String mode,
                           String status, int currentIndex, int playedCount, int wordCount, String textbookLabel,
                           String command, boolean listensForAnswer, String gradingStatus, List<WordProgress> words) {
    }

    public record WordProgress(int index, String word, String meaning, boolean played, boolean current) {
    }

    public record TaskSummary(String taskId, String sessionId, String textbookLabel, String mode, String status,
                              int playedCount, int wordCount, String gradingStatus, Instant createdAt) {
    }

    private record TaskRow(long id, long userId, String deviceId, long lessonId, long sessionId, String subjectCode,
                           String mode, String status, int currentIndex, int playedCount, String command,
                           String textbookLabel) {
    }

    private record HistoryRow(long id, long sessionId, String textbookLabel, String mode, String status,
                              int playedCount, int wordCount, String gradingStatus, LocalDateTime createdAt) {
    }
}
