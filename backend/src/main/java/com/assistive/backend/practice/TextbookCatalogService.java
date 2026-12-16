package com.assistive.backend.practice;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 科目 → 版本 → 年级册 → 课 → 词语。初始化数据一律待核对，核对之后可以改词并标成已核对。
 */
@Service
@Transactional
public class TextbookCatalogService {
    private final JdbcClient jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public TextbookCatalogService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 按 catalog.json 补上还没有的册。科目、版本按 code 复用。
     * 年级和上下册已经在库里的，整册跳过，不改课次、词语和 id。
     */
    public void seedMissing() {
        JsonNode root = readCatalog();
        for (JsonNode book : root.path("books")) {
            long subjectId = findOrCreateSubject(book.path("subject"));
            long editionId = findOrCreateEdition(subjectId, book.path("edition"));
            JsonNode volume = book.path("volume");
            if (volumeExists(editionId, volume)) {
                continue;
            }
            long volumeId = insertVolume(editionId, volume);
            int order = 1;
            for (JsonNode lesson : book.path("lessons")) {
                insertLesson(volumeId, lesson, order++);
            }
        }
    }

    private long findOrCreateSubject(JsonNode node) {
        String code = node.path("code").asString();
        var found = jdbc.sql("SELECT id FROM textbook_subject WHERE code = :code")
                .param("code", code).query(Long.class).optional();
        if (found.isPresent()) {
            return found.get();
        }
        return insertSubject(node);
    }

    private long findOrCreateEdition(long subjectId, JsonNode node) {
        String code = node.path("code").asString();
        var found = jdbc.sql("SELECT id FROM textbook_edition WHERE code = :code")
                .param("code", code).query(Long.class).optional();
        if (found.isPresent()) {
            return found.get();
        }
        return insertEdition(subjectId, node);
    }

    private boolean volumeExists(long editionId, JsonNode node) {
        Integer count = jdbc.sql("""
                SELECT COUNT(*) FROM textbook_volume
                WHERE edition_id = :editionId AND grade = :grade AND term = :term
                """).param("editionId", editionId).param("grade", node.path("grade").asInt())
                .param("term", node.path("term").asString()).query(Integer.class).single();
        return count != null && count > 0;
    }

    /**
     * 已经初始化过的库，词语表没收录、但写字表有生字的课仍是空的。只补这些空课，不覆盖用户改过的词。
     */
    public void fillWritingSupplements() {
        String note = "补充，待核对。来自统编版六年级上册写字表，不是书后词语表。";
        String empty = "书后词语表没有收录这一课";
        Map<String, List<String>> extras = Map.of(
                "03", List.of("德", "鹊", "蝉"),
                "05", List.of("律", "崖", "渡", "索"),
                "18", List.of("涯", "莺"),
                "22", List.of("哉", "巍", "弦", "锦", "曝", "矣"));
        for (var entry : extras.entrySet()) {
            var found = jdbc.sql("""
                    SELECT l.id, l.source_note,
                           (SELECT COUNT(*) FROM textbook_word w WHERE w.lesson_id = l.id) AS word_count
                    FROM textbook_lesson l
                    JOIN textbook_volume v ON v.id = l.volume_id
                    JOIN textbook_edition e ON e.id = v.edition_id
                    WHERE e.code = 'tongbian' AND v.grade = 6 AND v.term = '上' AND l.code = :code
                    """).param("code", entry.getKey()).query((rs, row) -> new EmptyLesson(
                    rs.getLong("id"), rs.getString("source_note"), rs.getInt("word_count"))).optional();
            if (found.isEmpty() || found.get().wordCount() > 0 || !empty.equals(found.get().sourceNote())) {
                continue;
            }
            long lessonId = found.get().id();
            int order = 1;
            for (String word : entry.getValue()) {
                jdbc.sql("""
                        INSERT INTO textbook_word (lesson_id, word, meaning, sort_order, verified)
                        VALUES (:lessonId, :word, '', :sort, FALSE)
                        """).param("lessonId", lessonId).param("word", word).param("sort", order++).update();
            }
            jdbc.sql("UPDATE textbook_lesson SET source_note = :note, verified = FALSE WHERE id = :id")
                    .param("note", note).param("id", lessonId).update();
        }
    }

