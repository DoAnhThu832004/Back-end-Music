package com.devteria.identityservice.repository;

import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.enums.ProposalStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface AdminActionProposalRepository extends JpaRepository<AdminActionProposal, String> {

    Optional<AdminActionProposal> findByIdAndAdminUsername(String id, String adminUsername);

    List<AdminActionProposal> findAllByAdminUsernameAndStatusOrderByCreatedAtDesc(String adminUsername, ProposalStatus status);

    List<AdminActionProposal> findAllByAdminUsernameOrderByCreatedAtDesc(String adminUsername);

    /** Các đề xuất của một lô dọn kho nhạc (chỉ admin tạo lô mới thấy được). */
    List<AdminActionProposal> findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(String batchId, String adminUsername);

    /** Đề xuất còn chờ duyệt thuộc các lô cũ: bị hủy khi Admin quét lại để không có hai đề xuất cho cùng một bài. */
    List<AdminActionProposal> findAllByAdminUsernameAndStatusAndBatchIdIsNotNull(String adminUsername, ProposalStatus status);

    /**
     * Khóa đơn thực thi nguyên tử (Conditional Update):
     * Chỉ cho phép đổi trạng thái sang EXECUTING nếu proposal đang ở PENDING hoặc FAILED,
     * chưa hết hạn (expiresAt > now) và thuộc về admin đang đăng nhập.
     * Cập nhật fencing token, executingStartedAt và tăng version (optimistic locking).
     * Trả về 1 nếu thành công, 0 nếu bị race-condition hoặc vi phạm điều kiện.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.status = com.devteria.identityservice.enums.ProposalStatus.EXECUTING, " +
            "    p.failureReason = NULL, " +
            "    p.executionToken = :executionToken, " +
            "    p.executingStartedAt = :now, " +
            "    p.version = p.version + 1 " +
            "WHERE p.id = :proposalId " +
            "  AND p.status IN (com.devteria.identityservice.enums.ProposalStatus.PENDING, com.devteria.identityservice.enums.ProposalStatus.FAILED) " +
            "  AND p.expiresAt > :now " +
            "  AND p.adminUsername = :currentAdmin")
    int markExecutingIfPending(
            @Param("proposalId") String proposalId,
            @Param("currentAdmin") String currentAdmin,
            @Param("now") LocalDateTime now,
            @Param("executionToken") String executionToken
    );

    /**
     * Đổi trạng thái sang EXECUTED có kiểm tra Fencing Token và tăng version.
     * Nếu phiên chạy hiện tại đã bị timeout hoặc scheduler đánh dấu FAILED,
     * token không khớp và câu lệnh trả về 0 -> kích hoạt Rollback toàn bộ dữ liệu đột biến.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.status = com.devteria.identityservice.enums.ProposalStatus.EXECUTED, " +
            "    p.executedAt = :now, " +
            "    p.version = p.version + 1 " +
            "WHERE p.id = :proposalId " +
            "  AND p.status = com.devteria.identityservice.enums.ProposalStatus.EXECUTING " +
            "  AND p.executionToken = :executionToken")
    int markExecutedWithFence(
            @Param("proposalId") String proposalId,
            @Param("now") LocalDateTime now,
            @Param("executionToken") String executionToken
    );

    /**
     * Đổi trạng thái sang FAILED và gia hạn TTL có kiểm tra Fencing Token và tăng version.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.status = com.devteria.identityservice.enums.ProposalStatus.FAILED, " +
            "    p.failureReason = :reason, " +
            "    p.expiresAt = :extendedTtl, " +
            "    p.version = p.version + 1 " +
            "WHERE p.id = :proposalId " +
            "  AND p.status = com.devteria.identityservice.enums.ProposalStatus.EXECUTING " +
            "  AND p.executionToken = :executionToken")
    int markFailedAndExtendTtlWithFence(
            @Param("proposalId") String proposalId,
            @Param("reason") String reason,
            @Param("extendedTtl") LocalDateTime extendedTtl,
            @Param("executionToken") String executionToken
    );

    /**
     * Khi phát hiện Stale Proposal Data, chuyển thẳng proposal sang CANCELLED để tránh lặp lỗi khi Admin bấm Thử lại.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.status = com.devteria.identityservice.enums.ProposalStatus.CANCELLED, " +
            "    p.failureReason = :reason, " +
            "    p.version = p.version + 1 " +
            "WHERE p.id = :proposalId " +
            "  AND p.status = com.devteria.identityservice.enums.ProposalStatus.EXECUTING " +
            "  AND p.executionToken = :executionToken")
    int markCancelledForStaleData(
            @Param("proposalId") String proposalId,
            @Param("reason") String reason,
            @Param("executionToken") String executionToken
    );

    /**
     * Cập nhật payload đã đóng băng nguyên tử chỉ khi trạng thái đang là PENDING.
     * Tăng version để chống race-condition với nút Xác nhận (Confirm).
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.frozenPayloadJson = :newPayloadJson, " +
            "    p.version = p.version + 1 " +
            "WHERE p.id = :proposalId " +
            "  AND p.status = com.devteria.identityservice.enums.ProposalStatus.PENDING " +
            "  AND p.adminUsername = :currentAdmin")
    int patchFrozenPayloadIfPending(
            @Param("proposalId") String proposalId,
            @Param("newPayloadJson") String newPayloadJson,
            @Param("currentAdmin") String currentAdmin
    );

    /**
     * Hủy bỏ proposal nguyên tử khi còn ở trạng thái PENDING.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.status = com.devteria.identityservice.enums.ProposalStatus.CANCELLED, " +
            "    p.version = p.version + 1 " +
            "WHERE p.id = :proposalId " +
            "  AND p.status = com.devteria.identityservice.enums.ProposalStatus.PENDING " +
            "  AND p.adminUsername = :currentAdmin")
    int markCancelledIfPending(
            @Param("proposalId") String proposalId,
            @Param("currentAdmin") String currentAdmin
    );

    /**
     * Tự phục hồi các proposal bị kẹt ở trạng thái EXECUTING quá thời gian threshold (mặc định 5 phút),
     * dựa vào thời điểm executing_started_at thay vì created_at.
     * Gia hạn TTL để Admin có thể bấm "Thử lại" mà không bị PROPOSAL_EXPIRED.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE AdminActionProposal p " +
            "SET p.status = com.devteria.identityservice.enums.ProposalStatus.FAILED, " +
            "    p.failureReason = :reason, " +
            "    p.expiresAt = :extendedTtl, " +
            "    p.version = p.version + 1 " +
            "WHERE p.status = com.devteria.identityservice.enums.ProposalStatus.EXECUTING " +
            "  AND p.executingStartedAt < :threshold")
    int markStuckProposalsFailed(
            @Param("threshold") LocalDateTime threshold,
            @Param("extendedTtl") LocalDateTime extendedTtl,
            @Param("reason") String reason
    );
}
