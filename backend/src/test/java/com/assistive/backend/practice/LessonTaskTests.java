package com.assistive.backend.practice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LessonTaskTests {
    private static final String TOKEN = "test-device-token";
    private static final String DEVICE = "lesson-task-test";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TextbookCatalogService catalogService;

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private String jwt;
    private long userId;

    @BeforeEach
    void reset() throws Exception {
        userId = jdbc.sql("SELECT id FROM sys_user WHERE username = 'device-demo'")
                .query(Long.class).optional().orElseThrow();
        jdbc.sql("""
                DELETE p FROM grading_photo p INNER JOIN grading_sheet s ON s.id = p.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("""
                DELETE w FROM grading_word w INNER JOIN grading_sheet s ON s.id = w.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM grading_sheet WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM lesson_task WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_event WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("""
                DELETE i FROM practice_item i
                INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
        HttpResult login = post("/auth/login",
                "{\"username\":\"device-demo\",\"password\":\"test-device-pass\"}", Map.of());
        assertEquals(200, login.status(), login.body().toString());
        jwt = login.body().path("data").path("token").asText();
        send("DELETE", "/api/account/device", "", auth());
    }

    @AfterEach
    void unbind() throws Exception {
        jdbc.sql("""
                DELETE p FROM grading_photo p INNER JOIN grading_sheet s ON s.id = p.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("""
                DELETE w FROM grading_word w INNER JOIN grading_sheet s ON s.id = w.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM grading_sheet WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM lesson_task WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_event WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("""
                DELETE i FROM practice_item i
                INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
        if (jwt != null) {
            send("DELETE", "/api/account/device", "", auth());
        }
    }

    @Test
    void catalogIsUnverifiedAndOriginalVocabularyStays() throws Exception {
        HttpResult tree = get("/api/textbooks/tree", auth());
        assertEquals(200, tree.status(), tree.body().toString());
        JsonNode subjects = tree.body().path("data");
        assertTrue(subjects.size() >= 2);
        JsonNode chinese = findCode(subjects, "yuwen");
        JsonNode english = findCode(subjects, "english");
        assertFalse(chinese.path("editions").get(0).path("volumes").get(0).path("verified").asBoolean());
        assertFalse(english.path("editions").get(0).path("volumes").get(0).path("verified").asBoolean());
        long grassland = lessonId(chinese, "草原");
        HttpResult detail = get("/api/textbooks/lessons/" + grassland, auth());
        assertEquals(200, detail.status(), detail.body().toString());
        assertFalse(detail.body().path("data").path("verified").asBoolean());
        assertEquals("绿毯", detail.body().path("data").path("words").get(0).path("word").asText());
        assertTrue(detail.body().path("data").path("words").size() >= 10);
        long poemId = lessonIn(chinese, 6, "上", "古诗词三首");
        HttpResult poem = get("/api/textbooks/lessons/" + poemId, auth());
        assertEquals(3, poem.body().path("data").path("words").size());
        assertEquals("德", poem.body().path("data").path("words").get(0).path("word").asText());
        assertTrue(poem.body().path("data").path("sourceNote").asText().contains("写字表"));
        long empty = lessonId(chinese, "金色的鱼钩");
        HttpResult hook = get("/api/textbooks/lessons/" + empty, auth());
        assertEquals(0, hook.body().path("data").path("words").size());

        HttpResult units = get("/api/vocabulary/units", auth());
        assertEquals(200, units.status(), units.body().toString());
        boolean hidden = false;
        boolean classic = false;
        for (JsonNode unit : units.body().path("data")) {
            if ("按课听写".equals(unit.path("name").asText())) {
                hidden = true;
            }
            if ("词尾不发音的 e".equals(unit.path("name").asText())) {
                classic = true;
            }
        }
        assertFalse(hidden);
        assertTrue(classic);
    }

    @Test
    void laterVolumesImportWithoutChangingGradeSixVolumeOne() throws Exception {
        HttpResult tree = get("/api/textbooks/tree", auth());
        JsonNode subjects = tree.body().path("data");
        assertEquals(2, subjects.size());
        JsonNode chinese = findCode(subjects, "yuwen");
        JsonNode english = findCode(subjects, "english");
        assertEquals(1, chinese.path("editions").size());
        assertEquals("tongbian", chinese.path("editions").get(0).path("code").asText());
        assertEquals(1, english.path("editions").size());
        assertEquals("pep-grade3", english.path("editions").get(0).path("code").asText());
        assertVolumeTitles(chinese, "一年级上册", "一年级下册", "二年级上册", "二年级下册",
                "三年级上册", "三年级下册", "四年级上册", "四年级下册",
                "五年级上册", "五年级下册", "六年级上册", "六年级下册");
        assertVolumeTitles(english, "三年级上册", "三年级下册", "四年级上册", "四年级下册",
                "五年级上册", "五年级下册", "六年级上册", "六年级下册");

        JsonNode chineseSix = volume(chinese, 6, "上");
        assertEquals(28, chineseSix.path("lessons").size());
        for (int i = 0; i < 28; i++) {
            assertEquals(String.format("%02d", i + 1), chineseSix.path("lessons").get(i).path("code").asText());
        }
        assertEquals("草原", chineseSix.path("lessons").get(0).path("title").asText());
        assertEquals("有的人", chineseSix.path("lessons").get(27).path("title").asText());
        HttpResult grassland = get("/api/textbooks/lessons/" + lessonIn(chinese, 6, "上", "草原"), auth());
        assertEquals(19, grassland.body().path("data").path("words").size());
        assertEquals("绿毯", grassland.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("微笑", grassland.body().path("data").path("words").get(18).path("word").asText());
        assertFalse(grassland.body().path("data").path("words").get(0).path("verified").asBoolean());
        HttpResult keptPoem = get("/api/textbooks/lessons/" + lessonIn(chinese, 6, "上", "古诗词三首"), auth());
        assertEquals("德", keptPoem.body().path("data").path("words").get(0).path("word").asText());

        JsonNode englishSix = volume(english, 6, "上");
        assertEquals(6, englishSix.path("lessons").size());
        assertEquals("Unit 1 How can I get there?", englishSix.path("lessons").get(0).path("title").asText());
        HttpResult there = get("/api/textbooks/lessons/" + lessonIn(english, 6, "上", "Unit 1 How can I get there?"), auth());
        assertEquals(25, there.body().path("data").path("words").size());
        assertEquals("science", there.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("museum", there.body().path("data").path("words").get(1).path("word").asText());

        assertEquals(257, wordCount(volume(chinese, 5, "上")));
        assertEquals(155, wordCount(volume(chinese, 5, "下")));
        assertEquals(177, wordCount(volume(chinese, 6, "下")));
        assertEquals(131, wordCount(volume(english, 5, "上")));
        assertEquals(154, wordCount(volume(english, 5, "下")));
        assertEquals(91, wordCount(volume(english, 6, "下")));
        assertEquals(6, emptyLessons(volume(chinese, 5, "上")));
        assertEquals(7, emptyLessons(volume(chinese, 5, "下")));
        assertEquals(5, emptyLessons(volume(chinese, 6, "下")));

        HttpResult spring = get("/api/textbooks/lessons/" + lessonIn(chinese, 6, "下", "北京的春节"), auth());
        assertEquals(20, spring.body().path("data").path("words").size());
        assertEquals("热情", spring.body().path("data").path("words").get(0).path("word").asText());
        assertFalse(spring.body().path("data").path("verified").asBoolean());
        assertFalse(spring.body().path("data").path("words").get(0).path("verified").asBoolean());
        assertTrue(spring.body().path("data").path("sourceNote").asText().contains("待核对"));
        assertTrue(spring.body().path("data").path("sourceNote").asText().contains("词语表"));
        HttpResult opera = get("/api/textbooks/lessons/" + lessonIn(chinese, 6, "下", "藏戏"), auth());
        assertEquals(0, opera.body().path("data").path("words").size());
        assertTrue(opera.body().path("data").path("sourceNote").asText().contains("没有"));
        HttpResult egret = get("/api/textbooks/lessons/" + lessonIn(chinese, 5, "上", "白鹭"), auth());
        assertEquals("精巧", egret.body().path("data").path("words").get(0).path("word").asText());
        assertEquals(0, get("/api/textbooks/lessons/" + lessonIn(chinese, 5, "上", "珍珠鸟"), auth())
                .body().path("data").path("words").size());

        HttpResult tall = get("/api/textbooks/lessons/" + lessonIn(english, 6, "下", "Unit 1 How tall are you?"), auth());
        assertEquals("younger", tall.body().path("data").path("words").get(0).path("word").asText());
        assertTrue(tall.body().path("data").path("words").get(0).path("meaning").asText().contains("更年轻"));
        assertFalse(tall.body().path("data").path("verified").asBoolean());
        boolean dinosaur = false;
        for (JsonNode word : tall.body().path("data").path("words")) {
            if ("dinosaur".equals(word.path("word").asText())) {
                dinosaur = "恐龙".equals(word.path("meaning").asText());
            }
        }
        assertTrue(dinosaur);

        Integer volumes = jdbc.sql("SELECT COUNT(*) FROM textbook_volume").query(Integer.class).single();
        catalogService.seedMissing();
        assertEquals(volumes, jdbc.sql("SELECT COUNT(*) FROM textbook_volume").query(Integer.class).single());
    }

    @Test
    void gradesThreeAndFourImportWithoutChangingOlderVolumes() throws Exception {
        HttpResult tree = get("/api/textbooks/tree", auth());
        JsonNode subjects = tree.body().path("data");
        JsonNode chinese = findCode(subjects, "yuwen");
        JsonNode english = findCode(subjects, "english");

        assertEquals(282, wordCount(volume(chinese, 3, "上")));
        assertEquals(275, wordCount(volume(chinese, 3, "下")));
        assertEquals(270, wordCount(volume(chinese, 4, "上")));
        assertEquals(224, wordCount(volume(chinese, 4, "下")));
        assertEquals(7, emptyLessons(volume(chinese, 3, "上")));
        assertEquals(7, emptyLessons(volume(chinese, 3, "下")));
        assertEquals(7, emptyLessons(volume(chinese, 4, "上")));
        assertEquals(8, emptyLessons(volume(chinese, 4, "下")));
        assertEquals(64, wordCount(volume(english, 3, "上")));
        assertEquals(71, wordCount(volume(english, 3, "下")));
        assertEquals(84, wordCount(volume(english, 4, "上")));
        assertEquals(104, wordCount(volume(english, 4, "下")));
        assertEquals(0, emptyLessons(volume(english, 3, "上")));
        assertEquals(0, emptyLessons(volume(english, 4, "下")));

        assertEquals(257, wordCount(volume(chinese, 5, "上")));
        assertEquals(155, wordCount(volume(chinese, 5, "下")));
        assertEquals(177, wordCount(volume(chinese, 6, "下")));
        assertEquals(131, wordCount(volume(english, 5, "上")));
        assertEquals(154, wordCount(volume(english, 5, "下")));
        assertEquals(91, wordCount(volume(english, 6, "下")));
        assertEquals(19, get("/api/textbooks/lessons/" + lessonIn(chinese, 6, "上", "草原"), auth())
                .body().path("data").path("words").size());

        JsonNode chineseThree = volume(chinese, 3, "上");
        assertEquals(27, chineseThree.path("lessons").size());
        assertEquals("01", chineseThree.path("lessons").get(0).path("code").asText());
        assertEquals("大青树下的小学", chineseThree.path("lessons").get(0).path("title").asText());
        assertEquals("一个粗瓷大碗", chineseThree.path("lessons").get(26).path("title").asText());
        HttpResult school = get("/api/textbooks/lessons/" + chineseThree.path("lessons").get(0).path("id").asLong(), auth());
        assertEquals(16, school.body().path("data").path("words").size());
        assertEquals("早晨", school.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("影子", school.body().path("data").path("words").get(15).path("word").asText());
        assertFalse(school.body().path("data").path("verified").asBoolean());
        assertFalse(school.body().path("data").path("words").get(0).path("verified").asBoolean());
        assertTrue(school.body().path("data").path("sourceNote").asText().contains("词语表"));
        assertTrue(school.body().path("data").path("sourceNote").asText().contains("待核对"));

        HttpResult poem = get("/api/textbooks/lessons/" + chineseThree.path("lessons").get(3).path("id").asLong(), auth());
        assertEquals("古诗三首", poem.body().path("data").path("title").asText());
        assertEquals(12, poem.body().path("data").path("words").size());
        assertEquals("寒", poem.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("挑", poem.body().path("data").path("words").get(11).path("word").asText());
        assertTrue(poem.body().path("data").path("sourceNote").asText().contains("写字表"));
        assertTrue(poem.body().path("data").path("sourceNote").asText().contains("补充"));

        HttpResult skipped = get("/api/textbooks/lessons/" + chineseThree.path("lessons").get(2).path("id").asLong(), auth());
        assertEquals("不懂就要问", skipped.body().path("data").path("title").asText());
        assertEquals(0, skipped.body().path("data").path("words").size());
        assertTrue(skipped.body().path("data").path("sourceNote").asText().contains("没有"));

        HttpResult swallow = get("/api/textbooks/lessons/" + lessonIn(chinese, 3, "下", "燕子"), auth());
        assertEquals("乌黑", swallow.body().path("data").path("words").get(0).path("word").asText());
        assertFalse(swallow.body().path("data").path("verified").asBoolean());
        HttpResult tide = get("/api/textbooks/lessons/" + lessonIn(chinese, 4, "上", "观潮"), auth());
        assertEquals("奇观", tide.body().path("data").path("words").get(0).path("word").asText());
        HttpResult village = get("/api/textbooks/lessons/" + lessonIn(chinese, 4, "下", "乡下人家"), auth());
        assertEquals("屋檐", village.body().path("data").path("words").get(0).path("word").asText());
        assertEquals(0, get("/api/textbooks/lessons/" + lessonIn(chinese, 4, "下", "三月桃花水"), auth())
                .body().path("data").path("words").size());

        JsonNode englishThree = volume(english, 3, "上");
        assertEquals(6, englishThree.path("lessons").size());
        assertEquals("u1", englishThree.path("lessons").get(0).path("code").asText());
        assertEquals("Unit 1 Hello!", englishThree.path("lessons").get(0).path("title").asText());
        assertEquals("Unit 6 Happy birthday!", englishThree.path("lessons").get(5).path("title").asText());
        HttpResult hello = get("/api/textbooks/lessons/" + englishThree.path("lessons").get(0).path("id").asLong(), auth());
        assertEquals(10, hello.body().path("data").path("words").size());
        assertEquals("ruler", hello.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("尺子", hello.body().path("data").path("words").get(0).path("meaning").asText());
        assertEquals("your", hello.body().path("data").path("words").get(9).path("word").asText());
        assertFalse(hello.body().path("data").path("verified").asBoolean());
        assertFalse(hello.body().path("data").path("words").get(0).path("verified").asBoolean());
        assertTrue(hello.body().path("data").path("sourceNote").asText().contains("2012年审查通过"));

        HttpResult colours = get("/api/textbooks/lessons/" + lessonIn(english, 3, "上", "Unit 2 Colours"), auth());
        boolean mum = false;
        for (JsonNode word : colours.body().path("data").path("words")) {
            if ("mum".equals(word.path("word").asText())) {
                mum = word.path("meaning").asText().contains("mom");
            }
        }
        assertTrue(mum);
        HttpResult eat = get("/api/textbooks/lessons/" + lessonIn(english, 3, "上", "Unit 5 Let's eat!"), auth());
        boolean fish = false;
        for (JsonNode word : eat.body().path("data").path("words")) {
            if ("fish".equals(word.path("word").asText())) {
                fish = "鱼肉；鱼".equals(word.path("meaning").asText());
            }
        }
        assertTrue(fish);

        HttpResult many = get("/api/textbooks/lessons/" + lessonIn(english, 3, "下", "Unit 6 How many?"), auth());
        boolean fifteen = false;
        for (JsonNode word : many.body().path("data").path("words")) {
            if ("fifteen".equals(word.path("word").asText())) {
                fifteen = "十五".equals(word.path("meaning").asText());
            }
        }
        assertTrue(fifteen);

        HttpResult classroom = get("/api/textbooks/lessons/" + lessonIn(english, 4, "上", "Unit 1 My classroom"), auth());
        boolean desk = false;
        for (JsonNode word : classroom.body().path("data").path("words")) {
            if ("teacher's desk".equals(word.path("word").asText())) {
                desk = "讲台".equals(word.path("meaning").asText());
            }
        }
        assertTrue(desk);

        HttpResult schoolEn = get("/api/textbooks/lessons/" + lessonIn(english, 4, "下", "Unit 1 My school"), auth());
        assertEquals("first floor", schoolEn.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("一楼", schoolEn.body().path("data").path("words").get(0).path("meaning").asText());
        HttpResult weather = get("/api/textbooks/lessons/" + lessonIn(english, 4, "下", "Unit 3 Weather"), auth());
        boolean about = false;
        for (JsonNode word : weather.body().path("data").path("words")) {
            if ("how about \u2026".equals(word.path("word").asText())) {
                about = word.path("meaning").asText().contains("怎么样");
            }
        }
        assertTrue(about);

        Integer volumes = jdbc.sql("SELECT COUNT(*) FROM textbook_volume").query(Integer.class).single();
        catalogService.seedMissing();
        assertEquals(volumes, jdbc.sql("SELECT COUNT(*) FROM textbook_volume").query(Integer.class).single());
    }

    @Test
    void gradesOneAndTwoImportWithoutChangingOlderVolumes() throws Exception {
        HttpResult tree = get("/api/textbooks/tree", auth());
        JsonNode subjects = tree.body().path("data");
        JsonNode chinese = findCode(subjects, "yuwen");
        JsonNode english = findCode(subjects, "english");
        assertVolumeTitles(chinese, "一年级上册", "一年级下册", "二年级上册", "二年级下册",
                "三年级上册", "三年级下册", "四年级上册", "四年级下册",
                "五年级上册", "五年级下册", "六年级上册", "六年级下册");
        assertVolumeTitles(english, "三年级上册", "三年级下册", "四年级上册", "四年级下册",
                "五年级上册", "五年级下册", "六年级上册", "六年级下册");

        assertEquals(100, wordCount(volume(chinese, 1, "上")));
        assertEquals(200, wordCount(volume(chinese, 1, "下")));
        assertEquals(242, wordCount(volume(chinese, 2, "上")));
        assertEquals(297, wordCount(volume(chinese, 2, "下")));
        assertEquals(14, emptyLessons(volume(chinese, 1, "上")));
        assertEquals(0, emptyLessons(volume(chinese, 1, "下")));
        assertEquals(0, emptyLessons(volume(chinese, 2, "上")));
        assertEquals(0, emptyLessons(volume(chinese, 2, "下")));

        assertEquals(282, wordCount(volume(chinese, 3, "上")));
        assertEquals(275, wordCount(volume(chinese, 3, "下")));
        assertEquals(270, wordCount(volume(chinese, 4, "上")));
        assertEquals(224, wordCount(volume(chinese, 4, "下")));
        assertEquals(257, wordCount(volume(chinese, 5, "上")));
        assertEquals(155, wordCount(volume(chinese, 5, "下")));
        assertEquals(177, wordCount(volume(chinese, 6, "下")));
        assertEquals(19, get("/api/textbooks/lessons/" + lessonIn(chinese, 6, "上", "草原"), auth())
                .body().path("data").path("words").size());
        assertEquals(64, wordCount(volume(english, 3, "上")));
        assertEquals(104, wordCount(volume(english, 4, "下")));
        assertEquals(131, wordCount(volume(english, 5, "上")));
        assertEquals(91, wordCount(volume(english, 6, "下")));

        JsonNode first = volume(chinese, 1, "上");
        assertEquals(40, first.path("lessons").size());
        assertEquals("识01", first.path("lessons").get(0).path("code").asText());
        assertEquals("天地人", first.path("lessons").get(0).path("title").asText());
        assertEquals("拼01", first.path("lessons").get(6).path("code").asText());
        assertEquals("a o e", first.path("lessons").get(6).path("title").asText());
        assertEquals("01", lessonByCode(first, "01").path("code").asText());
        assertEquals("秋天", lessonByCode(first, "01").path("title").asText());
        assertEquals("园八", first.path("lessons").get(39).path("code").asText());
        HttpResult blank = get("/api/textbooks/lessons/" + first.path("lessons").get(0).path("id").asLong(), auth());
        assertEquals(0, blank.body().path("data").path("words").size());
        assertTrue(blank.body().path("data").path("sourceNote").asText().contains("没有"));
        HttpResult pinyin = get("/api/textbooks/lessons/" + lessonByCode(first, "拼01").path("id").asLong(), auth());
        assertEquals(0, pinyin.body().path("data").path("words").size());
        HttpResult earth = get("/api/textbooks/lessons/" + lessonByCode(first, "识02").path("id").asLong(), auth());
        assertEquals(4, earth.body().path("data").path("words").size());
        assertEquals("一", earth.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("上", earth.body().path("data").path("words").get(3).path("word").asText());
        assertFalse(earth.body().path("data").path("verified").asBoolean());
        assertFalse(earth.body().path("data").path("words").get(0).path("verified").asBoolean());
        assertTrue(earth.body().path("data").path("sourceNote").asText().contains("写字表"));
        assertTrue(earth.body().path("data").path("sourceNote").asText().contains("补充"));
        assertTrue(earth.body().path("data").path("sourceNote").asText().contains("待核对"));
        HttpResult autumn = get("/api/textbooks/lessons/" + lessonByCode(first, "01").path("id").asLong(), auth());
        assertEquals("了", autumn.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("大", autumn.body().path("data").path("words").get(3).path("word").asText());
        HttpResult yard = get("/api/textbooks/lessons/" + lessonByCode(first, "园八").path("id").asLong(), auth());
        assertEquals("语文园地八", yard.body().path("data").path("title").asText());
        assertEquals("工", yard.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("厂", yard.body().path("data").path("words").get(1).path("word").asText());

        JsonNode second = volume(chinese, 1, "下");
        assertEquals(29, second.path("lessons").size());
        assertEquals("识01", second.path("lessons").get(0).path("code").asText());
        assertEquals("春夏秋冬", second.path("lessons").get(0).path("title").asText());
        assertEquals("21", second.path("lessons").get(28).path("code").asText());
        assertEquals("小壁虎借尾巴", second.path("lessons").get(28).path("title").asText());
        HttpResult spring = get("/api/textbooks/lessons/" + second.path("lessons").get(0).path("id").asLong(), auth());
        assertEquals(7, spring.body().path("data").path("words").size());
        assertEquals("春", spring.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("入", spring.body().path("data").path("words").get(6).path("word").asText());
        assertTrue(spring.body().path("data").path("sourceNote").asText().contains("2016年11月第1版"));
        HttpResult tail = get("/api/textbooks/lessons/" + lessonIn(chinese, 1, "下", "小壁虎借尾巴"), auth());
        assertEquals("捉", tail.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("房", tail.body().path("data").path("words").get(6).path("word").asText());

        JsonNode upper = volume(chinese, 2, "上");
        assertEquals(28, upper.path("lessons").size());
        assertEquals("01", upper.path("lessons").get(0).path("code").asText());
        assertEquals("小蝌蚪找妈妈", upper.path("lessons").get(0).path("title").asText());
        assertEquals("识01", upper.path("lessons").get(3).path("code").asText());
        assertEquals("场景歌", upper.path("lessons").get(3).path("title").asText());
        assertEquals("04", upper.path("lessons").get(7).path("code").asText());
        assertEquals("24", upper.path("lessons").get(27).path("code").asText());
        HttpResult tadpole = get("/api/textbooks/lessons/" + upper.path("lessons").get(0).path("id").asLong(), auth());
        assertEquals(8, tadpole.body().path("data").path("words").size());
        assertEquals("看见", tadpole.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("孩子", tadpole.body().path("data").path("words").get(7).path("word").asText());
        assertFalse(tadpole.body().path("data").path("verified").asBoolean());
        assertTrue(tadpole.body().path("data").path("sourceNote").asText().contains("词语表"));
        assertTrue(tadpole.body().path("data").path("sourceNote").asText().contains("待核对"));
        HttpResult poem = get("/api/textbooks/lessons/" + lessonByCode(upper, "08").path("id").asLong(), auth());
        assertEquals("古诗二首", poem.body().path("data").path("title").asText());
        assertEquals(9, poem.body().path("data").path("words").size());
        assertEquals("依", poem.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("川", poem.body().path("data").path("words").get(8).path("word").asText());
        assertTrue(poem.body().path("data").path("sourceNote").asText().contains("写字表"));
        HttpResult laterPoem = get("/api/textbooks/lessons/" + lessonByCode(upper, "19").path("id").asLong(), auth());
        assertEquals("茫", laterPoem.body().path("data").path("words").get(7).path("word").asText());

        JsonNode lower = volume(chinese, 2, "下");
        assertEquals(29, lower.path("lessons").size());
        assertEquals("古诗二首", lower.path("lessons").get(0).path("title").asText());
        assertEquals("识03", lessonByCode(lower, "识03").path("code").asText());
        assertEquals("“贝”的故事", lessonByCode(lower, "识03").path("title").asText());
        HttpResult opening = get("/api/textbooks/lessons/" + lower.path("lessons").get(0).path("id").asLong(), auth());
        assertEquals(8, opening.body().path("data").path("words").size());
        assertEquals("诗", opening.body().path("data").path("words").get(0).path("word").asText());
        assertEquals("剪", opening.body().path("data").path("words").get(7).path("word").asText());
        assertTrue(opening.body().path("data").path("sourceNote").asText().contains("写字表"));
        assertTrue(opening.body().path("data").path("sourceNote").asText().contains("2017年12月第1版"));
        HttpResult seek = get("/api/textbooks/lessons/" + lessonIn(chinese, 2, "下", "找春天"), auth());
        assertEquals("春天", seek.body().path("data").path("words").get(0).path("word").asText());
        assertTrue(seek.body().path("data").path("sourceNote").asText().contains("词语表"));
        HttpResult shell = get("/api/textbooks/lessons/" + lessonByCode(lower, "识03").path("id").asLong(), auth());
        assertEquals("贝壳", shell.body().path("data").path("words").get(1).path("word").asText());
        HttpResult nine = get("/api/textbooks/lessons/" + lessonIn(chinese, 2, "下", "羿射九日"), auth());
        assertEquals("生机", nine.body().path("data").path("words").get(11).path("word").asText());
    }

    @Test
    void userCanCorrectWordsAndMarkVerified() throws Exception {
        long lessonId = lessonId(findCode(get("/api/textbooks/tree", auth()).body().path("data"), "yuwen"), "草原");
        HttpResult before = get("/api/textbooks/lessons/" + lessonId, auth());
        String original = json.writeValueAsString(before.body().path("data").path("words"));
        try {
            HttpResult saved = put("/api/textbooks/lessons/" + lessonId,
                    "{\"verified\":true,\"words\":[{\"word\":\"绿毯\",\"meaning\":\"\"},{\"word\":\"线条\",\"meaning\":\"\"}]}",
                    auth());
            assertEquals(200, saved.status(), saved.body().toString());
            assertTrue(saved.body().path("data").path("verified").asBoolean());
            assertEquals(2, saved.body().path("data").path("words").size());
            assertTrue(saved.body().path("data").path("words").get(0).path("verified").asBoolean());
        } finally {
            HttpResult restored = put("/api/textbooks/lessons/" + lessonId,
                    "{\"verified\":false,\"words\":" + original + "}", auth());
            assertEquals(200, restored.status(), restored.body().toString());
            assertFalse(restored.body().path("data").path("verified").asBoolean());
            assertEquals("绿毯", restored.body().path("data").path("words").get(0).path("word").asText());
        }
    }

    @Test
    void deviceClaimsChineseLessonAndWebSeesProgressWithoutVoiceAnswer() throws Exception {
        HttpResult unbound = post("/api/lesson-tasks", "{\"lessonId\":" + grasslandId() + "}", auth());
        assertEquals(409, unbound.status(), unbound.body().toString());
        assertTrue(unbound.body().path("message").asText().contains("设备绑定"));

        put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth());
        HttpResult started = post("/api/lesson-tasks", "{\"lessonId\":" + grasslandId() + ",\"mode\":\"VOICE\"}", auth());
        assertEquals(200, started.status(), started.body().toString());
        JsonNode task = started.body().path("data");
        assertEquals("READ_ONLY", task.path("mode").asText());
        assertEquals("PENDING", task.path("status").asText());
        assertFalse(task.path("listensForAnswer").asBoolean());
        assertEquals("AWAITING_PHOTO", task.path("gradingStatus").asText());
        assertTrue(task.path("textbookLabel").asText().contains("草原"));
        String taskId = task.path("taskId").asText();

        HttpResult missing = post("/api/device/lesson-tasks/" + taskId + "/claim",
                "{\"deviceId\":\"" + DEVICE + "\"}", Map.of());
        assertEquals(401, missing.status());

        HttpResult claimed = post("/api/device/lesson-tasks/" + taskId + "/claim",
                "{\"deviceId\":\"" + DEVICE + "\"}", device());
        assertEquals(200, claimed.status(), claimed.body().toString());
        assertEquals("PLAYING", claimed.body().path("data").path("status").asText());

        HttpResult played = post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"word_played\",\"index\":0}", device());
        assertEquals(200, played.status(), played.body().toString());
        assertEquals(1, played.body().path("data").path("playedCount").asInt());
        assertEquals("绿毯", played.body().path("data").path("words").get(0).path("word").asText());
        assertTrue(played.body().path("data").path("words").get(0).path("played").asBoolean());

        HttpResult voice = post("/api/device/lesson-tasks/" + taskId + "/answers",
                "{\"deviceId\":\"" + DEVICE + "\",\"answer\":\"绿毯\"}", device());
        assertEquals(409, voice.status(), voice.body().toString());
        assertTrue(voice.body().path("message").asText().contains("不收语音作答"));

        HttpResult paused = post("/api/lesson-tasks/" + taskId + "/command", "{\"action\":\"pause\"}", auth());
        assertEquals("PAUSED", paused.body().path("data").path("status").asText());
        HttpResult seen = get("/api/lesson-tasks/" + taskId, auth());
        assertEquals(1, seen.body().path("data").path("playedCount").asInt());
        assertEquals("PAUSE", seen.body().path("data").path("command").asText());

        post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"paused\",\"index\":0}", device());
        post("/api/lesson-tasks/" + taskId + "/command", "{\"action\":\"resume\"}", auth());
        post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"resumed\",\"index\":0}", device());
        HttpResult repeated = post("/api/lesson-tasks/" + taskId + "/command", "{\"action\":\"repeat\"}", auth());
        assertEquals("REPEAT", repeated.body().path("data").path("command").asText());
        post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"repeated\",\"index\":0}", device());

        HttpResult finished = post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"finished\",\"index\":0}", device());
        assertEquals("FINISHED", finished.body().path("data").path("status").asText());
        String sessionId = finished.body().path("data").path("sessionId").asText();
        String label = jdbc.sql("SELECT textbook_label FROM practice_session WHERE id = :id")
                .param("id", Long.parseLong(sessionId)).query(String.class).single();
        assertTrue(label.contains("草原"));
        String mode = jdbc.sql("SELECT answer_mode FROM practice_session WHERE id = :id")
                .param("id", Long.parseLong(sessionId)).query(String.class).single();
        assertEquals("READ_ONLY", mode);
        Integer answered = jdbc.sql("""
                SELECT COUNT(*) FROM practice_item WHERE session_id = :id AND answered_at IS NOT NULL
                """).param("id", Long.parseLong(sessionId)).query(Integer.class).single();
        assertEquals(0, answered);
        HttpResult history = get("/api/lesson-tasks", auth());
        assertTrue(history.body().path("data").get(0).path("textbookLabel").asText().contains("草原"));
        assertEquals("AWAITING_PHOTO", history.body().path("data").get(0).path("gradingStatus").asText());
    }

    @Test
    void englishVoiceLessonIsScoredByPracticeService() throws Exception {
        put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth());
        long lessonId = lessonId(findCode(get("/api/textbooks/tree", auth()).body().path("data"), "english"),
                "Unit 1 How can I get there?");
        HttpResult started = post("/api/lesson-tasks",
                "{\"lessonId\":" + lessonId + ",\"mode\":\"VOICE\"}", auth());
        assertEquals(200, started.status(), started.body().toString());
        assertEquals("VOICE", started.body().path("data").path("mode").asText());
        String taskId = started.body().path("data").path("taskId").asText();
        post("/api/device/lesson-tasks/" + taskId + "/claim", "{\"deviceId\":\"" + DEVICE + "\"}", device());
        post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"word_played\",\"index\":0}", device());
        HttpResult right = post("/api/device/lesson-tasks/" + taskId + "/answers",
                "{\"deviceId\":\"" + DEVICE + "\",\"answer\":\"science\",\"asrText\":\"science\"}", device());
        assertEquals(200, right.status(), right.body().toString());
        assertTrue(right.body().path("data").path("item").path("correct").asBoolean());
        assertEquals("DEVICE", right.body().path("data").path("item").path("source").asText());

        post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"word_played\",\"index\":1}", device());
        HttpResult wrong = post("/api/device/lesson-tasks/" + taskId + "/answers",
                "{\"deviceId\":\"" + DEVICE + "\",\"answer\":\"xxxx\",\"asrText\":\"xxxx\"}", device());
        assertEquals(200, wrong.status(), wrong.body().toString());
        assertFalse(wrong.body().path("data").path("item").path("correct").asBoolean());
        assertEquals("museum", wrong.body().path("data").path("item").path("expectedSpelling").asText());
        assertFalse(wrong.body().path("data").path("item").path("errorCause").asText().isBlank());

        HttpResult readOnly = post("/api/lesson-tasks",
                "{\"lessonId\":" + lessonId + ",\"mode\":\"READ_ONLY\"}", auth());
        assertEquals(409, readOnly.status(), readOnly.body().toString());
        post("/api/device/lesson-tasks/" + taskId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"finished\",\"index\":1}", device());

        HttpResult photo = post("/api/lesson-tasks",
                "{\"lessonId\":" + lessonId + ",\"mode\":\"READ_ONLY\"}", auth());
        assertEquals(200, photo.status(), photo.body().toString());
        assertEquals("READ_ONLY", photo.body().path("data").path("mode").asText());
        String photoId = photo.body().path("data").path("taskId").asText();
        post("/api/device/lesson-tasks/" + photoId + "/claim", "{\"deviceId\":\"" + DEVICE + "\"}", device());
        HttpResult rejected = post("/api/device/lesson-tasks/" + photoId + "/answers",
                "{\"deviceId\":\"" + DEVICE + "\",\"answer\":\"science\"}", device());
        assertEquals(409, rejected.status(), rejected.body().toString());

        HttpResult attempts = get("/api/practice/attempts", auth());
        JsonNode science = findSpelling(attempts.body().path("data"), "science");
        assertTrue(science.path("unitName").asText().contains("Unit 1"));
        assertEquals("DEVICE", science.path("source").asText());
    }

    @Test
    void selectedWordsAndCrossLessonRetriesUseTheSameDevicePath() throws Exception {
        HttpResult empty = post("/api/lesson-tasks",
                "{\"lessonId\":" + grasslandId() + ",\"words\":[]}", auth());
        assertEquals(400, empty.status(), empty.body().toString());
        assertTrue(empty.body().path("message").asText().contains("至少选择一个词"));

        HttpResult blanks = post("/api/lesson-tasks",
                "{\"lessonId\":" + grasslandId() + ",\"words\":[\"\",\"  \"]}", auth());
        assertEquals(400, blanks.status(), blanks.body().toString());

        StringBuilder many = new StringBuilder("{\"subjectCode\":\"yuwen\",\"words\":[");
        for (int i = 0; i < 51; i++) {
            if (i > 0) {
                many.append(',');
            }
            many.append("\"词").append(i).append('"');
        }
        many.append("]}");
        HttpResult tooMany = post("/api/lesson-tasks", many.toString(), auth());
        assertEquals(400, tooMany.status(), tooMany.body().toString());
        assertTrue(tooMany.body().path("message").asText().contains("50"));

        put("/api/account/device", "{\"deviceId\":\"" + DEVICE + "\"}", auth());
        HttpResult unknown = post("/api/lesson-tasks",
                "{\"lessonId\":" + grasslandId() + ",\"words\":[\"不存在的词\"]}", auth());
        assertEquals(400, unknown.status(), unknown.body().toString());
        assertTrue(unknown.body().path("message").asText().contains("不在这一课"));

        HttpResult mismatch = post("/api/lesson-tasks",
                "{\"lessonId\":" + grasslandId() + ",\"subjectCode\":\"english\",\"words\":[\"绿毯\"]}", auth());
        assertEquals(400, mismatch.status(), mismatch.body().toString());
        assertTrue(mismatch.body().path("message").asText().contains("科目"));

        HttpResult badSubject = post("/api/lesson-tasks",
                "{\"subjectCode\":\"math\",\"words\":[\"绿毯\",\"线条\"]}", auth());
        assertEquals(400, badSubject.status(), badSubject.body().toString());
        assertTrue(badSubject.body().path("message").asText().contains("语文或英语"));

        HttpResult subset = post("/api/lesson-tasks",
                "{\"lessonId\":" + grasslandId() + ",\"words\":[\"线条\",\"绿毯\",\"线条\"]}", auth());
        assertEquals(200, subset.status(), subset.body().toString());
        JsonNode picked = subset.body().path("data");
        assertEquals(2, picked.path("wordCount").asInt());
        assertEquals("线条", picked.path("words").get(0).path("word").asText());
        assertEquals("绿毯", picked.path("words").get(1).path("word").asText());
        assertEquals("READ_ONLY", picked.path("mode").asText());
        assertEquals(String.valueOf(grasslandId()), picked.path("lessonId").asText());
        String taskId = picked.path("taskId").asText();

        long otherId = ensureUser("lesson-retry-other", "另一个孩子", "13800001021", "lesson-retry-other@example.com");
        String otherJwt = token("lesson-retry-other");
        try {
            clearUser(otherId);
            put("/api/account/device", "{\"deviceId\":\"lesson-retry-other-device\"}", Map.of("Authorization", "Bearer " + otherJwt));
            HttpResult hidden = get("/api/lesson-tasks/" + taskId, Map.of("Authorization", "Bearer " + otherJwt));
            assertEquals(404, hidden.status(), hidden.body().toString());
            HttpResult otherCurrent = get("/api/lesson-tasks/current", Map.of("Authorization", "Bearer " + otherJwt));
            assertTrue(otherCurrent.body().path("data").isNull() || otherCurrent.body().path("data").isMissingNode());
            HttpResult foreignDevice = get("/api/device/lesson-tasks/next?deviceId=lesson-retry-other-device", device());
            assertTrue(foreignDevice.body().path("data").isNull() || foreignDevice.body().path("data").isMissingNode());
            HttpResult ownDevice = get("/api/device/lesson-tasks/next?deviceId=" + DEVICE, device());
            assertEquals(taskId, ownDevice.body().path("data").path("taskId").asText());
            assertEquals(2, ownDevice.body().path("data").path("words").size());
        } finally {
            if (otherJwt != null) {
                send("DELETE", "/api/account/device", "", Map.of("Authorization", "Bearer " + otherJwt));
            }
            clearUser(otherId);
        }

        HttpResult blocked = post("/api/lesson-tasks", "{\"lessonId\":" + grasslandId() + "}", auth());
        assertEquals(409, blocked.status(), blocked.body().toString());
        HttpResult finished = post("/api/lesson-tasks/" + taskId + "/command", "{\"action\":\"finish\"}", auth());
        assertEquals("FINISHED", finished.body().path("data").path("status").asText());

        HttpResult across = post("/api/lesson-tasks",
                "{\"subjectCode\":\"english\",\"title\":\"英语错词重练\",\"words\":[\"Science\",\"science\",\"museum\"]}",
                auth());
        assertEquals(200, across.status(), across.body().toString());
        JsonNode retry = across.body().path("data");
        assertTrue(retry.path("lessonId").isNull() || retry.path("lessonId").isMissingNode());
        assertEquals(2, retry.path("wordCount").asInt());
        assertEquals("science", retry.path("words").get(0).path("word").asText());
        assertFalse(retry.path("words").get(0).path("meaning").asText().isBlank());
        assertEquals("museum", retry.path("words").get(1).path("word").asText());
        assertEquals("VOICE", retry.path("mode").asText());
        assertTrue(retry.path("textbookLabel").asText().contains("错词重练"));
        String retryId = retry.path("taskId").asText();
        post("/api/device/lesson-tasks/" + retryId + "/claim", "{\"deviceId\":\"" + DEVICE + "\"}", device());
        post("/api/device/lesson-tasks/" + retryId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"word_played\",\"index\":0}", device());
        HttpResult right = post("/api/device/lesson-tasks/" + retryId + "/answers",
                "{\"deviceId\":\"" + DEVICE + "\",\"answer\":\"science\",\"asrText\":\"science\"}", device());
        assertEquals(200, right.status(), right.body().toString());
        assertTrue(right.body().path("data").path("item").path("correct").asBoolean());
        assertEquals("DEVICE", right.body().path("data").path("item").path("source").asText());

        HttpResult attempts = get("/api/practice/attempts", auth());
        JsonNode science = findSpelling(attempts.body().path("data"), "science");
        assertEquals("DEVICE", science.path("source").asText());
        assertTrue(science.path("correct").asBoolean());
        HttpResult report = get("/api/practice/parent-report?range=all", auth());
        assertEquals(200, report.status(), report.body().toString());
        assertEquals(1, report.body().path("data").path("answered").asInt(), report.body().toString());
        boolean listed = false;
        for (JsonNode lesson : report.body().path("data").path("lessons")) {
            if ("英语错词重练".equals(lesson.path("title").asText())) {
                listed = true;
                assertEquals(1, lesson.path("correct").asInt());
            }
        }
        assertTrue(listed, report.body().path("data").path("lessons").toString());

        post("/api/device/lesson-tasks/" + retryId + "/progress",
                "{\"deviceId\":\"" + DEVICE + "\",\"event\":\"finished\",\"index\":0}", device());
        HttpResult whole = post("/api/lesson-tasks", "{\"lessonId\":" + grasslandId() + "}", auth());
        assertEquals(200, whole.status(), whole.body().toString());
        HttpResult lesson = get("/api/textbooks/lessons/" + grasslandId(), auth());
        assertEquals(lesson.body().path("data").path("words").size(), whole.body().path("data").path("wordCount").asInt());
        assertEquals("绿毯", whole.body().path("data").path("words").get(0).path("word").asText());
    }

    private long ensureUser(String username, String nickname, String phone, String email) throws Exception {
        Long id = jdbc.sql("SELECT id FROM sys_user WHERE username = :name")
                .param("name", username).query(Long.class).optional().orElse(null);
        if (id == null) {
            String body = "{\"username\":\"" + username + "\",\"password\":\"test-device-pass\",\"nickname\":\""
                    + nickname + "\",\"phone\":\"" + phone + "\",\"email\":\"" + email + "\"}";
            HttpResult registered = send("POST", "/auth/register", body, Map.of());
            assertEquals(200, registered.status(), registered.body().toString());
            id = jdbc.sql("SELECT id FROM sys_user WHERE username = :name")
                    .param("name", username).query(Long.class).single();
        }
        return id;
    }

    private String token(String username) throws Exception {
        HttpResult login = send("POST", "/auth/login",
                "{\"username\":\"" + username + "\",\"password\":\"test-device-pass\"}", Map.of());
        assertEquals(200, login.status(), login.body().toString());
        return login.body().path("data").path("token").asText();
    }

    private void clearUser(long userId) {
        jdbc.sql("""
                DELETE p FROM grading_photo p INNER JOIN grading_sheet s ON s.id = p.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("""
                DELETE w FROM grading_word w INNER JOIN grading_sheet s ON s.id = w.sheet_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM grading_sheet WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM lesson_task WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_event WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("DELETE FROM device_binding WHERE user_id = :userId").param("userId", userId).update();
        jdbc.sql("""
                DELETE i FROM practice_item i INNER JOIN practice_session s ON s.id = i.session_id
                WHERE s.user_id = :userId
                """).param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId AND source_session_id IS NOT NULL")
                .param("userId", userId).update();
        jdbc.sql("DELETE FROM practice_session WHERE user_id = :userId").param("userId", userId).update();
    }

    private long grasslandId() throws Exception {
        return lessonId(findCode(get("/api/textbooks/tree", auth()).body().path("data"), "yuwen"), "草原");
    }

    private static void assertVolumeTitles(JsonNode subject, String... titles) {
        JsonNode volumes = subject.path("editions").get(0).path("volumes");
        assertEquals(titles.length, volumes.size());
        for (int i = 0; i < titles.length; i++) {
            assertEquals(titles[i], volumes.get(i).path("title").asText());
            assertFalse(volumes.get(i).path("verified").asBoolean());
        }
    }

    private static JsonNode volume(JsonNode subject, int grade, String term) {
        for (JsonNode edition : subject.path("editions")) {
            for (JsonNode item : edition.path("volumes")) {
                if (item.path("grade").asInt() == grade && term.equals(item.path("term").asText())) {
                    return item;
                }
            }
        }
        throw new AssertionError("没有这册: " + grade + term);
    }

    private static JsonNode lessonByCode(JsonNode volumeNode, String code) {
        for (JsonNode lesson : volumeNode.path("lessons")) {
            if (code.equals(lesson.path("code").asText())) {
                return lesson;
            }
        }
        throw new AssertionError("没有课次 " + code);
    }

    private static long lessonIn(JsonNode subject, int grade, String term, String title) {
        for (JsonNode lesson : volume(subject, grade, term).path("lessons")) {
            if (title.equals(lesson.path("title").asText())) {
                return lesson.path("id").asLong();
            }
        }
        throw new AssertionError("没有这一课: " + grade + term + " " + title);
    }

    private static int wordCount(JsonNode volumeNode) {
        int total = 0;
        for (JsonNode lesson : volumeNode.path("lessons")) {
            total += lesson.path("wordCount").asInt();
        }
        return total;
    }

    private static int emptyLessons(JsonNode volumeNode) {
        int total = 0;
        for (JsonNode lesson : volumeNode.path("lessons")) {
            if (lesson.path("wordCount").asInt() == 0) {
                total++;
            }
        }
        return total;
    }

    private static long lessonId(JsonNode subject, String title) {
        for (JsonNode edition : subject.path("editions")) {
            for (JsonNode volume : edition.path("volumes")) {
                for (JsonNode lesson : volume.path("lessons")) {
                    if (title.equals(lesson.path("title").asText())) {
                        return lesson.path("id").asLong();
                    }
                }
            }
        }
        throw new AssertionError("没有这一课: " + title);
    }

    private static JsonNode findCode(JsonNode rows, String code) {
        for (JsonNode row : rows) {
            if (code.equals(row.path("code").asText())) {
                return row;
            }
        }
        throw new AssertionError("没有科目 " + code);
    }

    private static JsonNode findSpelling(JsonNode rows, String spelling) {
        for (JsonNode row : rows) {
            if (spelling.equals(row.path("spelling").asText())) {
                return row;
            }
        }
        throw new AssertionError("没有找到 " + spelling);
    }

    private Map<String, String> auth() {
        return Map.of("Authorization", "Bearer " + jwt);
    }

    private Map<String, String> device() {
        return Map.of("X-Device-Token", TOKEN);
    }

    private HttpResult post(String path, String body, Map<String, String> headers) throws Exception {
        return send("POST", path, body, headers);
    }

    private HttpResult put(String path, String body, Map<String, String> headers) throws Exception {
        return send("PUT", path, body, headers);
    }

    private HttpResult get(String path, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        headers.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new HttpResult(response.statusCode(), json.readTree(response.body()));
    }

    private HttpResult send(String method, String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        headers.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        String raw = response.body() == null || response.body().isBlank() ? "{}" : response.body();
        return new HttpResult(response.statusCode(), json.readTree(raw));
    }

    private record HttpResult(int status, JsonNode body) {
    }
}
