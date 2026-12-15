package com.assistive.backend.practice;

import tools.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@Transactional
public class PracticeQueryService {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final int MAX_EVENTS = 100;
    private static final int MAX_PAYLOAD = 8000;

    private final JdbcClient jdbc;
    private final DeviceBindingService bindings;

    public PracticeQueryService(JdbcClient jdbc, DeviceBindingService bindings) {
        this.jdbc = jdbc;
        this.bindings = bindings;
    }

    public int saveEvents(long userId, JsonNode body) {
        JsonNode events = body != null && body.isArray() ? body : body == null ? null : body.get("events");
        if (events == null || !events.isArray() || events.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供事件列表");
        }
        if (events.size() > MAX_EVENTS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "一次最多上报 100 条过程事件");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int saved = 0;
        for (JsonNode event : events) {
            if (event == null || !event.isObject()) {
                continue;
            }
            String payload = event.toString();
            if (payload.length() > MAX_PAYLOAD) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单条过程事件过长");
            }
            String deviceId = text(event, "deviceId", "device_id", "device");
            long owner = deviceId.isBlank() ? userId : bindings.resolve(deviceId, userId);
            jdbc.sql("""
                    INSERT INTO practice_event (user_id, session_key, event_type, occurred_at, source, payload, created_at)
                    VALUES (:userId, :sessionKey, :eventType, :occurredAt, :source, :payload, :createdAt)
                    """).param("userId", owner).param("sessionKey", text(event, "sessionId", "session_id", "session"))
                    .param("eventType", limit(text(event, "type", "event", "eventType", "event_type"), 40, "unknown"))
                    .param("occurredAt", time(event)).param("source", source(event))
                    .param("payload", payload).param("createdAt", now).update();
            saved++;
        }
        if (saved == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "没有可保存的过程事件");
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public List<AttemptView> attempts(long userId) {
        return jdbc.sql("""
                SELECT i.id, s.id AS session_id, s.unit_name, i.expected_spelling, i.submitted_answer, i.correct,
                       i.elapsed_ms, i.response_ms, i.repeat_count, i.pause_ms, i.asr_text, i.source,
                       i.knowledge_code, COALESCE(k.name, i.knowledge_code) AS knowledge_name, i.answered_at,
                       i.error_hint, CASE WHEN s.source_session_id IS NULL THEN 0 ELSE 1 END AS remedial
                FROM practice_item i
                JOIN practice_session s ON s.id = i.session_id
                LEFT JOIN practice_knowledge k ON k.code = i.knowledge_code
                WHERE s.user_id = :userId AND i.answered_at IS NOT NULL
                ORDER BY i.answered_at DESC, i.id DESC
                LIMIT 100
                """).param("userId", userId).query(AttemptRow.class).list().stream()
                .map(row -> {
                    ErrorDiagnosis.Result diagnosis = diagnosis(row);
                    return new AttemptView(id(row.id()), id(row.sessionId()), row.unitName(), row.expectedSpelling(),
                            row.submittedAnswer(), Boolean.TRUE.equals(row.correct()), row.elapsedMs(), row.responseMs(),
                            row.repeatCount() == null ? 0 : row.repeatCount(), row.pauseMs(), row.asrText(),
                            row.source() == null ? "WEB" : row.source(), row.knowledgeCode(), row.knowledgeName(),
                            instant(row.answeredAt()), diagnosis.cause(), diagnosis.causeLabel(), diagnosis.hint(),
                            diagnosis.rule(), diagnosis.nearMiss(), row.remedial());
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public List<EventView> events(long userId, String sessionKey) {
        String sql = """
                SELECT id, session_key, event_type, occurred_at, source, payload
                FROM practice_event
                WHERE user_id = :userId
                """ + (sessionKey == null || sessionKey.isBlank() ? "" : " AND session_key = :sessionKey ") + """
                ORDER BY id
                LIMIT 200
                """;
        var query = jdbc.sql(sql).param("userId", userId);
        if (sessionKey != null && !sessionKey.isBlank()) {
            query = query.param("sessionKey", sessionKey.strip());
        }
        return query.query(EventRow.class).list().stream()
                .map(row -> new EventView(id(row.id()), row.sessionKey(), row.eventType(), instant(row.occurredAt()),
                        row.source(), row.payload()))
                .toList();
    }

    @Transactional(readOnly = true)
    public ReportView report(long userId) {
        List<AttemptRow> rows = jdbc.sql("""
                SELECT i.id, s.id AS session_id, s.unit_name, i.expected_spelling, i.submitted_answer, i.correct,
                       i.elapsed_ms, i.response_ms, i.repeat_count, i.pause_ms, i.asr_text, i.source,
                       i.knowledge_code, COALESCE(k.name, i.knowledge_code) AS knowledge_name, i.answered_at,
                       i.error_hint, CASE WHEN s.source_session_id IS NULL THEN 0 ELSE 1 END AS remedial
                FROM practice_item i
                JOIN practice_session s ON s.id = i.session_id
                LEFT JOIN practice_knowledge k ON k.code = i.knowledge_code
                WHERE s.user_id = :userId AND i.answered_at IS NOT NULL
                """).param("userId", userId).query(AttemptRow.class).list();
        Map<String, MutableConcept> concepts = new LinkedHashMap<>();
        long elapsedSum = 0;
        int elapsedCount = 0;
        int repeats = 0;
        int correct = 0;
        int cannotRead = 0;
        int unstable = 0;
        int confused = 0;
        for (AttemptRow row : rows) {
            MutableConcept concept = concepts.computeIfAbsent(row.knowledgeCode(),
                    code -> new MutableConcept(code, row.knowledgeName()));
            concept.answered++;
            ErrorDiagnosis.Result diagnosis = diagnosis(row);
            if (Boolean.TRUE.equals(row.correct())) {
                concept.correct++;
                correct++;
            } else if (row.expectedSpelling() != null && !concept.wrongWords.contains(row.expectedSpelling())) {
                concept.wrongWords.add(row.expectedSpelling());
            }
            if (diagnosis.cause() != null) {
                concept.mistakes.add(new MistakeView(id(row.id()), row.expectedSpelling(), row.submittedAnswer(),
                        diagnosis.cause(), diagnosis.causeLabel(), diagnosis.hint(), diagnosis.rule(),
                        diagnosis.nearMiss(), row.repeatCount() == null ? 0 : row.repeatCount(),
                        row.pauseMs(), row.responseMs()));
                switch (diagnosis.cause()) {
                    case ErrorDiagnosis.CANNOT_READ -> {
                        concept.cannotRead++;
                        cannotRead++;
                    }
                    case ErrorDiagnosis.UNSTABLE -> {
                        concept.unstable++;
                        unstable++;
                    }
                    case ErrorDiagnosis.CONFUSED -> {
                        concept.confused++;
                        confused++;
                    }
                    default -> {
                    }
                }
            }
            if (row.elapsedMs() != null) {
                concept.elapsedSum += row.elapsedMs();
                concept.elapsedCount++;
                elapsedSum += row.elapsedMs();
                elapsedCount++;
            }
            int repeat = row.repeatCount() == null ? 0 : row.repeatCount();
            concept.repeats += repeat;
            repeats += repeat;
        }
        List<ConceptReport> conceptReports = new ArrayList<>(concepts.values().stream()
                .map(concept -> new ConceptReport(concept.code, concept.name, concept.answered, concept.correct,
                        rate(concept.correct, concept.answered),
                        concept.elapsedCount == 0 ? null : concept.elapsedSum / concept.elapsedCount,
                        concept.answered == 0 ? 0 : (double) concept.repeats / concept.answered,
                        List.copyOf(concept.wrongWords),
                        causeCounts(concept.cannotRead, concept.unstable, concept.confused),
                        List.copyOf(concept.mistakes)))
                .toList());
        conceptReports.sort(Comparator.comparingInt(concept -> knowledgeOrder(concept.code())));
        return new ReportView(rows.size(), correct, rate(correct, rows.size()),
                elapsedCount == 0 ? null : elapsedSum / elapsedCount, repeats,
                causeCounts(cannotRead, unstable, confused), conceptReports);
    }

    @Transactional(readOnly = true)
    public DeviceActivity deviceActivity(long userId) {
        LocalDateTime lastAnswer = oneTime(jdbc.sql("""
                SELECT MAX(i.answered_at) AS value
                FROM practice_item i JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId AND i.source = 'DEVICE' AND i.answered_at IS NOT NULL
                """).param("userId", userId));
        LocalDateTime start = LocalDate.now(SHANGHAI).atStartOfDay(SHANGHAI).withZoneSameInstant(ZoneOffset.UTC)
                .toLocalDateTime();
        int today = jdbc.sql("""
                SELECT COUNT(*)
                FROM practice_item i JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId AND i.source = 'DEVICE' AND i.answered_at >= :start
                """).param("userId", userId).param("start", start).query(Long.class).single().intValue();
        LocalDateTime lastEvent = oneTime(jdbc.sql("""
                SELECT MAX(COALESCE(occurred_at, created_at)) AS value FROM practice_event WHERE user_id = :userId
                """).param("userId", userId));
        return new DeviceActivity(instant(lastAnswer), today, instant(lastEvent),
                "这里显示最近一次设备作答和今天的设备作答数，不代表设备此刻在线。今天按北京时间计算。");
    }

    @Transactional(readOnly = true)
    public RemediationView remediation(long userId) {
        List<WrongRow> wrongs = jdbc.sql("""
                SELECT i.id, i.expected_spelling, i.submitted_answer, i.knowledge_code,
                       COALESCE(k.name, i.knowledge_code) AS knowledge_name,
                       i.repeat_count, i.pause_ms, i.response_ms
                FROM practice_item i
                JOIN practice_session s ON s.id = i.session_id
                LEFT JOIN practice_knowledge k ON k.code = i.knowledge_code
                WHERE s.user_id = :userId AND i.answered_at IS NOT NULL AND i.correct = FALSE
                ORDER BY i.answered_at DESC, i.id DESC
                LIMIT 30
                """).param("userId", userId).query(WrongRow.class).list();
        List<RemedialPlanner.Word> catalog = jdbc.sql("""
                SELECT spelling, meaning, knowledge_code
                FROM practice_word WHERE enabled = TRUE
                ORDER BY unit_id, sort_order, id
                """).query(RemedialPlanner.Word.class).list();
        List<Suggestion> suggestions = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (WrongRow row : wrongs) {
            if (suggestions.size() >= 8) {
                break;
            }
            ErrorDiagnosis.Result diagnosis = ErrorDiagnosis.diagnose(row.knowledgeCode(), row.expectedSpelling(),
                    row.submittedAnswer(), row.repeatCount(), row.pauseMs(), row.responseMs());
            if (diagnosis.cause() == null || !seen.add(diagnosis.cause() + ":" + row.expectedSpelling())) {
                continue;
            }
            String zh = catalog.stream()
                    .filter(word -> word.spelling() != null && word.spelling().equalsIgnoreCase(row.expectedSpelling()))
                    .map(RemedialPlanner.Word::meaning)
                    .findFirst()
                    .orElse(row.expectedSpelling());
            RemedialPlanner.Plan plan = RemedialPlanner.plan(diagnosis.cause(), diagnosis.rule(), row.knowledgeCode(),
                    row.expectedSpelling(), zh, diagnosis.hint(), catalog);
            if (plan == null) {
                continue;
            }
            suggestions.add(new Suggestion(id(row.id()), diagnosis.cause(), diagnosis.causeLabel(),
                    row.knowledgeCode(), row.knowledgeName(), row.expectedSpelling(),
                    row.submittedAnswer() == null ? "" : row.submittedAnswer(), diagnosis.hint(),
                    plan.strategy(), plan.strategyLabel(), plan.word(), plan.zh(), plan.prompt()));
        }
        return new RemediationView(suggestions,
                "推荐来自最近答错的题，按错因使用固定规则。语音补练在一轮听写结束后用同一套规则出题。"
                        + "这里还不会自动安排多天的课，也不会改词表。");
    }

    private static String text(JsonNode event, String... names) {
        for (String name : names) {
            JsonNode value = event.get(name);
            if (value != null && !value.isNull() && !value.asText().isBlank()) {
                return value.asText().strip();
            }
        }
        return "";
    }

    private static String limit(String value, int max, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String clean = value.strip();
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private static String source(JsonNode event) {
        String value = text(event, "source").toUpperCase();
        return value.equals("WEB") ? "WEB" : "DEVICE";
    }

    private static LocalDateTime time(JsonNode event) {
        String raw = text(event, "at", "timestamp", "occurredAt", "occurred_at", "time");
        if (raw.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDateTime.parse(raw);
            } catch (DateTimeParseException ignoredAgain) {
                return null;
            }
        }
    }

    private static LocalDateTime oneTime(org.springframework.jdbc.core.simple.JdbcClient.StatementSpec query) {
        return query.query((rs, row) -> {
            java.sql.Timestamp value = rs.getTimestamp("value");
            return value == null ? null : value.toLocalDateTime();
        }).single();
    }

    private static ErrorDiagnosis.Result diagnosis(AttemptRow row) {
        if (Boolean.TRUE.equals(row.correct())) {
            return new ErrorDiagnosis.Result(null, null, null, null, 1);
        }
        if (ErrorDiagnosis.letters(row.expectedSpelling()).isEmpty()) {
            return new ErrorDiagnosis.Result(null, null, null, row.errorHint(), 0);
        }
        return ErrorDiagnosis.diagnose(row.knowledgeCode(), row.expectedSpelling(), row.submittedAnswer(),
                row.repeatCount(), row.pauseMs(), row.responseMs());
    }

    private static List<CauseCount> causeCounts(int cannotRead, int unstable, int confused) {
        return List.of(
                new CauseCount(ErrorDiagnosis.CANNOT_READ, ErrorDiagnosis.label(ErrorDiagnosis.CANNOT_READ), cannotRead),
                new CauseCount(ErrorDiagnosis.UNSTABLE, ErrorDiagnosis.label(ErrorDiagnosis.UNSTABLE), unstable),
                new CauseCount(ErrorDiagnosis.CONFUSED, ErrorDiagnosis.label(ErrorDiagnosis.CONFUSED), confused));
    }

    private static int knowledgeOrder(String code) {
        int index = List.of("silent_e", "sh", "ch", "double_consonant", "ee", "oa").indexOf(code);
        return index < 0 ? Integer.MAX_VALUE : index;
    }

    private static double rate(int correct, int total) {
        return total == 0 ? 0 : Math.round(1000.0 * correct / total) / 10.0;
    }

    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static String id(long value) {
        return Long.toString(value);
    }

    public record AttemptView(String itemId, String sessionId, String unitName, String spelling, String answer,
                               boolean correct, Long elapsedMs, Long responseMs, int repeatCount, Long pauseMs,
                               String asrText, String source, String knowledgeCode, String knowledgeName,
                               Instant answeredAt, String errorCause, String errorCauseLabel, String hint,
                               String rule, double nearMiss, boolean remedial) {
    }

    public record Suggestion(String itemId, String cause, String causeLabel, String knowledgeCode,
                             String knowledgeName, String spelling, String answer, String hint, String strategy,
                             String strategyLabel, String practiceWord, String practiceMeaning, String prompt) {
    }

    public record RemediationView(List<Suggestion> suggestions, String note) {
    }

    public record EventView(String id, String sessionKey, String eventType, Instant occurredAt, String source,
                             String payload) {
    }

    public record CauseCount(String code, String label, int count) {
    }

    public record MistakeView(String itemId, String spelling, String answer, String errorCause,
                               String errorCauseLabel, String hint, String rule, double nearMiss,
                               int repeatCount, Long pauseMs, Long responseMs) {
    }

    public record ConceptReport(String code, String name, int answered, int correct, double accuracy,
                                 Long avgElapsedMs, double avgRepeats, List<String> wrongWords,
                                 List<CauseCount> causes, List<MistakeView> mistakes) {
    }

    public record ReportView(int answered, int correct, double accuracy, Long avgElapsedMs, int totalRepeats,
                              List<CauseCount> causes, List<ConceptReport> concepts) {
    }

    public record DeviceActivity(Instant lastDeviceAnswerAt, int deviceAnswersToday, Instant lastEventAt, String note) {
    }

    private record AttemptRow(long id, long sessionId, String unitName, String expectedSpelling, String submittedAnswer,
                               Boolean correct, Long elapsedMs, Long responseMs, Integer repeatCount, Long pauseMs,
                               String asrText, String source, String knowledgeCode, String knowledgeName,
                               LocalDateTime answeredAt, String errorHint, boolean remedial) {
    }

    private record WrongRow(long id, String expectedSpelling, String submittedAnswer, String knowledgeCode,
                            String knowledgeName, Integer repeatCount, Long pauseMs, Long responseMs) {
    }

    private record EventRow(long id, String sessionKey, String eventType, LocalDateTime occurredAt, String source,
                             String payload) {
    }

    private static final class MutableConcept {
        private final String code;
        private final String name;
        private int answered;
        private int correct;
        private long elapsedSum;
        private int elapsedCount;
        private int repeats;
        private int cannotRead;
        private int unstable;
        private int confused;
        private final List<String> wrongWords = new ArrayList<>();
        private final List<MistakeView> mistakes = new ArrayList<>();

        private MutableConcept(String code, String name) {
            this.code = code;
            this.name = name;
        }
    }
}
