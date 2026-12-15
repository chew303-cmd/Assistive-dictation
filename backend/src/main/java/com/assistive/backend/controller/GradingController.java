package com.assistive.backend.controller;

import com.assistive.backend.common.Result;
import com.assistive.backend.practice.GradingService;
import com.assistive.backend.practice.GradingService.GradeView;
import com.assistive.backend.practice.GradingService.StoredPhoto;
import com.assistive.backend.practice.HandwritingRecognizer.ImageBytes;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;

@RestController
public class GradingController {
    private final GradingService grading;

    public GradingController(GradingService grading) {
        this.grading = grading;
    }

    @GetMapping("/api/grading/tasks/{taskId}")
    public Result<GradeView> view(@AuthenticationPrincipal Long userId, @PathVariable long taskId) {
        return Result.success(grading.view(userId, taskId));
    }

    @PostMapping(value = "/api/grading/tasks/{taskId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<GradeView> upload(@AuthenticationPrincipal Long userId, @PathVariable long taskId,
                                    @RequestParam("images") List<MultipartFile> images) {
        List<ImageBytes> files = new ArrayList<>();
        try {
            for (MultipartFile image : images) {
                files.add(new ImageBytes(image.getBytes(), image.getContentType()));
            }
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "照片没有读出来");
        }
        return Result.success(grading.grade(userId, taskId, files));
    }

    @PostMapping("/api/grading/tasks/{taskId}/manual")
    public Result<GradeView> manual(@AuthenticationPrincipal Long userId, @PathVariable long taskId,
                                    @RequestBody ManualRequest request) {
        return Result.success(grading.manual(userId, taskId, request == null ? List.of() : request.writings()));
    }

    @PutMapping("/api/grading/tasks/{taskId}/words/{position}")
    public Result<GradeView> override(@AuthenticationPrincipal Long userId, @PathVariable long taskId,
                                      @PathVariable int position, @RequestBody OverrideRequest request) {
        String recognized = request == null ? null : request.recognized();
        Boolean correct = request == null ? null : request.correct();
        return Result.success(grading.override(userId, taskId, position, recognized, correct));
    }

    @GetMapping("/api/grading/photos/{photoId}")
    public ResponseEntity<byte[]> photo(@AuthenticationPrincipal Long userId, @PathVariable long photoId) {
        StoredPhoto photo = grading.photo(userId, photoId);
        return ResponseEntity.ok()
                .header("Content-Type", photo.contentType() == null ? "image/jpeg" : photo.contentType())
                .body(photo.bytes());
    }

    public record ManualRequest(List<String> writings) {
    }

    public record OverrideRequest(String recognized, Boolean correct) {
    }
}
