package com.assistive.backend.practice;

import com.assistive.backend.config.VisionProperties;
import com.assistive.backend.practice.HandwritingRecognizer.ImageBytes;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

@Service
@Transactional
public class GradingService {
    static final String PHOTO = "PHOTO";
    private static final int MAX_IMAGES = 6;
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    private final JdbcClient jdbc;
    private final VisionProperties vision;
    private final FakeHandwritingRecognizer fake;
    private final OpenAiVisionRecognizer live;
    private final PhotoStore photos;

    public GradingService(JdbcClient jdbc, VisionProperties vision, FakeHandwritingRecognizer fake,
                          OpenAiVisionRecognizer live, PhotoStore photos) {
        this.jdbc = jdbc;
        this.vision = vision;
        this.fake = fake;
        this.live = live;
        this.photos = photos;
    }

    @Transactional(readOnly = true)
    public GradeView view(long userId, long taskId) {
        Sheet sheet = sheet(userId, taskId);
        return toView(sheet, null);
    }

    public GradeView grade(long userId, long taskId, List<ImageBytes> images) {
        if (images == null || images.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先选择照片");
        }
        if (images.size() > MAX_IMAGES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "一次最多 6 张照片");
        }
        for (ImageBytes image : images) {
            if (image.bytes() == null || image.bytes().length == 0 || image.bytes().length > MAX_BYTES) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "每张照片请小于 6MB");
            }
            String type = image.contentType() == null ? "" : image.contentType().toLowerCase();
            if (!type.startsWith("image/")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请上传图片");
            }
        }
        Sheet sheet = sheet(userId, taskId);
        requireFinished(sheet);
        List<Item> items = items(sheet.sessionId());
        if (items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这一课没有词语");
        }
        List<String> expected = items.stream().map(Item::expected).toList();
        List<String> writings;
        try {
            writings = recognizer().recognize(images, expected);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, ex.getMessage());
        }
        savePhotos(sheet.id(), images);
        saveMarks(sheet, items, writings, false);
        return toView(sheet(userId, taskId), null);
    }

    public GradeView manual(long userId, long taskId, List<String> writings) {
        Sheet sheet = sheet(userId, taskId);
        requireFinished(sheet);
        List<Item> items = items(sheet.sessionId());
        if (writings == null || writings.size() != items.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请按词语数量填写看到的写法");
        }
        saveMarks(sheet, items, writings, true);
        return toView(sheet(userId, taskId), null);
    }

    public GradeView override(long userId, long taskId, int position, String recognized, Boolean correct) {
        Sheet sheet = sheet(userId, taskId);
        requireFinished(sheet);
        MarkRow row = jdbc.sql("""
                SELECT id, position, expected_text, recognized, correct, detail, manual, item_id
                FROM grading_word WHERE sheet_id = :sheetId AND position = :position
                """).param("sheetId", sheet.id()).param("position", position).query(MarkRow.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "还没有这一题的批改"));
        String writing = recognized == null ? row.recognized() : recognized.strip();
        if (writing.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "写法太长");
        }
        HandwritingScore.Mark compared = HandwritingScore.compare(row.expectedText(), writing);
        boolean judged = correct == null ? compared.correct() : correct;
        String detail = judged ? "" : compared.detail();
        jdbc.sql("""
                UPDATE grading_word
                SET recognized = :recognized, correct = :correct, detail = :detail, manual = TRUE
                WHERE id = :id
                """).param("recognized", writing).param("correct", judged).param("detail", fit(detail, 255))
                .param("id", row.id()).update();
        writeItem(row.itemId(), row.expectedText(), writing, judged, detail);
        refreshSummary(sheet.id());
        return toView(sheet(userId, taskId), null);
    }

    @Transactional(readOnly = true)
    public StoredPhoto photo(long userId, long photoId) {
        PhotoFile found = jdbc.sql("""
                SELECT p.stored_name, p.content_type
                FROM grading_photo p
                JOIN grading_sheet s ON s.id = p.sheet_id
                WHERE p.id = :id AND s.user_id = :userId
                """).param("id", photoId).param("userId", userId).query(PhotoFile.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这张照片"));
        try {
            return new StoredPhoto(found.contentType(), photos.read(found.storedName()));
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这张照片");
        }
    }

    private void savePhotos(long sheetId, List<ImageBytes> images) {
        LocalDateTime now = now();
        for (ImageBytes image : images) {
            String stored;
            try {
                stored = photos.save(image.bytes(), image.contentType());
            } catch (Exception ex) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "照片没有保存下来");
            }
            jdbc.sql("""
                    INSERT INTO grading_photo (sheet_id, stored_name, content_type, created_at)
                    VALUES (:sheetId, :name, :type, :now)
                    """).param("sheetId", sheetId).param("name", stored)
                    .param("type", fit(image.contentType(), 40)).param("now", now).update();
        }
    }

    private void saveMarks(Sheet sheet, List<Item> items, List<String> writings, boolean manual) {
        jdbc.sql("DELETE FROM grading_word WHERE sheet_id = :id").param("id", sheet.id()).update();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            String writing = i < writings.size() && writings.get(i) != null ? writings.get(i).strip() : "";
            if (writing.length() > 128) {
                writing = writing.substring(0, 128);
            }
            HandwritingScore.Mark mark = HandwritingScore.compare(item.expected(), writing);
            jdbc.sql("""
                    INSERT INTO grading_word
                        (sheet_id, position, expected_text, recognized, correct, detail, manual, item_id)
                    VALUES (:sheetId, :position, :expected, :recognized, :correct, :detail, :manual, :itemId)
                    """).param("sheetId", sheet.id()).param("position", item.position())
                    .param("expected", fit(item.expected(), 64)).param("recognized", writing)
                    .param("correct", mark.correct()).param("detail", fit(mark.detail(), 255))
                    .param("manual", manual).param("itemId", item.id()).update();
            writeItem(item.id(), item.expected(), writing, mark.correct(), mark.detail());
        }
        refreshSummary(sheet.id());
    }

    private void writeItem(long itemId, String expected, String writing, boolean correct, String detail) {
        ErrorDiagnosis.Result diagnosis = null;
        if (!correct && !ErrorDiagnosis.letters(expected).isEmpty()) {
            diagnosis = ErrorDiagnosis.diagnose("unclassified", expected, writing, 0, null, null);
        }
        String hint = diagnosis == null ? detail : diagnosis.hint();
        jdbc.sql("""
                UPDATE practice_item
                SET submitted_answer = :answer, correct = :correct, answered_at = :now, source = 'PHOTO',
                    error_cause = :cause, error_rule = :rule, error_hint = :hint, near_miss = :near
                WHERE id = :id
                """).param("answer", writing).param("correct", correct).param("now", now())
                .param("cause", diagnosis == null ? null : diagnosis.cause())
                .param("rule", diagnosis == null ? null : diagnosis.rule())
                .param("hint", fit(hint, 255))
                .param("near", diagnosis == null ? null : diagnosis.nearMiss())
                .param("id", itemId).update();
    }

    private void refreshSummary(long sheetId) {
        List<Boolean> flags = jdbc.sql("SELECT correct FROM grading_word WHERE sheet_id = :id ORDER BY position")
                .param("id", sheetId).query(Boolean.class).list();
        int correct = (int) flags.stream().filter(Boolean.TRUE::equals).count();
        double score = HandwritingScore.score(correct, flags.size());
        String comment = HandwritingScore.comment(correct, flags.size());
        jdbc.sql("""
                UPDATE grading_sheet
                SET status = 'GRADED', score = :score, comment = :comment, graded_at = :now
                WHERE id = :id
                """).param("score", score).param("comment", comment).param("now", now()).param("id", sheetId).update();
    }

    private GradeView toView(Sheet sheet, String message) {
        List<WordMark> words = jdbc.sql("""
                SELECT position, expected_text, recognized, correct, detail, manual
                FROM grading_word WHERE sheet_id = :id ORDER BY position
                """).param("id", sheet.id()).query(WordRow.class).list().stream()
                .map(row -> new WordMark(row.position(), row.expectedText(), row.recognized(), row.correct(),
                        row.detail(), row.manual()))
                .toList();
        if (words.isEmpty()) {
            words = items(sheet.sessionId()).stream()
                    .map(item -> new WordMark(item.position(), item.expected(), "", false, "", false))
                    .toList();
        }
        List<PhotoRef> photos = jdbc.sql("""
                SELECT id, content_type FROM grading_photo WHERE sheet_id = :id ORDER BY id
                """).param("id", sheet.id()).query((rs, row) -> new PhotoRef(
                rs.getLong("id"), rs.getString("content_type"))).list();
        return new GradeView(Long.toString(sheet.taskId()), Long.toString(sheet.id()),
                Long.toString(sheet.sessionId()), sheet.label(), sheet.status(), sheet.score(),
                sheet.comment() == null ? "" : sheet.comment(), message == null ? "" : message, words,
                photos.stream().map(photo -> new PhotoView(Long.toString(photo.id()),
                        "/api/grading/photos/" + photo.id())).toList(),
                sheet.subjectCode() == null ? "" : sheet.subjectCode(),
                sheet.lessonId() == null ? "" : Long.toString(sheet.lessonId()));
    }

    private List<Item> items(long sessionId) {
        return jdbc.sql("""
                SELECT id, position, expected_spelling AS expected FROM practice_item
                WHERE session_id = :sessionId ORDER BY position
                """).param("sessionId", sessionId).query(Item.class).list();
    }

    private Sheet sheet(long userId, long taskId) {
        return jdbc.sql("""
                SELECT s.id, s.task_id, s.session_id, s.status, s.score, s.comment, t.textbook_label,
                       t.status AS task_status, t.subject_code, t.lesson_id
                FROM grading_sheet s
                JOIN lesson_task t ON t.id = s.task_id
                WHERE s.task_id = :taskId AND s.user_id = :userId
                """).param("taskId", taskId).param("userId", userId).query((rs, row) -> {
                    long lesson = rs.getLong("lesson_id");
                    Long lessonId = rs.wasNull() ? null : lesson;
                    return new Sheet(
                            rs.getLong("id"), rs.getLong("task_id"), rs.getLong("session_id"), rs.getString("status"),
                            rs.getObject("score") == null ? null : rs.getDouble("score"), rs.getString("comment"),
                            rs.getString("textbook_label"), rs.getString("task_status"), rs.getString("subject_code"),
                            lessonId);
                }).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这轮听写的批改"));
    }

    private static void requireFinished(Sheet sheet) {
        if (!"FINISHED".equals(sheet.taskStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "听写还没结束，先等念完或点结束");
        }
    }

    private HandwritingRecognizer recognizer() {
        return vision.fake() ? fake : live;
    }

    private static String fit(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record GradeView(String taskId, String sheetId, String sessionId, String textbookLabel, String status,
                            Double score, String comment, String message, List<WordMark> words, List<PhotoView> photos,
                            String subjectCode, String lessonId) {
    }

    public record WordMark(int position, String expected, String recognized, boolean correct, String detail,
                           boolean manual) {
    }

    public record PhotoView(String id, String url) {
    }

    public record StoredPhoto(String contentType, byte[] bytes) {
    }

    private record Sheet(long id, long taskId, long sessionId, String status, Double score, String comment,
                         String label, String taskStatus, String subjectCode, Long lessonId) {
    }

    private record Item(long id, int position, String expected) {
    }

    private record MarkRow(long id, int position, String expectedText, String recognized, boolean correct,
                           String detail, boolean manual, Long itemId) {
    }

    private record WordRow(int position, String expectedText, String recognized, boolean correct, String detail,
                           boolean manual) {
    }

    private record PhotoFile(String storedName, String contentType) {
    }

    private record PhotoRef(long id, String contentType) {
    }
}
