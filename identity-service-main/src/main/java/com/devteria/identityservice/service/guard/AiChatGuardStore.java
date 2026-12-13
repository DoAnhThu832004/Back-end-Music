package com.devteria.identityservice.service.guard;

import java.time.LocalDateTime;

/**
 * Nơi lưu trạng thái của AiChatGuardService (rate limit, quota, khóa stream theo phiên).
 * Bản chạy thật dùng DB ({@link DatabaseAiChatGuardStore}) để:
 * - không mất quota khi server restart,
 * - không phình bộ nhớ theo số user,
 * - đúng khi chạy nhiều instance phía sau load balancer.
 */
public interface AiChatGuardStore {

    /** Số yêu cầu chat của user kể từ thời điểm {@code since}. */
    long countUserRequestsSince(String userId, LocalDateTime since);

    /** Ghi nhận một yêu cầu hợp lệ (bản DB không cần: tin nhắn USER được lưu ngay sau đó). */
    void recordUserRequest(String userId, LocalDateTime at);

    /** Lấy khóa stream có hạn cho phiên. Trả về false nếu phiên đang có khóa còn hiệu lực. */
    boolean tryAcquireSessionLease(String sessionId, LocalDateTime now, LocalDateTime leaseUntil);

    void releaseSessionLease(String sessionId);

    boolean isSessionLeased(String sessionId, LocalDateTime now);

    /** Xóa bộ đếm của user (chỉ dùng cho test / thao tác quản trị). */
    void resetUser(String userId);
}
