package com.assistive.backend.controller;

import com.assistive.backend.common.Result;
import com.assistive.backend.config.DeviceProperties;
import com.assistive.backend.practice.DeviceBindingService;
import com.assistive.backend.practice.PracticeQueryService;
import com.assistive.backend.practice.PracticeService;
import com.assistive.backend.practice.ProcessInput;
import tools.jackson.databind.JsonNode;
import com.assistive.backend.practice.PracticeService.AnswerResult;
import com.assistive.backend.practice.PracticeService.DeviceRound;
import com.assistive.backend.practice.PracticeService.SessionView;
import com.assistive.backend.practice.RemedialPlanner;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/device")
public class DevicePracticeController {
    private final PracticeService practice;
    private final PracticeQueryService queries;
    private final DeviceProperties device;
    private final DeviceBindingService bindings;

    public DevicePracticeController(PracticeService practice, PracticeQueryService queries, DeviceProperties device,
                                    DeviceBindingService bindings) {
        this.practice = practice;
        this.queries = queries;
        this.device = device;
        this.bindings = bindings;
    }

    @PostMapping("/sessions")
    public Result<SessionView> start(@AuthenticationPrincipal Long userId,
                                      @RequestBody(required = false) StartRequest request) {
        long unitId = request != null && request.unitId() != null ? request.unitId() : device.getUnitId();
        return Result.success(practice.start(userId, unitId, 1));
    }

    @PostMapping("/sessions/{sessionId}/items/{itemId}/answer")
    public Result<AnswerResult> answer(@AuthenticationPrincipal Long userId, @PathVariable long sessionId,
                                        @PathVariable long itemId, @RequestBody AnswerRequest request) {
        String answer = request == null ? null : request.answer();
        String asrText = request == null ? null : request.asrText();
        ProcessInput signals = request == null
                ? ProcessInput.device(null, null, null)
                : ProcessInput.device(request.repeatCount(), request.pauseMs(), request.responseMs());
        return Result.success(practice.answer(userId, sessionId, itemId, answer, asrText, signals));
    }

    @PostMapping("/events")
    public Result<java.util.Map<String, Integer>> events(@AuthenticationPrincipal Long userId, @RequestBody JsonNode body) {
        return Result.success(java.util.Map.of("saved", queries.saveEvents(userId, body)));
    }

    @PostMapping("/dictation/sessions")
    public Result<DeviceRound> openRound(@AuthenticationPrincipal Long userId,
                                          @RequestBody(required = false) OpenRoundRequest request) {
        if (request != null && request.clientSessionId() != null && request.clientSessionId().length() > 80) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "会话编号过长");
        }
        boolean remedial = request != null && Boolean.TRUE.equals(request.remedial());
        String source = request == null ? null : request.sourceSessionId();
        String deviceId = request == null ? null : request.deviceId();
        return Result.success(practice.openDeviceRound(owner(userId, deviceId), remedial, source));
    }

    @PostMapping("/dictation/remedial-words")
    public Result<RemedialPlanner.Plan> remedialWords(@RequestBody(required = false) RemedialWordRequest request) {
        RemedialWordRequest body = request == null
                ? new RemedialWordRequest(null, null, null, null, null, null) : request;
        return Result.success(practice.planDeviceRemedial(body.knowledgeCode(), body.cause(), body.rule(),
                body.word(), body.zh(), body.hint()));
    }

    @PostMapping("/dictation/sessions/{sessionId}/answers")
    public Result<AnswerResult> recordAnswer(@AuthenticationPrincipal Long userId, @PathVariable long sessionId,
                                              @RequestBody(required = false) DeviceAnswerRequest request) {
        DeviceAnswerRequest body = request == null
                ? new DeviceAnswerRequest(null, null, null, null, null, null, null, null) : request;
        return Result.success(practice.recordDeviceAnswer(owner(userId, body.deviceId()), sessionId, body.word(), body.zh(),
                body.answer(), body.asrText(),
                ProcessInput.device(body.repeatCount(), body.pauseMs(), body.responseMs())));
    }

    @PostMapping("/dictation/sessions/{sessionId}/finish")
    public Result<DeviceRound> finishRound(@AuthenticationPrincipal Long userId, @PathVariable long sessionId,
                                            @RequestBody(required = false) FinishRequest request) {
        String deviceId = request == null ? null : request.deviceId();
        return Result.success(practice.finishDeviceRound(owner(userId, deviceId), sessionId));
    }

    private long owner(Long principal, String deviceId) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return bindings.resolve(deviceId, principal);
    }

    public record StartRequest(Long unitId) {
    }

    public record AnswerRequest(String answer, String asrText, Integer repeatCount, Long pauseMs, Long responseMs) {
    }

    public record OpenRoundRequest(String clientSessionId, String deviceId, Boolean remedial, String sourceSessionId) {
    }

    public record RemedialWordRequest(String knowledgeCode, String cause, String rule, String word, String zh,
                                       String hint) {
    }

    public record DeviceAnswerRequest(String word, String zh, String answer, String asrText,
                                       Integer repeatCount, Long pauseMs, Long responseMs, String deviceId) {
    }

    public record FinishRequest(String deviceId) {
    }
}
