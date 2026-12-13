package com.devteria.identityservice.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "admin_audit_logs", indexes = {
        @Index(name = "idx_audit_admin", columnList = "admin_username"),
        @Index(name = "idx_audit_entity", columnList = "target_entity_id"),
        @Index(name = "idx_audit_timestamp", columnList = "timestamp")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AdminAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "admin_username", nullable = false)
    private String adminUsername;

    @Column(name = "action_type", nullable = false)
    private String actionType; // CREATE_SONG, UPDATE_SONG, DELETE_SONG, BATCH_UPDATE_GENRE, RESTORE_SONG

    @Column(name = "target_entity_id", nullable = false)
    private String targetEntityId; // ID bài hát hoặc "BATCH"

    @Column(name = "before_state_json", columnDefinition = "LONGTEXT")
    private String beforeStateJson;

    @Column(name = "after_state_json", columnDefinition = "LONGTEXT")
    private String afterStateJson;

    @Column(nullable = false)
    private String status; // SUCCESS, FAILED, CANCELLED

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(nullable = false, columnDefinition = "DATETIME(6)")
    private LocalDateTime timestamp;

    @PrePersist
    protected void onPrePersist() {
        if (this.timestamp == null) {
            this.timestamp = LocalDateTime.now();
        }
    }
}
