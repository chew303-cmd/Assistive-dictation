package com.assistive.backend.controller;

import com.assistive.backend.common.Result;
import com.assistive.backend.practice.DeviceBindingService;
import com.assistive.backend.practice.DeviceBindingService.BindingView;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/account/device")
public class DeviceBindingController {
    private final DeviceBindingService bindings;

    public DeviceBindingController(DeviceBindingService bindings) {
        this.bindings = bindings;
    }

    @GetMapping
    public Result<BindingView> current(@AuthenticationPrincipal Long userId) {
        return Result.success(bindings.current(requireUser(userId)));
    }

    @PutMapping
    public Result<BindingView> bind(@AuthenticationPrincipal Long userId,
                                     @RequestBody(required = false) BindRequest request) {
        String deviceId = request == null ? null : request.deviceId();
        return Result.success(bindings.bind(requireUser(userId), deviceId));
    }

    @DeleteMapping
    public Result<BindingView> unbind(@AuthenticationPrincipal Long userId) {
        return Result.success(bindings.unbind(requireUser(userId)));
    }

    private static long requireUser(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return userId;
    }

    public record BindRequest(String deviceId) {
    }
}
