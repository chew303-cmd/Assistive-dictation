package com.assistive.backend.practice;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 家长报告只读当前登录用户自己的作答、按课听写和拍照批改。
 * 错因用已经落库的两类信号：英语三档来自 {@link ErrorDiagnosis}，
 * 语文拍照没有字母错因，按 {@link HandwritingScore} 写在提示里的漏字、多字、错字归类。
 */
@Service
@Transactional(readOnly = true)
public class ParentReportService {
    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final int UNMASTERED_LIMIT = 12;

    private static final List<CauseDef> CAUSES = List.of(
            new CauseDef(ErrorDiagnosis.CANNOT_READ, "不会读"),
            new CauseDef(ErrorDiagnosis.UNSTABLE, "掌握不扎实"),
            new CauseDef(ErrorDiagnosis.CONFUSED, "知识点混淆"),
            new CauseDef("MISSING_CHAR", "漏字"),
            new CauseDef("EXTRA_CHAR", "多字"),
            new CauseDef("WRONG_CHAR", "错字"));

    private final JdbcClient jdbc;

    public ParentReportService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public ParentReport report(long userId, String rawRange) {
        Range range = Range.parse(rawRange);
        LocalDate today = LocalDate.now(SHANGHAI);
        LocalDateTime from = range.from(today);
        List<Answer> answers = answers(userId, from);
        List<LessonRound> waiting = waitingLessons(userId, from);
        List<GradePoint> grades = grades(userId, from);
        return assemble(range, today, from, answers, waiting, grades);
    }

    private List<Answer> answers(long userId, LocalDateTime from) {
        return jdbc.sql("""
                SELECT i.id, i.expected_spelling, i.submitted_answer, i.correct, i.answered_at,
                       i.source, i.knowledge_code, i.repeat_count, i.pause_ms, i.response_ms, i.error_hint,
                       s.id AS session_id, s.unit_name, s.lesson_id, s.textbook_label, s.source_session_id,
                       sub.code AS subject_code, sub.name AS subject_name, les.title AS lesson_title
                FROM practice_item i
                JOIN practice_session s ON s.id = i.session_id
                LEFT JOIN textbook_lesson les ON les.id = s.lesson_id
                LEFT JOIN textbook_volume vol ON vol.id = les.volume_id
                LEFT JOIN textbook_edition edi ON edi.id = vol.edition_id
                LEFT JOIN textbook_subject sub ON sub.id = edi.subject_id
                WHERE s.user_id = :userId AND i.answered_at IS NOT NULL
                  AND (:from IS NULL OR i.answered_at >= :from)
                ORDER BY i.answered_at, i.id
                """).param("userId", userId).param("from", from).query(ParentReportService::mapAnswer).list();
    }

    private List<LessonRound> waitingLessons(long userId, LocalDateTime from) {
        return jdbc.sql("""
                SELECT s.id, s.unit_name, s.lesson_id, s.textbook_label, s.source_session_id, s.created_at,
                       sub.code AS subject_code, sub.name AS subject_name, les.title AS lesson_title
                FROM practice_session s
                LEFT JOIN textbook_lesson les ON les.id = s.lesson_id
                LEFT JOIN textbook_volume vol ON vol.id = les.volume_id
                LEFT JOIN textbook_edition edi ON edi.id = vol.edition_id
                LEFT JOIN textbook_subject sub ON sub.id = edi.subject_id
                WHERE s.user_id = :userId AND s.lesson_id IS NOT NULL
                  AND NOT EXISTS (
                      SELECT 1 FROM practice_item i
                      WHERE i.session_id = s.id AND i.answered_at IS NOT NULL
                  )
                  AND (:from IS NULL OR s.created_at >= :from)
                """).param("userId", userId).param("from", from).query(ParentReportService::mapLesson).list();
    }

