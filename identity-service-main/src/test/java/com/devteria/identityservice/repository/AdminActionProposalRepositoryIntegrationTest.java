package com.devteria.identityservice.repository;

import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class AdminActionProposalRepositoryIntegrationTest {

    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("test_identity_service")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        registry.add("spring.jpa.show-sql", () -> "false");
    }

    @Autowired
    private AdminActionProposalRepository proposalRepository;

    @BeforeEach
    void setUp() {
        proposalRepository.deleteAll();
    }

    @Test
    @DisplayName("markExecutingIfPending thành công: gán executionToken, executingStartedAt và tăng version")
    void markExecutingIfPending_Success() {
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.CREATE_SONG)
                .frozenPayloadJson("{\"name\":\"Test Song\"}")
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        proposal = proposalRepository.save(proposal);
        long initialVersion = proposal.getVersion();

        String token = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now();

        int updated = proposalRepository.markExecutingIfPending(
                proposal.getId(),
                "admin_minh",
                now,
                token
        );

        assertThat(updated).isEqualTo(1);

        AdminActionProposal updatedProposal = proposalRepository.findById(proposal.getId()).orElseThrow();
        assertThat(updatedProposal.getStatus()).isEqualTo(ProposalStatus.EXECUTING);
        assertThat(updatedProposal.getExecutionToken()).isEqualTo(token);
        assertThat(updatedProposal.getExecutingStartedAt()).isNotNull();
        assertThat(updatedProposal.getVersion()).isEqualTo(initialVersion + 1);
    }

    @Test
    @DisplayName("CC-01: Double-tap markExecutingIfPending chặn luồng thứ hai (affectedRows = 0)")
    void markExecutingIfPending_DoubleTap_Fails() {
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.DELETE_SONG)
                .frozenPayloadJson("{\"songId\":\"song-123\"}")
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        proposal = proposalRepository.save(proposal);

        String token1 = UUID.randomUUID().toString();
        String token2 = UUID.randomUUID().toString();

        // Luồng 1: Thành công
        int firstUpdate = proposalRepository.markExecutingIfPending(proposal.getId(), "admin_minh", LocalDateTime.now(), token1);
        assertThat(firstUpdate).isEqualTo(1);

        // Luồng 2 (Double-tap cùng lúc): Bị chặn, trả về 0
        int secondUpdate = proposalRepository.markExecutingIfPending(proposal.getId(), "admin_minh", LocalDateTime.now(), token2);
        assertThat(secondUpdate).isEqualTo(0);
    }

    @Test
    @DisplayName("markExecutingIfPending thất bại khi admin khác cố tình thực thi proposal của người khác")
    void markExecutingIfPending_DifferentAdmin_Fails() {
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_chinh_chu")
                .actionType(ActionType.UPDATE_SONG)
                .frozenPayloadJson("{\"name\":\"Updated Name\"}")
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        proposal = proposalRepository.save(proposal);

        int updated = proposalRepository.markExecutingIfPending(
                proposal.getId(),
                "admin_gia_mao",
                LocalDateTime.now(),
                UUID.randomUUID().toString()
        );

        assertThat(updated).isEqualTo(0);
    }

    @Test
    @DisplayName("markExecutingIfPending thất bại khi proposal đã quá hạn (expiresAt <= now)")
    void markExecutingIfPending_Expired_Fails() {
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.CREATE_SONG)
                .frozenPayloadJson("{\"name\":\"Expired Song\"}")
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().minusMinutes(1)) // Đã hết hạn
                .build();
        proposal = proposalRepository.save(proposal);

        int updated = proposalRepository.markExecutingIfPending(
                proposal.getId(),
                "admin_minh",
                LocalDateTime.now(),
                UUID.randomUUID().toString()
        );

        assertThat(updated).isEqualTo(0);
    }

    @Test
    @DisplayName("CC-02: markExecutedWithFence chỉ thành công khi executionToken khớp, chặn zombie token")
    void markExecutedWithFence_ValidatesToken() {
        String tokenValid = UUID.randomUUID().toString();
        String tokenZombie = UUID.randomUUID().toString();

        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.CREATE_SONG)
                .frozenPayloadJson("{\"name\":\"Song 1\"}")
                .status(ProposalStatus.EXECUTING)
                .executionToken(tokenValid)
                .executingStartedAt(LocalDateTime.now())
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        proposal = proposalRepository.save(proposal);

        // Luồng Zombie gọi với token cũ -> Bị từ chối (affected = 0)
        int zombieResult = proposalRepository.markExecutedWithFence(proposal.getId(), LocalDateTime.now(), tokenZombie);
        assertThat(zombieResult).isEqualTo(0);

        // Luồng Hợp lệ gọi với token khớp -> Thành công (affected = 1)
        int validResult = proposalRepository.markExecutedWithFence(proposal.getId(), LocalDateTime.now(), tokenValid);
        assertThat(validResult).isEqualTo(1);

        AdminActionProposal executedProposal = proposalRepository.findById(proposal.getId()).orElseThrow();
        assertThat(executedProposal.getStatus()).isEqualTo(ProposalStatus.EXECUTED);
        assertThat(executedProposal.getExecutedAt()).isNotNull();
    }

    @Test
    @DisplayName("CC-05: Double-tap Patch & Confirm - patchFrozenPayloadIfPending thất bại khi đã EXECUTING")
    void patchFrozenPayloadIfPending_FailsWhenExecuting() {
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.UPDATE_SONG)
                .frozenPayloadJson("{\"name\":\"Original\"}")
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        proposal = proposalRepository.save(proposal);

        // 1. Thao tác Patch khi PENDING -> Thành công
        int patchResult = proposalRepository.patchFrozenPayloadIfPending(proposal.getId(), "{\"name\":\"Patched\"}", "admin_minh");
        assertThat(patchResult).isEqualTo(1);

        // 2. Chuyển sang EXECUTING
        proposalRepository.markExecutingIfPending(proposal.getId(), "admin_minh", LocalDateTime.now(), UUID.randomUUID().toString());

        // 3. Thao tác Patch khi EXECUTING -> Bị chặn (affected = 0)
        int patchAfterConfirm = proposalRepository.patchFrozenPayloadIfPending(proposal.getId(), "{\"name\":\"Overwritten\"}", "admin_minh");
        assertThat(patchAfterConfirm).isEqualTo(0);
    }

    @Test
    @DisplayName("markStuckProposalsFailed: Phục hồi proposal EXECUTING quá 5 phút sang FAILED và gia hạn TTL")
    void markStuckProposalsFailed_RecoversAndExtendsTtl() {
        AdminActionProposal stuck = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.CREATE_SONG)
                .frozenPayloadJson("{\"name\":\"Stuck Song\"}")
                .status(ProposalStatus.EXECUTING)
                .executionToken(UUID.randomUUID().toString())
                .executingStartedAt(LocalDateTime.now().minusMinutes(6))
                .expiresAt(LocalDateTime.now().minusMinutes(1)) // Đã quá hạn
                .build();
        stuck = proposalRepository.save(stuck);

        LocalDateTime threshold = LocalDateTime.now().minusMinutes(5);
        LocalDateTime extendedTtl = LocalDateTime.now().plusMinutes(10);

        int recovered = proposalRepository.markStuckProposalsFailed(threshold, extendedTtl, "Timeout");
        assertThat(recovered).isEqualTo(1);

        AdminActionProposal updated = proposalRepository.findById(stuck.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(ProposalStatus.FAILED);
        assertThat(updated.getExpiresAt()).isAfter(LocalDateTime.now()); // Đã được gia hạn để thử lại
    }

    @Test
    @DisplayName("markCancelledForStaleData: Chuyển thẳng proposal sang CANCELLED khi gặp Stale Diff")
    void markCancelledForStaleData_CancelsProposal() {
        String token = UUID.randomUUID().toString();
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername("admin_minh")
                .actionType(ActionType.UPDATE_SONG)
                .frozenPayloadJson("{\"name\":\"Stale Song\"}")
                .status(ProposalStatus.EXECUTING)
                .executionToken(token)
                .executingStartedAt(LocalDateTime.now())
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();
        proposal = proposalRepository.save(proposal);

        int affected = proposalRepository.markCancelledForStaleData(proposal.getId(), "Dữ liệu bị thay đổi", token);
        assertThat(affected).isEqualTo(1);

        AdminActionProposal cancelled = proposalRepository.findById(proposal.getId()).orElseThrow();
        assertThat(cancelled.getStatus()).isEqualTo(ProposalStatus.CANCELLED);
    }
}
