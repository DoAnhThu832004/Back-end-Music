-- =========================================================================
-- V7: Thêm execution_token (fencing token), executing_started_at và version
-- để bảo vệ giao dịch chống Zombie Execution và xung đột cập nhật lạc quan
-- =========================================================================

ALTER TABLE admin_action_proposals
    ADD COLUMN execution_token VARCHAR(36) NULL,
    ADD COLUMN executing_started_at DATETIME(6) NULL,
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

-- Xóa index cũ (status, created_at) và thay thế bằng index tối ưu cho scheduler (status, executing_started_at)
DROP INDEX idx_proposal_executing ON admin_action_proposals;
CREATE INDEX idx_proposal_executing ON admin_action_proposals (status, executing_started_at);
