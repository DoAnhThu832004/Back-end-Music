package com.devteria.identityservice.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bộ nhớ ngắn hạn cho AI Admin Co-pilot: giữ vài lượt hỏi-đáp gần nhất của từng cuộc trò chuyện
 * (khóa = admin + conversationId) để admin có thể nói tiếp kiểu "đổi thể loại bài vừa rồi thành Ballad".
 *
 * Lưu trong Caffeine (RAM), tự hết hạn sau IDLE_TTL không dùng. Đây là ngữ cảnh hội thoại tạm thời:
 * mất khi restart thì admin chỉ cần nói lại, không ảnh hưởng dữ liệu (mọi thay đổi đều đi qua Proposal trong DB).
 */
@Component
public class AdminConversationMemory {

    public static final int MAX_MESSAGES = 10;
    public static final int MAX_CHARS = 4000;
    static final Duration IDLE_TTL = Duration.ofMinutes(30);

    private final Cache<String, List<Map<String, Object>>> conversations = Caffeine.newBuilder()
            .expireAfterAccess(IDLE_TTL)
            .maximumSize(1_000)
            .build();

    /** Lịch sử theo định dạng contents của Gemini (role user/model), cũ nhất trước. */
    public List<Map<String, Object>> history(String adminUsername, String conversationId) {
        List<Map<String, Object>> turns = conversations.getIfPresent(key(adminUsername, conversationId));
        if (turns == null) {
            return List.of();
        }
        synchronized (turns) {
            return new ArrayList<>(turns);
        }
    }

    /** Ghi một lượt: câu lệnh của admin và câu trả lời cuối cùng của AI (kèm tóm tắt đề xuất nếu có). */
    public void append(String adminUsername, String conversationId, String adminMessage, String aiReply) {
        if (adminMessage == null || adminMessage.isBlank() || aiReply == null || aiReply.isBlank()) {
            return;
        }
        List<Map<String, Object>> turns = conversations.get(key(adminUsername, conversationId), k -> new ArrayList<>());
        synchronized (turns) {
            turns.add(block("user", adminMessage));
            turns.add(block("model", aiReply));
            // Cắt theo số tin nhắn và tổng số ký tự (bỏ cặp cũ nhất trước để giữ xen kẽ user/model)
            while (turns.size() > MAX_MESSAGES || (turns.size() > 2 && totalChars(turns) > MAX_CHARS)) {
                turns.remove(0);
                turns.remove(0);
            }
        }
    }

    public void clear(String adminUsername, String conversationId) {
        conversations.invalidate(key(adminUsername, conversationId));
    }

    private static String key(String adminUsername, String conversationId) {
        String conv = (conversationId == null || conversationId.isBlank()) ? "default" : conversationId;
        return adminUsername + "::" + conv;
    }

    private static Map<String, Object> block(String role, String text) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("role", role);
        block.put("parts", List.of(Map.of("text", text)));
        return block;
    }

    @SuppressWarnings("unchecked")
    private static int totalChars(List<Map<String, Object>> turns) {
        int total = 0;
        for (Map<String, Object> turn : turns) {
            for (Map<String, Object> part : (List<Map<String, Object>>) turn.get("parts")) {
                Object text = part.get("text");
                total += text != null ? text.toString().length() : 0;
            }
        }
        return total;
    }
}