    private List<GradePoint> grades(long userId, LocalDateTime from) {
        return jdbc.sql("""
                SELECT g.task_id, g.lesson_id, g.score, g.comment, g.graded_at, t.textbook_label, t.subject_code,
                       les.title AS lesson_title,
                       (SELECT COUNT(*) FROM grading_word w WHERE w.sheet_id = g.id AND w.correct = TRUE) AS correct_count,
                       (SELECT COUNT(*) FROM grading_word w WHERE w.sheet_id = g.id) AS word_count
                FROM grading_sheet g
                JOIN lesson_task t ON t.id = g.task_id
                LEFT JOIN textbook_lesson les ON les.id = g.lesson_id
                WHERE g.user_id = :userId AND g.graded_at IS NOT NULL
                  AND (:from IS NULL OR g.graded_at >= :from)
                ORDER BY g.graded_at DESC, g.id DESC
                LIMIT 30
                """).param("userId", userId).param("from", from).query(ParentReportService::mapGrade).list();
    }

    private ParentReport assemble(Range range, LocalDate today, LocalDateTime from, List<Answer> answers,
                                  List<LessonRound> waiting, List<GradePoint> grades) {
        Map<Long, Boolean> remedial = new LinkedHashMap<>();
        Map<String, SubjectAcc> subjects = new LinkedHashMap<>();
        Map<String, LessonAcc> lessons = new LinkedHashMap<>();
        Map<LocalDate, DayAcc> days = new LinkedHashMap<>();
        Map<String, WordAcc> words = new LinkedHashMap<>();
        int[] causes = new int[CAUSES.size()];
        int correct = 0;

        for (Answer answer : answers) {
            remedial.put(answer.sessionId(), answer.sourceSessionId() != null);
            SubjectKey subject = subjectOf(answer.subjectCode(), answer.subjectName(), answer.expected());
            SubjectAcc subjectAcc = subjects.computeIfAbsent(subject.code(), code -> new SubjectAcc(subject));
            subjectAcc.answered++;
            subjectAcc.sessions.add(answer.sessionId());
            if (answer.correct()) {
                correct++;
                subjectAcc.correct++;
            } else {
                int index = causeIndex(classify(answer));
                if (index >= 0) {
                    causes[index]++;
                }
            }
            LessonAcc lesson = lessons.computeIfAbsent(lessonKey(answer), key -> LessonAcc.from(answer, subject));
            lesson.answered++;
            if (answer.correct()) {
                lesson.correct++;
            }
            LocalDate day = answer.answeredAt().toInstant(ZoneOffset.UTC).atZone(SHANGHAI).toLocalDate();
            DayAcc dayAcc = days.computeIfAbsent(day, DayAcc::new);
            dayAcc.answered++;
            if (answer.correct()) {
                dayAcc.correct++;
            }
            remember(words, answer, subject);
        }
        for (LessonRound round : waiting) {
            if (remedial.containsKey(round.id())) {
                continue;
            }
            remedial.put(round.id(), round.sourceSessionId() != null);
            SubjectKey subject = subjectOf(round.subjectCode(), round.subjectName(), "");
            SubjectAcc subjectAcc = subjects.computeIfAbsent(subject.code(), code -> new SubjectAcc(subject));
            subjectAcc.sessions.add(round.id());
            lessons.computeIfAbsent("lesson:" + round.lessonId(), key -> LessonAcc.waiting(round, subject));
        }

        List<SubjectScore> subjectScores = subjects.values().stream()
                .sorted(Comparator.comparingInt(item -> subjectOrder(item.key.code())))
                .map(SubjectAcc::view)
                .toList();
        List<LessonScore> lessonScores = lessons.values().stream()
                .map(LessonAcc::view)
                .sorted(Comparator.comparing((LessonScore item) -> item.accuracy() == null ? 1 : 0)
                        .thenComparing(item -> item.accuracy() == null ? 0 : item.accuracy())
                        .thenComparing(LessonScore::title, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        List<DayPoint> daily = days.values().stream()
                .sorted(Comparator.comparing(item -> item.day))
                .map(DayAcc::view)
                .toList();
        List<CauseCount> causeCounts = new ArrayList<>();
        for (int i = 0; i < CAUSES.size(); i++) {
            causeCounts.add(new CauseCount(CAUSES.get(i).code(), CAUSES.get(i).label(), causes[i]));
        }
        List<UnmasteredWord> unmastered = unmastered(words);
        List<LessonAction> actions = actions(unmastered);
        int sessionCount = remedial.size();
        int remedialCount = (int) remedial.values().stream().filter(Boolean::booleanValue).count();
        boolean empty = answers.isEmpty() && waiting.isEmpty() && grades.isEmpty();
        String summary = summary(range, from, answers, subjectScores, causeCounts, unmastered.size(),
                sessionCount, grades, empty);
        return new ParentReport(range.code(), range.label(), dateText(from, answers, grades, today),
                today.toString(), empty, sessionCount, remedialCount, answers.size(), correct,
                rate(correct, answers.size()), summary, daily, subjectScores, lessonScores, grades,
                causeCounts, unmastered, actions);
    }

    private static void remember(Map<String, WordAcc> words, Answer answer, SubjectKey subject) {
        String norm = norm(answer.expected());
        if (norm.isEmpty()) {
            return;
        }
        String key = (answer.lessonId() == null ? "0" : answer.lessonId()) + "|" + norm;
        WordAcc word = words.computeIfAbsent(key, ignored -> new WordAcc());
        word.attempts++;
        boolean later = word.lastAt == null || answer.answeredAt().isAfter(word.lastAt)
                || (answer.answeredAt().equals(word.lastAt) && answer.id() > word.lastId);
        if (later) {
            word.lastAt = answer.answeredAt();
            word.lastId = answer.id();
            word.lastCorrect = answer.correct();
            word.spelling = answer.expected();
        }
        if (!answer.correct()) {
            word.wrong++;
            boolean laterWrong = word.lastWrongAt == null || answer.answeredAt().isAfter(word.lastWrongAt)
                    || (answer.answeredAt().equals(word.lastWrongAt) && answer.id() > word.lastWrongId);
            if (laterWrong) {
                word.lastWrongAt = answer.answeredAt();
                word.lastWrongId = answer.id();
                word.writing = answer.submitted() == null ? "" : answer.submitted();
                word.source = answer.source() == null ? "WEB" : answer.source();
                word.lessonId = answer.lessonId();
                word.lessonLabel = labelOf(answer);
                word.lessonTitle = titleOf(answer);
                word.subjectCode = subject.code();
                word.subjectName = subject.name();
            }
        }
    }

    private static List<UnmasteredWord> unmastered(Map<String, WordAcc> words) {
        return words.values().stream()
                .filter(word -> word.wrong > 0 && (!word.lastCorrect || word.wrong >= 2))
                .sorted(Comparator.comparing((WordAcc word) -> word.lastCorrect)
                        .thenComparing(Comparator.comparingInt((WordAcc word) -> word.wrong).reversed())
                        .thenComparing(word -> word.lastWrongAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(word -> word.spelling))
                .limit(UNMASTERED_LIMIT)
                .map(WordAcc::view)
                .toList();
    }

    private static List<LessonAction> actions(List<UnmasteredWord> words) {
        Map<String, LessonActionAcc> grouped = new LinkedHashMap<>();
        for (UnmasteredWord word : words) {
            if (word.lessonId() == null) {
                continue;
            }
            LessonActionAcc action = grouped.computeIfAbsent(word.lessonId(), id -> new LessonActionAcc(
                    id, word.lessonTitle(), word.lessonLabel(), word.subjectCode()));
            if (!action.words.contains(word.spelling())) {
                action.words.add(word.spelling());
            }
        }
        return grouped.values().stream().map(LessonActionAcc::view).toList();
    }

    private static String summary(Range range, LocalDateTime from, List<Answer> answers, List<SubjectScore> subjects,
                                  List<CauseCount> causes, int unmastered, int sessions, List<GradePoint> grades,
                                  boolean empty) {
        if (empty) {
            return "这段时间还没有听写记录。做完一轮按课听写，或让孩子在设备上说「开始听写」，这里会按真实作答写出正确率、错因和还没掌握的词。";
        }
        if (answers.isEmpty()) {
            if (!grades.isEmpty()) {
                return range.period() + "有 " + grades.size() + " 次拍照批改，还没有逐词作答。";
            }
            return range.period() + "有 " + sessions + " 次听写，还没有批改或作答。";
        }
        Instant mid = midpoint(from, answers);
        List<String> sentences = new ArrayList<>();
        for (SubjectScore subject : subjects) {
            if (subject.answered() == 0) {
                continue;
            }
            Half early = half(answers, subject.code(), mid, true);
            Half late = half(answers, subject.code(), mid, false);
            String line;
            if (early.answered > 0 && late.answered > 0 && Math.abs(late.accuracy - early.accuracy) >= 5) {
                String verb = late.accuracy >= early.accuracy ? "升到" : "降到";
                line = range.period() + subject.name() + "正确率从 " + pct(early.accuracy) + " " + verb + " "
                        + pct(late.accuracy);
            } else if (early.answered > 0 && late.answered > 0) {
                line = range.period() + subject.name() + "正确率是 " + pct(subject.accuracy());
            } else {
                line = range.period() + subject.name() + "答了 " + subject.answered() + " 个词，正确率 "
                        + pct(subject.accuracy());
            }
            sentences.add(line);
        }
        String cause = dominant(causes);
        if (cause != null && !sentences.isEmpty()) {
            int last = sentences.size() - 1;
            sentences.set(last, sentences.get(last) + "，" + cause + "是主要错因");
        } else if (cause != null) {
            sentences.add(cause + "是主要错因");
        }
        String text = String.join("。", sentences);
        if (unmastered > 0) {
            text = text + "。还有 " + unmastered + " 个词需要再练";
        }
        return text + "。";
    }

    private static Instant midpoint(LocalDateTime from, List<Answer> answers) {
        Instant start;
        Instant end;
        if (from != null) {
            start = from.toInstant(ZoneOffset.UTC);
            end = Instant.now();
        } else {
            start = answers.stream().map(answer -> answer.answeredAt().toInstant(ZoneOffset.UTC))
                    .min(Instant::compareTo).orElse(Instant.now());
            end = answers.stream().map(answer -> answer.answeredAt().toInstant(ZoneOffset.UTC))
                    .max(Instant::compareTo).orElse(start);
        }
        if (!end.isAfter(start)) {
            end = start.plusSeconds(1);
        }
        return start.plus(Duration.between(start, end).dividedBy(2));
    }

    private static Half half(List<Answer> answers, String subject, Instant mid, boolean early) {
        int answered = 0;
        int correct = 0;
        for (Answer answer : answers) {
            SubjectKey key = subjectOf(answer.subjectCode(), answer.subjectName(), answer.expected());
            if (!subject.equals(key.code())) {
                continue;
            }
            boolean before = answer.answeredAt().toInstant(ZoneOffset.UTC).isBefore(mid);
            if (before != early) {
                continue;
            }
            answered++;
            if (answer.correct()) {
                correct++;
            }
        }
        return new Half(answered, rate(correct, answered));
    }

    static String classify(Answer answer) {
        if (answer.correct()) {
            return null;
        }
        if (!ErrorDiagnosis.letters(answer.expected()).isEmpty()) {
            ErrorDiagnosis.Result diagnosis = ErrorDiagnosis.diagnose(answer.knowledgeCode(), answer.expected(),
                    answer.submitted(), answer.repeatCount(), answer.pauseMs(), answer.responseMs());
            return diagnosis.cause();
        }
        String hint = answer.errorHint() == null ? "" : answer.errorHint();
        if (hint.contains("写成")) {
            return "WRONG_CHAR";
        }
        if (hint.contains("漏")) {
            return "MISSING_CHAR";
        }
        if (hint.contains("多写")) {
            return "EXTRA_CHAR";
        }
        String got = answer.submitted() == null ? "" : answer.submitted().strip();
        String expected = answer.expected() == null ? "" : answer.expected().strip();
        if (got.length() > expected.length()) {
            return "EXTRA_CHAR";
        }
        if (got.length() < expected.length() || got.isEmpty()) {
            return "MISSING_CHAR";
        }
        return "WRONG_CHAR";
    }

    private static int causeIndex(String code) {
        if (code == null) {
            return -1;
        }
        for (int i = 0; i < CAUSES.size(); i++) {
            if (CAUSES.get(i).code().equals(code)) {
                return i;
            }
        }
        return -1;
    }

    private static String dominant(List<CauseCount> causes) {
        CauseCount best = null;
        for (CauseCount cause : causes) {
            if (cause.count() <= 0) {
                continue;
            }
            if (best == null || cause.count() > best.count()) {
                best = cause;
            }
        }
        return best == null ? null : best.label();
    }

    private static SubjectKey subjectOf(String code, String name, String expected) {
        if (code != null && !code.isBlank()) {
            String label = name == null || name.isBlank() ? subjectLabel(code) : name;
            return new SubjectKey(code, label);
        }
        if (containsHan(expected)) {
            return new SubjectKey("yuwen", "语文");
        }
        return new SubjectKey("english", "英语");
    }

    private static String subjectLabel(String code) {
        return switch (code) {
            case "yuwen" -> "语文";
            case "english" -> "英语";
            default -> code;
        };
    }

    private static int subjectOrder(String code) {
        return switch (code) {
            case "english" -> 0;
            case "yuwen" -> 1;
            default -> 2;
        };
    }

    private static String lessonKey(Answer answer) {
        if (answer.lessonId() != null) {
            return "lesson:" + answer.lessonId();
        }
        return "unit:" + subjectOf(answer.subjectCode(), answer.subjectName(), answer.expected()).code()
                + ":" + answer.unitName();
    }

    private static String labelOf(Answer answer) {
        if (answer.textbookLabel() != null && !answer.textbookLabel().isBlank()) {
            return answer.textbookLabel();
        }
        if (answer.lessonId() != null) {
            return titleOf(answer);
        }
        return "词表练习 · " + answer.unitName();
    }

    private static String titleOf(Answer answer) {
        if (answer.lessonTitle() != null && !answer.lessonTitle().isBlank()) {
            return answer.lessonTitle();
        }
        return answer.unitName() == null ? "" : answer.unitName();
    }

    private static String norm(String expected) {
        String letters = ErrorDiagnosis.letters(expected);
        if (!letters.isEmpty()) {
            return letters;
        }
        return expected == null ? "" : expected.strip().replace(" ", "");
    }

    private static boolean containsHan(String text) {
        if (text == null) {
            return false;
        }
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    private static double rate(int correct, int total) {
        return total == 0 ? 0 : Math.round(1000.0 * correct / total) / 10.0;
    }

    private static String pct(double value) {
        double rounded = Math.round(value * 10) / 10.0;
        if (Math.abs(rounded - Math.rint(rounded)) < 0.001) {
            return ((long) Math.rint(rounded)) + "%";
        }
        return String.format(Locale.ROOT, "%.1f%%", rounded);
    }

    private static String dateText(LocalDateTime from, List<Answer> answers, List<GradePoint> grades, LocalDate today) {
        if (from != null) {
            return from.toInstant(ZoneOffset.UTC).atZone(SHANGHAI).toLocalDate().toString();
        }
        LocalDate earliest = null;
        for (Answer answer : answers) {
            LocalDate day = answer.answeredAt().toInstant(ZoneOffset.UTC).atZone(SHANGHAI).toLocalDate();
            if (earliest == null || day.isBefore(earliest)) {
                earliest = day;
            }
        }
        for (GradePoint grade : grades) {
            if (grade.gradedAt() == null) {
                continue;
            }
            LocalDate day = grade.gradedAt().atZone(SHANGHAI).toLocalDate();
            if (earliest == null || day.isBefore(earliest)) {
                earliest = day;
            }
        }
        return earliest == null ? today.toString() : earliest.toString();
    }

    private static Answer mapAnswer(ResultSet rs, int row) throws SQLException {
        Timestamp answered = rs.getTimestamp("answered_at");
        return new Answer(rs.getLong("id"), rs.getLong("session_id"), nullableLong(rs, "source_session_id"),
                rs.getString("unit_name"), nullableLong(rs, "lesson_id"), rs.getString("textbook_label"),
                rs.getString("lesson_title"), rs.getString("subject_code"), rs.getString("subject_name"),
                rs.getString("expected_spelling"), rs.getString("submitted_answer"), rs.getBoolean("correct"),
                answered.toLocalDateTime(), rs.getString("source"), rs.getString("knowledge_code"),
                rs.getInt("repeat_count"), nullableLong(rs, "pause_ms"), nullableLong(rs, "response_ms"),
                rs.getString("error_hint"));
    }

    private static LessonRound mapLesson(ResultSet rs, int row) throws SQLException {
        return new LessonRound(rs.getLong("id"), rs.getString("unit_name"), rs.getLong("lesson_id"),
                rs.getString("textbook_label"), nullableLong(rs, "source_session_id"),
                rs.getString("subject_code"), rs.getString("subject_name"), rs.getString("lesson_title"));
    }

    private static GradePoint mapGrade(ResultSet rs, int row) throws SQLException {
        Timestamp graded = rs.getTimestamp("graded_at");
        String code = rs.getString("subject_code");
        double score = rs.getDouble("score");
        if (rs.wasNull()) {
            score = 0;
        }
        Long lessonId = nullableLong(rs, "lesson_id");
        return new GradePoint(Long.toString(rs.getLong("task_id")), lessonId == null ? "" : Long.toString(lessonId),
                code == null ? "" : code, subjectLabel(code == null ? "" : code),
                rs.getString("lesson_title") == null ? "" : rs.getString("lesson_title"),
                rs.getString("textbook_label") == null ? "" : rs.getString("textbook_label"),
                score, rs.getString("comment") == null ? "" : rs.getString("comment"),
                graded == null ? null : graded.toInstant(), rs.getInt("correct_count"), rs.getInt("word_count"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private enum Range {
        D7("7d", "最近 7 天", "这周", 6),
        D30("30d", "最近 30 天", "这一个月", 29),
        ALL("all", "全部", "到目前为止", -1);

        private final String code;
        private final String label;
        private final String period;
        private final int daysBack;

        Range(String code, String label, String period, int daysBack) {
            this.code = code;
            this.label = label;
            this.period = period;
            this.daysBack = daysBack;
        }

        static Range parse(String raw) {
            String text = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
            if (text.isEmpty()) {
                return D7;
            }
            for (Range range : values()) {
                if (range.code.equals(text)) {
                    return range;
                }
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "时间范围只能是最近 7 天、最近 30 天或全部");
        }

        LocalDateTime from(LocalDate today) {
            if (daysBack < 0) {
                return null;
            }
            return today.minusDays(daysBack).atStartOfDay(SHANGHAI).toInstant().atZone(ZoneOffset.UTC).toLocalDateTime();
        }

        String code() {
            return code;
        }

        String label() {
            return label;
        }

        String period() {
            return period;
        }
    }

    private record CauseDef(String code, String label) {
    }

    private record SubjectKey(String code, String name) {
    }

    private record Half(int answered, double accuracy) {
    }

    record Answer(long id, long sessionId, Long sourceSessionId, String unitName, Long lessonId, String textbookLabel,
                  String lessonTitle, String subjectCode, String subjectName, String expected, String submitted,
                  boolean correct, LocalDateTime answeredAt, String source, String knowledgeCode, int repeatCount,
                  Long pauseMs, Long responseMs, String errorHint) {
    }

    private record LessonRound(long id, String unitName, long lessonId, String textbookLabel, Long sourceSessionId,
                               String subjectCode, String subjectName, String lessonTitle) {
    }

    private static final class SubjectAcc {
        private final SubjectKey key;
        private int answered;
        private int correct;
        private final java.util.LinkedHashSet<Long> sessions = new java.util.LinkedHashSet<>();

        private SubjectAcc(SubjectKey key) {
            this.key = key;
        }

        private SubjectScore view() {
            return new SubjectScore(key.code(), key.name(), sessions.size(), answered, correct,
                    answered == 0 ? null : rate(correct, answered));
        }
    }

    private static final class LessonAcc {
        private final String lessonId;
        private final String subjectCode;
        private final String subjectName;
        private final String title;
        private final String label;
        private int answered;
        private int correct;

        private LessonAcc(String lessonId, String subjectCode, String subjectName, String title, String label) {
            this.lessonId = lessonId;
            this.subjectCode = subjectCode;
            this.subjectName = subjectName;
            this.title = title;
            this.label = label;
        }

        private static LessonAcc from(Answer answer, SubjectKey subject) {
            return new LessonAcc(answer.lessonId() == null ? null : Long.toString(answer.lessonId()),
                    subject.code(), subject.name(), titleOf(answer), labelOf(answer));
        }

        private static LessonAcc waiting(LessonRound round, SubjectKey subject) {
            String title = round.lessonTitle() == null || round.lessonTitle().isBlank()
                    ? round.unitName() : round.lessonTitle();
            String label = round.textbookLabel() == null || round.textbookLabel().isBlank()
                    ? title : round.textbookLabel();
            return new LessonAcc(Long.toString(round.lessonId()), subject.code(), subject.name(), title, label);
        }

        private LessonScore view() {
            return new LessonScore(lessonId, subjectCode, subjectName, title, label, answered, correct,
                    answered == 0 ? null : rate(correct, answered));
        }
    }

    private static final class DayAcc {
        private final LocalDate day;
        private int answered;
        private int correct;

        private DayAcc(LocalDate day) {
            this.day = day;
        }

        private DayPoint view() {
            return new DayPoint(day.toString(), answered, correct, rate(correct, answered));
        }
    }

    private static final class WordAcc {
        private String spelling = "";
        private String writing = "";
        private int attempts;
        private int wrong;
        private boolean lastCorrect;
        private LocalDateTime lastAt;
        private LocalDateTime lastWrongAt;
        private long lastId;
        private long lastWrongId;
        private String source = "WEB";
        private Long lessonId;
        private String lessonLabel = "";
        private String lessonTitle = "";
        private String subjectCode = "";
        private String subjectName = "";

        private UnmasteredWord view() {
            return new UnmasteredWord(spelling, writing, wrong, attempts, !lastCorrect, source,
                    lessonId == null ? null : Long.toString(lessonId), lessonTitle, lessonLabel,
                    subjectCode, subjectName);
        }
    }

    private static final class LessonActionAcc {
        private final String lessonId;
        private final String title;
        private final String label;
        private final String subjectCode;
        private final List<String> words = new ArrayList<>();

        private LessonActionAcc(String lessonId, String title, String label, String subjectCode) {
            this.lessonId = lessonId;
            this.title = title;
            this.label = label;
            this.subjectCode = subjectCode;
        }

        private LessonAction view() {
            String mode = "yuwen".equals(subjectCode) ? "READ_ONLY" : "VOICE";
            return new LessonAction(lessonId, title, label, subjectCode, mode, List.copyOf(words));
        }
    }

    public record ParentReport(String range, String rangeLabel, String fromDate, String toDate, boolean empty,
                               int sessionCount, int remedialCount, int answered, int correct, double accuracy,
                               String summary, List<DayPoint> daily, List<SubjectScore> subjects,
                               List<LessonScore> lessons, List<GradePoint> gradingHistory, List<CauseCount> causes,
                               List<UnmasteredWord> unmastered, List<LessonAction> lessonActions) {
    }

    public record DayPoint(String date, int answered, int correct, double accuracy) {
    }

    public record SubjectScore(String code, String name, int sessionCount, int answered, int correct, Double accuracy) {
    }

    public record LessonScore(String lessonId, String subjectCode, String subjectName, String title, String label,
                              int answered, int correct, Double accuracy) {
    }

    public record GradePoint(String taskId, String lessonId, String subjectCode, String subjectName, String title,
                             String label, double score, String comment, Instant gradedAt, int correct, int total) {
    }

    public record CauseCount(String code, String label, int count) {
    }

    public record UnmasteredWord(String spelling, String writing, int wrongCount, int attemptCount, boolean lastWrong,
                                 String source, String lessonId, String lessonTitle, String lessonLabel,
                                 String subjectCode, String subjectName) {
    }

    public record LessonAction(String lessonId, String title, String label, String subjectCode, String mode,
                               List<String> words) {
    }
}