    @Transactional(readOnly = true)
    public List<SubjectNode> tree() {
        List<SubjectNode> subjects = new ArrayList<>();
        for (IdName subject : jdbc.sql("""
                SELECT id, code, name FROM textbook_subject ORDER BY sort_order, id
                """).query(IdName.class).list()) {
            List<EditionNode> editions = new ArrayList<>();
            for (IdName edition : jdbc.sql("""
                    SELECT id, code, name FROM textbook_edition WHERE subject_id = :id ORDER BY sort_order, id
                    """).param("id", subject.id()).query(IdName.class).list()) {
                List<VolumeNode> volumes = new ArrayList<>();
                for (VolumeRow volume : jdbc.sql("""
                        SELECT id, grade, term, title, verified FROM textbook_volume
                        WHERE edition_id = :id ORDER BY sort_order, id
                        """).param("id", edition.id()).query(VolumeRow.class).list()) {
                    List<LessonNode> lessons = jdbc.sql("""
                            SELECT l.id, l.code, l.title, l.verified, l.source_note,
                                   (SELECT COUNT(*) FROM textbook_word w WHERE w.lesson_id = l.id) AS word_count
                            FROM textbook_lesson l WHERE l.volume_id = :id ORDER BY l.sort_order, l.id
                            """).param("id", volume.id()).query(LessonRow.class).list().stream()
                            .map(row -> new LessonNode(row.id(), row.code(), row.title(), row.verified(),
                                    row.sourceNote(), row.wordCount()))
                            .toList();
                    volumes.add(new VolumeNode(volume.id(), volume.grade(), volume.term(), volume.title(),
                            volume.verified(), lessons));
                }
                editions.add(new EditionNode(edition.id(), edition.code(), edition.name(), volumes));
            }
            subjects.add(new SubjectNode(subject.id(), subject.code(), subject.name(), editions));
        }
        return subjects;
    }

    @Transactional(readOnly = true)
    public LessonDetail lesson(long lessonId) {
        LessonMeta meta = meta(lessonId);
        List<WordRow> words = words(lessonId);
        return new LessonDetail(meta.id(), meta.subjectCode(), meta.subjectName(), meta.editionName(),
                meta.grade(), meta.term(), meta.volumeTitle(), meta.volumeVerified(), meta.code(), meta.title(),
                meta.verified(), meta.sourceNote(), meta.textbookLabel(),
                words.stream().map(word -> new WordView(word.id(), word.word(), word.meaning(), word.verified())).toList());
    }

    public LessonDetail replaceWords(long lessonId, boolean verified, List<WordWrite> incoming) {
        meta(lessonId);
        List<WordWrite> clean = clean(incoming);
        jdbc.sql("DELETE FROM textbook_word WHERE lesson_id = :id").param("id", lessonId).update();
        int order = 1;
        for (WordWrite word : clean) {
            jdbc.sql("""
                    INSERT INTO textbook_word (lesson_id, word, meaning, sort_order, verified)
                    VALUES (:lessonId, :word, :meaning, :sortOrder, :verified)
                    """).param("lessonId", lessonId).param("word", word.word()).param("meaning", word.meaning())
                    .param("sortOrder", order++).param("verified", verified).update();
        }
        jdbc.sql("UPDATE textbook_lesson SET verified = :verified, source_note = '' WHERE id = :id")
                .param("verified", verified).param("id", lessonId).update();
        return lesson(lessonId);
    }

