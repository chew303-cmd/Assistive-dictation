package com.assistive.backend.practice;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;

/**
 * 一台设备对应一个孩子账号。设备 ID 只决定记到谁名下，不能代替设备令牌。
 * 没有绑定、或设备 ID 不可用时，调用方继续用原来的演示账号。
 */
@Service
@Transactional
public class DeviceBindingService {
    static final String UNKNOWN_DEVICE = "unknown-device";
    private static final int MAX_LENGTH = 128;

    private final JdbcClient jdbc;

    public DeviceBindingService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 按设备 ID 找绑定用户。空白、过长或查不到时返回 fallback，不抛错。
     */
    public long resolve(String raw, long fallbackUserId) {
        String key = lookupKey(raw);
        if (key.isEmpty()) {
            return fallbackUserId;
        }
        return findByDevice(key).map(BindingRow::userId).orElse(fallbackUserId);
    }

    @Transactional(readOnly = true)
    public BindingView current(long userId) {
        return findByUser(userId).map(this::view).orElseGet(BindingView::unbound);
    }

    public BindingView bind(long userId, String raw) {
        String key = requireKey(raw);
        Optional<BindingRow> taken = findByDevice(key);
        if (taken.isPresent()) {
            if (taken.get().userId() == userId) {
                return view(taken.get());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这台设备已经绑定了别的账号");
        }
        if (findByUser(userId).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先解绑当前设备");
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbc.sql("""
                INSERT INTO device_binding (device_id, user_id, bound_at)
                VALUES (:deviceId, :userId, :boundAt)
                """).param("deviceId", key).param("userId", userId).param("boundAt", now).update();
        return view(findByDevice(key).orElseThrow());
    }

    public BindingView unbind(long userId) {
        jdbc.sql("DELETE FROM device_binding WHERE user_id = :userId").param("userId", userId).update();
        return BindingView.unbound();
    }

    private BindingView view(BindingRow row) {
        Instant boundAt = row.boundAt() == null ? null : row.boundAt().toInstant(ZoneOffset.UTC);
        return new BindingView(true, row.deviceId(), boundAt);
    }

    private Optional<BindingRow> findByDevice(String deviceId) {
        return jdbc.sql("""
                SELECT device_id, user_id, bound_at
                FROM device_binding WHERE device_id = :deviceId
                """).param("deviceId", deviceId).query(BindingRow.class).optional();
    }

    private Optional<BindingRow> findByUser(long userId) {
        return jdbc.sql("""
                SELECT device_id, user_id, bound_at
                FROM device_binding WHERE user_id = :userId
                """).param("userId", userId).query(BindingRow.class).optional();
    }

    private static String requireKey(String raw) {
        if (raw == null || raw.strip().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写设备 ID");
        }
        String text = raw.strip().toLowerCase(Locale.ROOT);
        if (text.codePointCount(0, text.length()) > MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 过长");
        }
        if (text.codePoints().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备 ID 含有不能使用的字符");
        }
        if (UNKNOWN_DEVICE.equals(text)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "unknown-device 不是具体设备，请填连接日志里的 device-id");
        }
        return text;
    }

    private static String lookupKey(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.codePointCount(0, text.length()) > MAX_LENGTH) {
            return "";
        }
        if (text.codePoints().anyMatch(Character::isISOControl)) {
            return "";
        }
        return text;
    }

    private record BindingRow(String deviceId, long userId, LocalDateTime boundAt) {
    }

    public record BindingView(boolean bound, String deviceId, Instant boundAt) {
        public static BindingView unbound() {
            return new BindingView(false, null, null);
        }
    }
}
