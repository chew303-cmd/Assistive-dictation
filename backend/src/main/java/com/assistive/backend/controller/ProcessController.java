package com.assistive.backend.controller;

import com.assistive.backend.common.Result;
import com.assistive.backend.practice.ErrorModelAnalysis;
import com.assistive.backend.practice.ParentReportService;
import com.assistive.backend.practice.ParentReportService.ParentReport;
import com.assistive.backend.practice.PracticeQueryService;
import com.assistive.backend.practice.PracticeQueryService.AttemptView;
import com.assistive.backend.practice.PracticeQueryService.DeviceActivity;
import com.assistive.backend.practice.PracticeQueryService.EventView;
import com.assistive.backend.practice.PracticeQueryService.ReportView;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/practice")
public class ProcessController {
    private final PracticeQueryService queries;
    private final ErrorModelAnalysis errorModel;
    private final ParentReportService parentReports;

    public ProcessController(PracticeQueryService queries, ErrorModelAnalysis errorModel,
                             ParentReportService parentReports) {
        this.queries = queries;
        this.errorModel = errorModel;
        this.parentReports = parentReports;
    }

    @GetMapping("/attempts")
    public Result<List<AttemptView>> attempts(@AuthenticationPrincipal Long userId) {
        return Result.success(queries.attempts(userId));
    }

    @GetMapping("/events")
    public Result<List<EventView>> events(@AuthenticationPrincipal Long userId,
                                           @RequestParam(required = false) String sessionKey) {
        return Result.success(queries.events(userId, sessionKey));
    }

    @GetMapping("/report")
    public Result<ReportView> report(@AuthenticationPrincipal Long userId) {
        return Result.success(queries.report(userId));
    }

    @GetMapping("/parent-report")
    public Result<ParentReport> parentReport(@AuthenticationPrincipal Long userId,
                                             @RequestParam(defaultValue = "7d") String range) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return Result.success(parentReports.report(userId, range));
    }

    @GetMapping("/device-activity")
    public Result<DeviceActivity> deviceActivity(@AuthenticationPrincipal Long userId) {
        return Result.success(queries.deviceActivity(userId));
    }

    @GetMapping("/error-model")
    public Result<Map<String, Object>> errorModel() {
        return Result.success(errorModel.load());
    }
}
