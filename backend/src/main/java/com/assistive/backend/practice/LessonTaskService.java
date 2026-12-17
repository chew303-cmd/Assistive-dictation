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

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 网页发起按课听写，设备来领。判分仍走 PracticeService。语文和「只念不答」不收语音作答。
 * 每一轮同时留下一份待拍照批改的词语清单。
 * 不传 words 时仍念整课。传入 words 时只念勾选的词，或跨课的一组错词。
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
    private static final int MAX_WORDS = 50;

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

    public TaskView start(long userId, Long lessonId, String requestedMode, List<String> words, String title,
                          String subjectCode) {
        if (words == null) {
            return startWhole(userId, lessonId == null ? 0 : lessonId, requestedMode);
        }
        List<String> requested = normalizeWords(words);
        if (requested.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请至少选择一个词");
        }
        if (lessonId != null && lessonId > 0) {
            return startSubset(userId, lessonId, requestedMode, subjectCode, title, requested);
        }
        return startAcross(userId, requestedMode, subjectCode, title, requested);
    }

    private TaskView startWhole(long userId, long lessonId, String requestedMode) {
        LessonMeta lesson = textbooks.meta(lessonId);
        List<WordRow> words = textbooks.words(lessonId);
        if (words.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这一课的词语表是空的，先核对教材后再听写");
        }
        String mode = modeOf(lesson.subjectCode(), requestedMode);
        String deviceId = requireDevice(userId);
        long sessionId = createSession(userId, lesson.id(), lesson.shortLabel(), lesson.textbookLabel(), mode,
                lesson.subjectCode(), words);
        return insertTask(userId, deviceId, lesson.id(), sessionId, lesson.subjectCode(), mode, lesson.textbookLabel());
    }

    private TaskView startSubset(long userId, long lessonId, String requestedMode, String subjectCode, String title,
                                 List<String> requested) {
        LessonMeta lesson = textbooks.meta(lessonId);
        if (!blank(subjectCode) && !lesson.subjectCode().equalsIgnoreCase(subjectCode.strip())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "这些词和所选科目不一致");
        }
        Map<String, WordRow> byKey = new LinkedHashMap<>();
        for (WordRow word : textbooks.words(lessonId)) {
            byKey.putIfAbsent(keyOf(word.word()), word);
        }
        List<WordRow> chosen = new ArrayList<>();
        for (String text : requested) {
            WordRow found = byKey.get(keyOf(text));
            if (found == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "「" + text + "」不在这一课里");
            }
            chosen.add(found);
        }
        String mode = modeOf(lesson.subjectCode(), requestedMode);
        String deviceId = requireDevice(userId);
        String label = blank(title) ? lesson.textbookLabel() : fit(title, 200);
        String unitName = blank(title) ? lesson.shortLabel() : fit(title, 80);
        long sessionId = createSession(userId, lesson.id(), unitName, label, mode, lesson.subjectCode(), chosen);
        return insertTask(userId, deviceId, lesson.id(), sessionId, lesson.subjectCode(), mode, label);
    }

    private TaskView startAcross(long userId, String requestedMode, String rawSubject, String title,
                                 List<String> requested) {
        String subject = subjectOf(rawSubject);
        String mode = modeOf(subject, requestedMode);
        String deviceId = requireDevice(userId);
        Map<String, CatalogHit> known = lookup(subject);
        List<WordRow> chosen = new ArrayList<>();
        for (String text : requested) {
            CatalogHit hit = known.get(keyOf(text));
            if (hit == null) {
                chosen.add(new WordRow(0, text, "", false));
            } else {
                chosen.add(new WordRow(0, hit.word(), hit.meaning() == null ? "" : hit.meaning(), false));
            }
        }
        String heading = blank(title) ? "错词重练" : title.strip();
        String subjectName = "yuwen".equals(subject) ? "语文" : "英语";
        String label = fit(subjectName + " · " + heading, 200);
        long sessionId = createSession(userId, null, heading, label, mode, subject, chosen);
        return insertTask(userId, deviceId, null, sessionId, subject, mode, label);
    }

    private String requireDevice(long userId) {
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
        return binding.deviceId();
    }

    private TaskView insertTask(long userId, String deviceId, Long lessonId, long sessionId, String subject,
                                String mode, String label) {
        LocalDateTime now = now();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO lesson_task
                    (user_id, device_id, lesson_id, session_id, subject_code, mode, status,
                     current_index, played_count, command, textbook_label, created_at, updated_at)
                VALUES
                    (:userId, :deviceId, :lessonId, :sessionId, :subject, :mode, 'PENDING',
                     0, 0, 'NONE', :label, :now, :now)
                """).param("userId", userId).param("deviceId", deviceId)
                .param("lessonId", lessonId, Types.BIGINT).param("sessionId", sessionId)
                .param("subject", subject).param("mode", mode).param("label", label).param("now", now)
                .update(key, "id");
        long taskId = key.getKey().longValue();
        jdbc.sql("""
                INSERT INTO grading_sheet (task_id, session_id, user_id, lesson_id, status, created_at)
                VALUES (:taskId, :sessionId, :userId, :lessonId, 'AWAITING_PHOTO', :now)
                """).param("taskId", taskId).param("sessionId", sessionId).param("userId", userId)
                .param("lessonId", lessonId, Types.BIGINT).param("now", now).update();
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
                       (SELECT COUNT(*) FROM practice_item i WHERE i.session_id = t.session_id) AS word_count,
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
        int wordCount = wordCount(row.sessionId());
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

    private long createSession(long userId, Long lessonId, String unitName, String label, String mode,
                               String subject, List<WordRow> words) {
        long unitId = lessonUnitId();
        ensureUnclassified();
        long wordId = placeholderWord(unitId);
        LocalDateTime now = now();
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO practice_session
                    (user_id, unit_id, unit_name, created_at, lesson_id, textbook_label, answer_mode)
                VALUES (:userId, :unitId, :unitName, :created, :lessonId, :label, :mode)
                """).param("userId", userId).param("unitId", unitId).param("unitName", fit(unitName, 80))
                .param("created", now).param("lessonId", lessonId, Types.BIGINT)
                .param("label", fit(label, 200)).param("mode", mode).update(key, "id");
        long sessionId = key.getKey().longValue();
        int position = 1;
        for (WordRow word : words) {
            String prompt = promptOf(subject, word);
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
                .param("id", taskId).param("userId", userId).query(this::mapTask).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这轮按课听写"));
    }

    private TaskRow forDevice(long taskId, String deviceId) {
        String key = deviceKey(deviceId);
        if (key.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少设备 ID");
        }
        TaskRow row = jdbc.sql(TASK_SQL + " WHERE id = :id FOR UPDATE")
                .param("id", taskId).query(this::mapTask).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这轮按课听写"));
        if (!row.deviceId().equals(key)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这轮听写不属于这台设备");
        }
        return row;
    }

    private TaskView view(long taskId) {
        TaskRow row = jdbc.sql(TASK_SQL + " WHERE id = :id").param("id", taskId).query(this::mapTask).single();
        return view(row);
    }

    private TaskView view(TaskRow row) {
        List<SnapshotWord> words = snapshot(row.sessionId());
        List<WordProgress> progress = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            SnapshotWord word = words.get(i);
            String spelling = word.spelling() == null ? "" : word.spelling();
            progress.add(new WordProgress(i, spelling, meaningOf(row.subjectCode(), spelling, word.prompt()),
                    i < row.playedCount(), i == row.currentIndex() && OPEN.contains(row.status())));
        }
        String grading = jdbc.sql("SELECT status FROM grading_sheet WHERE task_id = :id")
                .param("id", row.id()).query(String.class).optional().orElse("");
        boolean listens = VOICE.equals(row.mode()) && PLAYING.equals(row.status());
        return new TaskView(id(row.id()), id(row.sessionId()), id(row.lessonId()), row.subjectCode(), row.mode(),
                row.status(), row.currentIndex(), row.playedCount(), words.size(), row.textbookLabel(),
                row.command(), listens, grading, progress);
    }

    private int wordCount(long sessionId) {
        return jdbc.sql("SELECT COUNT(*) FROM practice_item WHERE session_id = :id")
                .param("id", sessionId).query(Integer.class).single();
    }

    private List<SnapshotWord> snapshot(long sessionId) {
        return jdbc.sql("""
                SELECT expected_spelling, prompt FROM practice_item
                WHERE session_id = :sessionId ORDER BY position
                """).param("sessionId", sessionId)
                .query((rs, row) -> new SnapshotWord(rs.getString("expected_spelling"), rs.getString("prompt")))
                .list();
    }

    private Map<String, CatalogHit> lookup(String subject) {
        Map<String, CatalogHit> found = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT w.word, w.meaning
                FROM textbook_word w
                JOIN textbook_lesson l ON l.id = w.lesson_id
                JOIN textbook_volume v ON v.id = l.volume_id
                JOIN textbook_edition e ON e.id = v.edition_id
                JOIN textbook_subject s ON s.id = e.subject_id
                WHERE s.code = :subject
                ORDER BY w.id
                """).param("subject", subject)
                .query((rs, row) -> new CatalogHit(rs.getString("word"), rs.getString("meaning")))
                .list()
                .forEach(hit -> found.putIfAbsent(keyOf(hit.word()), hit));
        return found;
    }

    private static List<String> normalizeWords(List<String> words) {
        if (words.size() > MAX_WORDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "一次最多 50 个词");
        }
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : words) {
            if (raw == null) {
                continue;
            }
            String text = raw.strip();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > 64) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "有个词太长");
            }
            if (seen.add(keyOf(text))) {
                out.add(text);
            }
        }
        return out;
    }

    private static String meaningOf(String subject, String spelling, String prompt) {
        if ("yuwen".equals(subject) || prompt == null || prompt.isBlank() || prompt.equals(spelling)) {
            return "";
        }
        return prompt;
    }

    private static String subjectOf(String raw) {
        String text = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if ("yuwen".equals(text) || "english".equals(text)) {
            return text;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "科目只能是语文或英语");
    }

    private static String keyOf(String word) {
        return word == null ? "" : word.strip().toLowerCase(Locale.ROOT);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private TaskRow mapTask(ResultSet rs, int row) throws SQLException {
        long lesson = rs.getLong("lesson_id");
        Long lessonId = rs.wasNull() ? null : lesson;
        return new TaskRow(rs.getLong("id"), rs.getLong("user_id"), rs.getString("device_id"), lessonId,
                rs.getLong("session_id"), rs.getString("subject_code"), rs.getString("mode"), rs.getString("status"),
                rs.getInt("current_index"), rs.getInt("played_count"), rs.getString("command"),
                rs.getString("textbook_label"));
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

    private record TaskRow(long id, long userId, String deviceId, Long lessonId, long sessionId, String subjectCode,
                           String mode, String status, int currentIndex, int playedCount, String command,
                           String textbookLabel) {
    }

    private record SnapshotWord(String spelling, String prompt) {
    }

    private record CatalogHit(String word, String meaning) {
    }

    private record HistoryRow(long id, long sessionId, String textbookLabel, String mode, String status,
                              int playedCount, int wordCount, String gradingStatus, LocalDateTime createdAt) {
    }
}
