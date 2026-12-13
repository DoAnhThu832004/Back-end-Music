-- V6: Tạo bảng quản lý Đề xuất Hành động của AI Admin và Nhật ký Kiểm toán (Audit Logs)
-- Đồng thời bổ sung cột xóa mềm deleted_at cho bảng bài hát (song)

CREATE TABLE IF NOT EXISTS admin_action_proposals (
    id VARCHAR(36) PRIMARY KEY,
    admin_username VARCHAR(255) NOT NULL,
    action_type VARCHAR(50) NOT NULL,
    frozen_payload_json LONGTEXT NOT NULL,
    status VARCHAR(30) NOT NULL,
    failure_reason TEXT NULL,
    expires_at DATETIME(6) NOT NULL,
    executed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    created_by VARCHAR(255),
    last_modified_by VARCHAR(255),
    INDEX idx_proposal_admin_status (admin_username, status),
    INDEX idx_proposal_executing (status, created_at),
    INDEX idx_proposal_expires_at (expires_at)
);

CREATE TABLE IF NOT EXISTS admin_audit_logs (
    id VARCHAR(36) PRIMARY KEY,
    admin_username VARCHAR(255) NOT NULL,
    action_type VARCHAR(50) NOT NULL,
    target_entity_id VARCHAR(255) NOT NULL,
    before_state_json LONGTEXT NULL,
    after_state_json LONGTEXT NULL,
    status VARCHAR(30) NOT NULL,
    error_message TEXT NULL,
    timestamp DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_audit_admin (admin_username),
    INDEX idx_audit_entity (target_entity_id),
    INDEX idx_audit_timestamp (timestamp)
);

-- Bổ sung cột deleted_at cho bảng song (Soft Delete - cú pháp chuẩn MySQL 8.0)
ALTER TABLE song ADD COLUMN deleted_at DATETIME(6) NULL;
CREATE INDEX idx_song_deleted_at ON song (deleted_at);
