package com.devteria.identityservice.service.guard;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bản lưu trong RAM, chỉ dùng cho unit test hoặc chạy thử một instance.
 * Không đăng ký làm Spring bean: bản chạy thật là {@link DatabaseAiChatGuardStore}.
 */
public class InMemoryAiChatGuardStore implements AiChatGuardStore {

    /** Giữ lịch sử tối đa 1 ngày + 1 phút cho mỗi user, cũ hơn thì dọn để không phình bộ nhớ. */
    private static final long RETENTION_SECONDS = 24 * 60 * 60 + 60;

    private final Map<String, Deque<LocalDateTime>> requestsByUser = new ConcurrentHashMap<>();
    private final Map<String, LocalDateTime> sessionLeases = new ConcurrentHashMap<>();

    @Override
    public synchronized long countUserRequestsSince(String userId, LocalDateTime since) {
        Deque<LocalDateTime> requests = requestsByUser.get(userId);
        if (requests == null) {
            return 0;
        }
        return requests.stream().filter(t -> !t.isBefore(since)).count();
    }

    @Override
    public synchronized void recordUserRequest(String userId, LocalDateTime at) {
        Deque<LocalDateTime> requests = requestsByUser.computeIfAbsent(userId, k -> new ArrayDeque<>());
        requests.addLast(at);
        LocalDateTime cutoff = at.minusSeconds(RETENTION_SECONDS);
        while (!requests.isEmpty() && requests.peekFirst().isBefore(cutoff)) {
            requests.pollFirst();
        }
    }

    @Override
    public boolean tryAcquireSessionLease(String sessionId, LocalDateTime now, LocalDateTime leaseUntil) {
        if (sessionId == null) {
            return false;
        }
        boolean[] acquired = {false};
        sessionLeases.compute(sessionId, (id, current) -> {
            if (current == null || current.isBefore(now)) {
                acquired[0] = true;
                return leaseUntil;
            }
            return current;
        });
        return acquired[0];
    }

    @Override
    public void releaseSessionLease(String sessionId) {
        if (sessionId != null) {
            sessionLeases.remove(sessionId);
        }
    }

    @Override
    public boolean isSessionLeased(String sessionId, LocalDateTime now) {
        if (sessionId == null) {
            return false;
        }
        LocalDateTime until = sessionLeases.get(sessionId);
        return until != null && !until.isBefore(now);
    }

    @Override
    public synchronized void resetUser(String userId) {
        if (userId != null) {
            requestsByUser.remove(userId);
        }
    }
}
