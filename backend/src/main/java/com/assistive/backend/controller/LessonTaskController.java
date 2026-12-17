package com.assistive.backend.controller;

import com.assistive.backend.common.Result;
import com.assistive.backend.practice.LessonTaskService;
import com.assistive.backend.practice.LessonTaskService.TaskSummary;
import com.assistive.backend.practice.LessonTaskService.TaskView;
import com.assistive.backend.practice.PracticeService.AnswerResult;
import com.assistive.backend.practice.ProcessInput;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class LessonTaskController {
    private final LessonTaskService tasks;

    public LessonTaskController(LessonTaskService tasks) {
        this.tasks = tasks;
    }

    @PostMapping("/api/lesson-tasks")
    public Result<TaskView> start(@AuthenticationPrincipal Long userId, @RequestBody StartRequest request) {
        StartRequest body = request == null ? new StartRequest(null, null, null, null, null) : request;
        return Result.success(tasks.start(userId, body.lessonId(), body.mode(), body.words(), body.title(),
                body.subjectCode()));
    }

    @GetMapping("/api/lesson-tasks/current")
    public Result<TaskView> current(@AuthenticationPrincipal Long userId) {
        return Result.success(tasks.current(userId));
    }

    @GetMapping("/api/lesson-tasks")
    public Result<List<TaskSummary>> history(@AuthenticationPrincipal Long userId) {
        return Result.success(tasks.history(userId));
    }

    @GetMapping("/api/lesson-tasks/{taskId}")
    public Result<TaskView> task(@AuthenticationPrincipal Long userId, @PathVariable long taskId) {
        return Result.success(tasks.task(userId, taskId));
    }

    @PostMapping("/api/lesson-tasks/{taskId}/command")
    public Result<TaskView> command(@AuthenticationPrincipal Long userId, @PathVariable long taskId,
                                    @RequestBody CommandRequest request) {
        return Result.success(tasks.command(userId, taskId, request == null ? null : request.action()));
    }

    @GetMapping("/api/device/lesson-tasks/next")
    public Result<TaskView> next(@RequestParam(required = false) String deviceId) {
        return Result.success(tasks.nextForDevice(deviceId));
    }

    @PostMapping("/api/device/lesson-tasks/{taskId}/claim")
    public Result<TaskView> claim(@PathVariable long taskId, @RequestBody DeviceRequest request) {
        return Result.success(tasks.claim(taskId, request == null ? null : request.deviceId()));
    }

    @PostMapping("/api/device/lesson-tasks/{taskId}/progress")
    public Result<TaskView> progress(@PathVariable long taskId, @RequestBody ProgressRequest request) {
        ProgressRequest body = request == null ? new ProgressRequest(null, null, null) : request;
        int index = body.index() == null ? 0 : body.index();
        return Result.success(tasks.progress(taskId, body.deviceId(), body.event(), index));
    }

    @PostMapping("/api/device/lesson-tasks/{taskId}/answers")
    public Result<AnswerResult> answer(@PathVariable long taskId, @RequestBody AnswerRequest request) {
        AnswerRequest body = request == null
                ? new AnswerRequest(null, null, null, null, null, null) : request;
        return Result.success(tasks.answer(taskId, body.deviceId(), body.answer(), body.asrText(),
                ProcessInput.device(body.repeatCount(), body.pauseMs(), body.responseMs())));
    }

    public record StartRequest(Long lessonId, String mode, List<String> words, String title, String subjectCode) {
    }

    public record CommandRequest(String action) {
    }

    public record DeviceRequest(String deviceId) {
    }

    public record ProgressRequest(String deviceId, String event, Integer index) {
    }

    public record AnswerRequest(String deviceId, String answer, String asrText, Integer repeatCount, Long pauseMs,
                                Long responseMs) {
    }
}
