package com.devteria.identityservice.service;

import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.service.guard.AiChatGuardStore;
import com.devteria.identityservice.service.guard.InMemoryAiChatGuardStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Bảo vệ luồng AI Chat:
 * - Khóa phiên: mỗi session chỉ có 1 luồng stream (khóa có hạn, tự hết hạn sau SESSION_LEASE).
 * - Rate limit: tối đa 5 tin nhắn / phút / user (cửa sổ trượt).
 * - Quota: tối đa 50 tin nhắn / ngày / user.
 * Trạng thái nằm trong {@link AiChatGuardStore}: bản chạy thật lưu trong DB nên không mất khi restart,
 * không phình RAM và đúng khi chạy nhiều instance.
 */
@Service
@Slf4j
public class AiChatGuardService {

    public static final int MAX_REQUESTS_PER_MINUTE = 5;
    public static final int MAX_REQUESTS_PER_DAY = 50;
    /** Dài hơn timeout của SseEmitter (90s) để khóa không hết hạn khi stream vẫn đang chạy. */
    public static final Duration SESSION_LEASE = Duration.ofSeconds(120);
    private static final Duration ONE_MINUTE = Duration.ofMinutes(1);

    private final AiChatGuardStore store;
    private final Clock clock;

    /** Dùng cho unit test: lưu trong RAM. */
    public AiChatGuardService() {
        this(new InMemoryAiChatGuardStore(), Clock.systemDefaultZone());
    }

    @Autowired
    public AiChatGuardService(AiChatGuardStore store, @Autowired(required = false) Clock clock) {
        this.store = store;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
    }

    /**
     * Cố gắng lấy khóa cho phiên chat (Concurrency Session Lock).
     * @return true nếu lấy khóa thành công, false nếu phiên đang có stream chạy dở
     */
    public boolean tryAcquireSessionLock(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return false;
        LocalDateTime now = LocalDateTime.now(clock);
        return store.tryAcquireSessionLease(sessionId, now, now.plus(SESSION_LEASE));
    }

    /**
     * Kiểm tra và lấy khóa cho phiên chat. Ném ngoại lệ AI_SESSION_BUSY (409 Conflict) nếu đang bận.
     */
    public void checkAndLockSession(String sessionId) {
        if (!tryAcquireSessionLock(sessionId)) {
            log.warn("[AI Guard] Phiên chat {} đang có luồng stream AI chạy dở (Conflict).", sessionId);
            throw new AppException(ErrorCode.AI_SESSION_BUSY);
        }
    }

    /**
     * Giải phóng khóa cho phiên chat khi stream kết thúc, lỗi hoặc ngắt kết nối.
     */
    public void releaseSessionLock(String sessionId) {
        if (sessionId != null) {
            try {
                store.releaseSessionLease(sessionId);
                log.debug("[AI Guard] Đã giải phóng khóa cho session {}", sessionId);
            } catch (Exception e) {
                // Khóa sẽ tự hết hạn sau SESSION_LEASE, không chặn luồng gọi
                log.warn("[AI Guard] Không giải phóng được khóa session {}: {}", sessionId, e.getMessage());
            }
        }
    }

    public boolean isSessionLocked(String sessionId) {
        return sessionId != null && store.isSessionLeased(sessionId, LocalDateTime.now(clock));
    }

    /**
     * Kiểm tra và ghi nhận lượt gửi tin nhắn của User:
     * - Tối đa 5 tin nhắn / phút (Sliding window)
     * - Tối đa 50 tin nhắn / ngày
     * Ném AppException(ErrorCode.AI_RATE_LIMIT_EXCEEDED) nếu vượt ngưỡng.
     */
    public void validateAndRecordUserRequest(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new AppException(ErrorCode.UNAUTHENTICATED);
        }
        LocalDateTime now = LocalDateTime.now(clock);

        long lastMinute = store.countUserRequestsSince(userId, now.minus(ONE_MINUTE));
        if (lastMinute >= MAX_REQUESTS_PER_MINUTE) {
            log.warn("[AI Guard] User {} vượt quá giới hạn {} tin nhắn/phút.", userId, MAX_REQUESTS_PER_MINUTE);
            throw new AppException(ErrorCode.AI_RATE_LIMIT_EXCEEDED);
        }

        long today = store.countUserRequestsSince(userId, now.toLocalDate().atStartOfDay());
        if (today >= MAX_REQUESTS_PER_DAY) {
            log.warn("[AI Guard] User {} đã dùng hết hạn mức {} tin nhắn/ngày.", userId, MAX_REQUESTS_PER_DAY);
            throw new AppException(ErrorCode.AI_RATE_LIMIT_EXCEEDED);
        }

        store.recordUserRequest(userId, now);
    }

    public int getRemainingDailyQuota(String userId) {
        if (userId == null) return 0;
        LocalDateTime startOfDay = LocalDateTime.now(clock).toLocalDate().atStartOfDay();
        long used = store.countUserRequestsSince(userId, startOfDay);
        return (int) Math.max(0, MAX_REQUESTS_PER_DAY - used);
    }

    public void resetLimitsForUser(String userId) {
        if (userId != null) {
            store.resetUser(userId);
        }
    }
}
