package com.devteria.identityservice.service.guard;

import com.devteria.identityservice.enums.MessageSender;
import com.devteria.identityservice.repository.ChatMessageRepository;
import com.devteria.identityservice.repository.ChatSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * Lưu trạng thái guard trong MySQL:
 * - Rate limit / quota: đếm tin nhắn USER đã lưu trong chat_message theo thời gian.
 * - Khóa stream: cột chat_session.stream_lease_until, cập nhật nguyên tử bằng một câu UPDATE có điều kiện.
 *   Khóa tự hết hạn nên không bị kẹt vĩnh viễn khi server sập giữa chừng.
 */
@Component
@RequiredArgsConstructor
public class DatabaseAiChatGuardStore implements AiChatGuardStore {

    private final ChatMessageRepository chatMessageRepository;
    private final ChatSessionRepository chatSessionRepository;

    @Override
    public long countUserRequestsSince(String userId, LocalDateTime since) {
        return chatMessageRepository.countByUserAndSenderSince(userId, MessageSender.USER, since);
    }

    @Override
    public void recordUserRequest(String userId, LocalDateTime at) {
        // Không cần: AiChatController lưu tin nhắn USER ngay sau khi qua guard.
    }

    @Override
    public boolean tryAcquireSessionLease(String sessionId, LocalDateTime now, LocalDateTime leaseUntil) {
        return chatSessionRepository.tryAcquireStreamLease(sessionId, now, leaseUntil) == 1;
    }

    @Override
    public void releaseSessionLease(String sessionId) {
        chatSessionRepository.releaseStreamLease(sessionId);
    }

    @Override
    public boolean isSessionLeased(String sessionId, LocalDateTime now) {
        return chatSessionRepository.countActiveStreamLease(sessionId, now) > 0;
    }

    @Override
    public void resetUser(String userId) {
        // Bộ đếm dựa trên tin nhắn đã lưu, không có gì để xóa.
    }
}
