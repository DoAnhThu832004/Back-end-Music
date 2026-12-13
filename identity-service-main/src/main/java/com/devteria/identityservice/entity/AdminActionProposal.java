package com.devteria.identityservice.entity;

import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "admin_action_proposals", indexes = {
        @Index(name = "idx_proposal_admin_status", columnList = "admin_username, status"),
        @Index(name = "idx_proposal_executing", columnList = "status, executing_started_at"),
        @Index(name = "idx_proposal_expires_at", columnList = "expires_at"),
        @Index(name = "idx_proposal_batch", columnList = "batch_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminActionProposal extends AbstractAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "admin_username", nullable = false)
    private String adminUsername;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_type", nullable = false)
    private ActionType actionType;

    @Column(name = "frozen_payload_json", columnDefinition = "LONGTEXT", nullable = false)
    private String frozenPayloadJson;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ProposalStatus status;

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "execution_token", length = 36)
    private String executionToken;

    @Column(name = "executing_started_at", columnDefinition = "DATETIME(6)")
    private LocalDateTime executingStartedAt;

    @Column(name = "expires_at", nullable = false, columnDefinition = "DATETIME(6)")
    private LocalDateTime expiresAt;

    @Column(name = "executed_at", columnDefinition = "DATETIME(6)")
    private LocalDateTime executedAt;

    /** Mã lô khi đề xuất được tạo hàng loạt (Catalog Steward) để Admin duyệt/hủy cả lô một lần. */
    @Column(name = "batch_id", length = 36)
    private String batchId;

    @Version
    @Column(name = "version", nullable = false)
    @Builder.Default
    private Long version = 0L;
}
