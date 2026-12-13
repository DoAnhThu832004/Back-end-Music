package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.BatchExecutionResultDto;
import com.devteria.identityservice.dto.response.CatalogCleanupItemDto;
import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * "Duyệt tất cả" / "Hủy tất cả" một lô: mỗi đề xuất chạy độc lập qua cổng executeProposal.
 */
class AdminActionProposalBatchTest {

    private static final String ADMIN = "admin_minh";
    private static final String BATCH = "batch-1";

    private AdminActionProposalRepository proposalRepository;
    private ProposalTransactionHelper transactionHelper;
    private AdminActionProposalService service;

    @BeforeEach
    void setUp() {
        proposalRepository = mock(AdminActionProposalRepository.class);
        transactionHelper = mock(ProposalTransactionHelper.class);
        service = spy(new AdminActionProposalService(proposalRepository, transactionHelper,
                mock(CloudinaryStorageService.class), mock(FileSafetyValidator.class), mock(SongRepository.class),
                mock(GenreRepository.class), mock(ArtistRepository.class), mock(FavoriteRepository.class),
                mock(DisambiguationContextService.class), new ObjectMapper(), Clock.systemUTC()));
    }

    @Test
    @DisplayName("Một bài lỗi không làm hỏng cả lô; bài bị sửa tay sau khi quét được báo CANCELLED; bỏ qua CREATE_SONG và đề xuất đã xong")
    void executesEachProposalIndependently() {
        AdminActionProposal ok = proposal("p-ok", ActionType.UPDATE_SONG, ProposalStatus.PENDING, "{\"songId\":\"s-1\",\"name\":\"Bài Một\"}");
        AdminActionProposal stale = proposal("p-stale", ActionType.UPDATE_SONG, ProposalStatus.PENDING, "{\"songId\":\"s-2\",\"name\":\"Bài Hai\"}");
        AdminActionProposal delete = proposal("p-del", ActionType.DELETE_SONG, ProposalStatus.PENDING, "{\"songId\":\"s-3\",\"songTitle\":\"Bài Trùng\"}");
        AdminActionProposal create = proposal("p-create", ActionType.CREATE_SONG, ProposalStatus.PENDING, "{}");
        AdminActionProposal done = proposal("p-done", ActionType.UPDATE_SONG, ProposalStatus.EXECUTED, "{}");
        when(proposalRepository.findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(BATCH, ADMIN))
                .thenReturn(List.of(ok, stale, delete, create, done));
        doReturn("ok").when(service).executeProposal(eq("p-ok"), isNull(), isNull(), eq(ADMIN));
        doThrow(new AppException(ErrorCode.STALE_PROPOSAL_DATA)).when(service).executeProposal(eq("p-stale"), isNull(), isNull(), eq(ADMIN));
        doReturn("ok").when(service).executeProposal(eq("p-del"), isNull(), isNull(), eq(ADMIN));

        BatchExecutionResultDto result = service.executeBatch(BATCH, null, ADMIN);

        assertThat(result.getRequested()).isEqualTo(3);
        assertThat(result.getSucceeded()).isEqualTo(2);
        assertThat(result.getFailed()).isEqualTo(1);
        assertThat(result.getItems()).extracting(CatalogCleanupItemDto::getProposalId, CatalogCleanupItemDto::getStatus, CatalogCleanupItemDto::getSongName)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("p-ok", "EXECUTED", "Bài Một"),
                        org.assertj.core.groups.Tuple.tuple("p-stale", "CANCELLED", "Bài Hai"),
                        org.assertj.core.groups.Tuple.tuple("p-del", "EXECUTED", "Bài Trùng"));
        verify(service, never()).executeProposal(eq("p-create"), any(), any(), any());
        verify(service, never()).executeProposal(eq("p-done"), any(), any(), any());
    }

    @Test
    @DisplayName("Duyệt theo loại: chỉ chạy các đề xuất cùng actionType")
    void filtersByActionType() {
        AdminActionProposal update = proposal("p-up", ActionType.UPDATE_SONG, ProposalStatus.PENDING, "{}");
        AdminActionProposal delete = proposal("p-del", ActionType.DELETE_SONG, ProposalStatus.PENDING, "{}");
        when(proposalRepository.findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(BATCH, ADMIN)).thenReturn(List.of(update, delete));
        doReturn("ok").when(service).executeProposal(anyString(), isNull(), isNull(), eq(ADMIN));

        BatchExecutionResultDto result = service.executeBatch(BATCH, ActionType.DELETE_SONG, ADMIN);

        assertThat(result.getItems()).extracting(CatalogCleanupItemDto::getProposalId).containsExactly("p-del");
        verify(service, never()).executeProposal(eq("p-up"), any(), any(), any());
    }

    @Test
    @DisplayName("Lô của admin khác (hoặc không tồn tại) -> PROPOSAL_NOT_EXISTED")
    void rejectsForeignBatch() {
        when(proposalRepository.findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(BATCH, "admin_khac")).thenReturn(List.of());

        assertThatThrownBy(() -> service.executeBatch(BATCH, null, "admin_khac"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PROPOSAL_NOT_EXISTED);
    }

    @Test
    @DisplayName("Hủy tất cả: hủy từng đề xuất còn chờ qua helper (có ghi audit)")
    void cancelsWholeBatch() {
        AdminActionProposal a = proposal("p-a", ActionType.UPDATE_SONG, ProposalStatus.PENDING, "{}");
        AdminActionProposal b = proposal("p-b", ActionType.DELETE_SONG, ProposalStatus.PENDING, "{}");
        when(proposalRepository.findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(BATCH, ADMIN)).thenReturn(List.of(a, b));
        when(transactionHelper.markCancelledIfPending(anyString(), eq(ADMIN), anyString())).thenReturn(1);

        BatchExecutionResultDto result = service.cancelBatch(BATCH, null, ADMIN);

        assertThat(result.getSucceeded()).isEqualTo(2);
        verify(transactionHelper).markCancelledIfPending("p-a", ADMIN, "UPDATE_SONG");
        verify(transactionHelper).markCancelledIfPending("p-b", ADMIN, "DELETE_SONG");
    }

    private static AdminActionProposal proposal(String id, ActionType type, ProposalStatus status, String payload) {
        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername(ADMIN)
                .actionType(type)
                .status(status)
                .frozenPayloadJson(payload)
                .batchId(BATCH)
                .build();
        proposal.setId(id);
        return proposal;
    }
}
