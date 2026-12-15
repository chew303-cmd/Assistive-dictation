package com.assistive.backend.controller;

import com.assistive.backend.common.Result;
import com.assistive.backend.practice.TextbookCatalogService;
import com.assistive.backend.practice.TextbookCatalogService.LessonDetail;
import com.assistive.backend.practice.TextbookCatalogService.SubjectNode;
import com.assistive.backend.practice.TextbookCatalogService.VolumeFlag;
import com.assistive.backend.practice.TextbookCatalogService.WordWrite;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/textbooks")
public class TextbookController {
    private final TextbookCatalogService textbooks;

    public TextbookController(TextbookCatalogService textbooks) {
        this.textbooks = textbooks;
    }

    @GetMapping("/tree")
    public Result<List<SubjectNode>> tree() {
        return Result.success(textbooks.tree());
    }

    @GetMapping("/lessons/{lessonId}")
    public Result<LessonDetail> lesson(@PathVariable long lessonId) {
        return Result.success(textbooks.lesson(lessonId));
    }

    @PutMapping("/lessons/{lessonId}")
    public Result<LessonDetail> replace(@PathVariable long lessonId, @RequestBody LessonWrite request) {
        boolean verified = request != null && Boolean.TRUE.equals(request.verified());
        List<WordWrite> words = request == null ? List.of() : request.words();
        return Result.success(textbooks.replaceWords(lessonId, verified, words));
    }

    @PutMapping("/volumes/{volumeId}/verified")
    public Result<VolumeFlag> verifyVolume(@PathVariable long volumeId, @RequestBody VerifiedWrite request) {
        boolean verified = request != null && Boolean.TRUE.equals(request.verified());
        return Result.success(textbooks.verifyVolume(volumeId, verified));
    }

    public record LessonWrite(Boolean verified, List<WordWrite> words) {
    }

    public record VerifiedWrite(Boolean verified) {
    }
}
