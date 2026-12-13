package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.SongAuditSnapshotDto;
import com.devteria.identityservice.entity.AdminAuditLog;
import com.devteria.identityservice.repository.AdminAuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Slf4j
public class AdminAuditService {

    private final AdminAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.REQUIRED)
    public void logSuccess(String adminUsername, String actionType, String targetEntityId,
                           SongAuditSnapshotDto beforeState, SongAuditSnapshotDto afterState) {
        try {
            String beforeJson = beforeState != null ? objectMapper.writeValueAsString(beforeState) : null;
            String afterJson = afterState != null ? objectMapper.writeValueAsString(afterState) : null;

            AdminAuditLog auditLog = AdminAuditLog.builder()
                    .adminUsername(adminUsername)
                    .actionType(actionType)
                    .targetEntityId(targetEntityId)
                    .beforeStateJson(beforeJson)
                    .afterStateJson(afterJson)
                    .status("SUCCESS")
                    .timestamp(LocalDateTime.now())
                    .build();

            auditLogRepository.save(auditLog);
            log.info("[Admin Audit] Ghi nhận thành công: Admin='{}', Action='{}', Target='{}'",
                    adminUsername, actionType, targetEntityId);
        } catch (Exception e) {
            log.error("[Admin Audit] Lỗi ghi nhật ký kiểm toán thành công: {}", e.getMessage(), e);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logFailed(String adminUsername, String actionType, String targetEntityId, String failureReason) {
        try {
            AdminAuditLog auditLog = AdminAuditLog.builder()
                    .adminUsername(adminUsername)
                    .actionType(actionType)
                    .targetEntityId(targetEntityId)
                    .status("FAILED")
                    .errorMessage(failureReason)
                    .timestamp(LocalDateTime.now())
                    .build();

            auditLogRepository.save(auditLog);
            log.warn("[Admin Audit] Ghi nhận thất bại: Admin='{}', Action='{}', Target='{}', Error='{}'",
                    adminUsername, actionType, targetEntityId, failureReason);
        } catch (Exception e) {
            log.error("[Admin Audit] Lỗi ghi nhật ký kiểm toán thất bại: {}", e.getMessage(), e);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logCancelled(String adminUsername, String actionType, String targetEntityId, String reason) {
        try {
            AdminAuditLog auditLog = AdminAuditLog.builder()
                    .adminUsername(adminUsername)
                    .actionType(actionType)
                    .targetEntityId(targetEntityId)
                    .status("CANCELLED")
                    .errorMessage(reason)
                    .timestamp(LocalDateTime.now())
                    .build();

            auditLogRepository.save(auditLog);
            log.info("[Admin Audit] Ghi nhận hủy bỏ: Admin='{}', Action='{}', Target='{}'",
                    adminUsername, actionType, targetEntityId);
        } catch (Exception e) {
            log.error("[Admin Audit] Lỗi ghi nhật ký kiểm toán hủy bỏ: {}", e.getMessage(), e);
        }
    }
}
