-- Catalog Steward: gom đề xuất dọn kho nhạc thành lô để Admin duyệt / hủy một lần.
-- (Dự án dùng ddl-auto: update nên cột được Hibernate tự tạo; file này là tài liệu và dùng khi chạy migration thủ công.)
ALTER TABLE admin_action_proposals ADD COLUMN batch_id VARCHAR(36) NULL;
CREATE INDEX idx_proposal_batch ON admin_action_proposals (batch_id);
