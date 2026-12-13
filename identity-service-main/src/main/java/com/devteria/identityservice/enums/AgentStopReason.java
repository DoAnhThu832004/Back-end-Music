package com.devteria.identityservice.enums;

/**
 * Lý do vòng lặp Agent dừng (Reason Code - bài N4 / Day 1-4 "4 luật dừng").
 * Được lưu vào chat_message.stop_reason, gửi trong gói COMPLETE và đếm qua metric ai.agent.stop.
 */
public enum AgentStopReason {
    /** Model trả lời văn bản cuối cùng trong giới hạn vòng lặp. */
    FINAL_ANSWER,
    /** Chạm MAX_TOOL_ITERATIONS: vòng cuối bị bỏ tools để buộc model trả lời. */
    MAX_ITERATIONS,
    /** Model gọi lại cùng tool với cùng tham số: chặn và buộc trả lời bằng kết quả đã có. */
    REPEATED_TOOL_CALL,
    /** Gemini trả về rỗng / không có candidate / không có chữ. */
    EMPTY_RESPONSE,
    /** Gemini chặn vì an toàn (promptFeedback.blockReason hoặc finishReason SAFETY...). */
    SAFETY_BLOCKED,
    /** Không nhận được chunk đầu tiên trong firstTokenTimeoutMs. */
    FIRST_TOKEN_TIMEOUT,
    /** Lỗi upstream Gemini (5xx, 429, mạng...). */
    UPSTREAM_ERROR,
    /** Client ngắt kết nối giữa chừng. */
    CLIENT_ABORT,
    /** Hết slot xử lý đồng thời hoặc không thể fallback an toàn. */
    SERVER_BUSY
}
