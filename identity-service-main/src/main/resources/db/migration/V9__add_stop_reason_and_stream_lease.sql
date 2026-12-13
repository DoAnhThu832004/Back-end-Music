-- V9: Lý do dừng của vòng lặp Agent + khóa stream theo phiên lưu ở DB (thay cho ConcurrentHashMap trong RAM)

ALTER TABLE chat_message ADD COLUMN stop_reason VARCHAR(32) NULL;

-- Khóa có hạn (lease): một phiên chỉ có 1 luồng stream; tự hết hạn nếu server sập giữa chừng
ALTER TABLE chat_session ADD COLUMN stream_lease_until DATETIME(6) NULL;

-- Phục vụ đếm rate limit / quota theo user (đếm tin nhắn USER theo thời gian)
CREATE INDEX idx_chat_message_sender_created ON chat_message (sender, created_at);