    public VolumeFlag verifyVolume(long volumeId, boolean verified) {
        int updated = jdbc.sql("UPDATE textbook_volume SET verified = :verified WHERE id = :id")
                .param("verified", verified).param("id", volumeId).update();
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这册教材");
        }
        return new VolumeFlag(volumeId, verified);
    }

    LessonMeta meta(long lessonId) {
        return jdbc.sql("""
                SELECT l.id, s.code AS subject_code, s.name AS subject_name, e.name AS edition_name,
                       v.grade, v.term, v.title AS volume_title, v.verified AS volume_verified,
                       l.code, l.title, l.verified, l.source_note
                FROM textbook_lesson l
                JOIN textbook_volume v ON v.id = l.volume_id
                JOIN textbook_edition e ON e.id = v.edition_id
                JOIN textbook_subject s ON s.id = e.subject_id
                WHERE l.id = :id
                """).param("id", lessonId).query((rs, row) -> new LessonMeta(
                rs.getLong("id"), rs.getString("subject_code"), rs.getString("subject_name"),
                rs.getString("edition_name"), rs.getInt("grade"), rs.getString("term"),
                rs.getString("volume_title"), rs.getBoolean("volume_verified"), rs.getString("code"),
                rs.getString("title"), rs.getBoolean("verified"), rs.getString("source_note"))).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这一课"));
    }

    List<WordRow> words(long lessonId) {
        return jdbc.sql("""
                SELECT id, word, meaning, verified FROM textbook_word
                WHERE lesson_id = :id ORDER BY sort_order, id
                """).param("id", lessonId).query(WordRow.class).list();
    }

    private List<WordWrite> clean(List<WordWrite> incoming) {
        if (incoming == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供词语列表");
        }
        if (incoming.size() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "一课最多 200 个词");
        }
        List<WordWrite> clean = new ArrayList<>();
        for (WordWrite word : incoming) {
            String text = word == null || word.word() == null ? "" : word.word().strip();
            String meaning = word == null || word.meaning() == null ? "" : word.meaning().strip();
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > 64 || meaning.length() > 160) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "词语或释义太长");
            }
            clean.add(new WordWrite(text, meaning));
        }
        return clean;
    }

    private JsonNode readCatalog() {
        ClassPathResource resource = new ClassPathResource("textbooks/catalog.json");
        try (InputStream in = resource.getInputStream()) {
            return json.readTree(in);
        } catch (IOException ex) {
            throw new IllegalStateException("读不到教材词表 textbooks/catalog.json", ex);
        }
    }

    private long insertSubject(JsonNode node) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO textbook_subject (code, name, sort_order) VALUES (:code, :name, :sort)
                """).param("code", node.path("code").asString()).param("name", node.path("name").asString())
                .param("sort", node.path("sort").asInt()).update(key, "id");
        return key.getKey().longValue();
    }

    private long insertEdition(long subjectId, JsonNode node) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO textbook_edition (subject_id, code, name, sort_order)
                VALUES (:subjectId, :code, :name, :sort)
                """).param("subjectId", subjectId).param("code", node.path("code").asString())
                .param("name", node.path("name").asString()).param("sort", node.path("sort").asInt())
                .update(key, "id");
        return key.getKey().longValue();
    }

    private long insertVolume(long editionId, JsonNode node) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO textbook_volume (edition_id, grade, term, title, sort_order, verified)
                VALUES (:editionId, :grade, :term, :title, :sort, FALSE)
                """).param("editionId", editionId).param("grade", node.path("grade").asInt())
                .param("term", node.path("term").asString()).param("title", node.path("title").asString())
                .param("sort", node.path("sort").asInt()).update(key, "id");
        return key.getKey().longValue();
    }

    private void insertLesson(long volumeId, JsonNode node, int order) {
        JsonNode words = node.path("words");
        String note = node.path("note").asString("");
        if (note.isBlank()) {
            note = words.isEmpty() ? "书后词语表没有收录这一课" : "";
        }
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO textbook_lesson (volume_id, code, title, sort_order, verified, source_note)
                VALUES (:volumeId, :code, :title, :sort, FALSE, :note)
                """).param("volumeId", volumeId).param("code", node.path("code").asString())
                .param("title", node.path("title").asString()).param("sort", order).param("note", note)
                .update(key, "id");
        long lessonId = key.getKey().longValue();
        int wordOrder = 1;
        for (JsonNode word : words) {
            jdbc.sql("""
                    INSERT INTO textbook_word (lesson_id, word, meaning, sort_order, verified)
                    VALUES (:lessonId, :word, :meaning, :sort, FALSE)
                    """).param("lessonId", lessonId).param("word", word.path("word").asString())
                    .param("meaning", word.path("meaning").asString("")).param("sort", wordOrder++).update();
        }
    }

    public record SubjectNode(long id, String code, String name, List<EditionNode> editions) {
    }

    public record EditionNode(long id, String code, String name, List<VolumeNode> volumes) {
    }

    public record VolumeNode(long id, int grade, String term, String title, boolean verified, List<LessonNode> lessons) {
    }

    public record LessonNode(long id, String code, String title, boolean verified, String sourceNote, int wordCount) {
    }

    public record WordView(long id, String word, String meaning, boolean verified) {
    }

    public record LessonDetail(long id, String subjectCode, String subjectName, String editionName, int grade,
                                String term, String volumeTitle, boolean volumeVerified, String code, String title,
                                boolean verified, String sourceNote, String textbookLabel, List<WordView> words) {
    }

    public record WordWrite(String word, String meaning) {
    }

    public record VolumeFlag(long id, boolean verified) {
    }

    private record EmptyLesson(long id, String sourceNote, int wordCount) {
    }

    private record IdName(long id, String code, String name) {
    }

    private record VolumeRow(long id, int grade, String term, String title, boolean verified) {
    }

    private record LessonRow(long id, String code, String title, boolean verified, String sourceNote, int wordCount) {
    }

    record WordRow(long id, String word, String meaning, boolean verified) {
    }

    record LessonMeta(long id, String subjectCode, String subjectName, String editionName, int grade, String term,
                       String volumeTitle, boolean volumeVerified, String code, String title, boolean verified,
                       String sourceNote) {
        String textbookLabel() {
            return subjectName + " · " + editionName + " · " + grade + "年级" + term + "册 · " + code + " " + title;
        }

        String shortLabel() {
            String kind = "yuwen".equals(subjectCode) ? "语文" : "英语";
            return kind + grade + term + " · " + code + " " + title;
        }
    }
}
