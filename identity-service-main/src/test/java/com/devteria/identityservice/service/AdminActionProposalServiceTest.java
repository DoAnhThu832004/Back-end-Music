package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.request.SongCreationPayload;
import com.devteria.identityservice.dto.request.SongUpdatePayload;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.repository.AdminActionProposalRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminActionProposalServiceTest {

    @Mock
    private AdminActionProposalRepository proposalRepository;

    @Mock
    private ProposalTransactionHelper transactionHelper;

    @Mock
    private CloudinaryStorageService cloudinaryStorageService;

    @Mock
    private FileSafetyValidator fileSafetyValidator;

    @Mock
    private SongRepository songRepository;

    @Mock
    private DisambiguationContextService disambiguationContextService;

    @Mock
    private ObjectMapper objectMapper;

    @Spy
    private Clock clock = Clock.systemDefaultZone();

    @InjectMocks
    private AdminActionProposalService proposalService;

    private AdminActionProposal sampleProposal;
    private MockMultipartFile mockAudio;
    private MockMultipartFile mockImage;

    @BeforeEach
    void setUp() {
        sampleProposal = AdminActionProposal.builder()
                .id("prop-123")
                .adminUsername("admin_minh")
                .actionType(ActionType.CREATE_SONG)
                .frozenPayloadJson("{\"name\":\"Bài Hát Thử Nghiệm\"}")
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        mockAudio = new MockMultipartFile("audio", "test.mp3", "audio/mpeg", new byte[]{0x49, 0x44, 0x33, 0x00});
        mockImage = new MockMultipartFile("image", "cover.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00});
    }

    @Test
    @DisplayName("Thực thi CREATE_SONG thành công: upload 2 file, ghi Song và markExecutedWithFence trong 1 transaction")
    void executeProposal_CreateSong_Success() throws Exception {
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_minh"), anyString())).thenReturn(1);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal));

        SongCreationPayload payload = SongCreationPayload.builder()
                .name("Bài Hát Thử Nghiệm")
                .artistId("artist-1")
                .genreId("genre-1")
                .build();
        when(objectMapper.readValue(anyString(), eq(SongCreationPayload.class))).thenReturn(payload);

        CloudinaryStorageService.CloudinaryAsset audioAsset = new CloudinaryStorageService.CloudinaryAsset("audio_pub_1", "https://cloud.com/audio.mp3");
        CloudinaryStorageService.CloudinaryAsset imageAsset = new CloudinaryStorageService.CloudinaryAsset("image_pub_1", "https://cloud.com/image.jpg");

        when(cloudinaryStorageService.uploadAudio(any())).thenReturn(audioAsset);
        when(cloudinaryStorageService.uploadImage(any())).thenReturn(imageAsset);

        Song mockSong = new Song();
        mockSong.setId("song-1");
        mockSong.setName("Bài Hát Thử Nghiệm");
        when(transactionHelper.executeAndCommitCreateSong(any(), anyString(), anyString(), eq("admin_minh"), eq("prop-123"), anyString()))
                .thenReturn(mockSong);

        Object result = proposalService.executeProposal("prop-123", mockAudio, mockImage, "admin_minh");

        assertThat(result).isInstanceOf(SongResponse.class);
        verify(transactionHelper).executeAndCommitCreateSong(any(), anyString(), anyString(), eq("admin_minh"), eq("prop-123"), anyString());
        verify(cloudinaryStorageService, never()).deleteByPublicId(anyString(), anyString());
    }

    @Test
    @DisplayName("Dọn dẹp file mồ côi: Khi upload ảnh bị lỗi, file audio đã upload phải tự động bị xóa khỏi Cloudinary")
    void executeProposal_ImageUploadFails_CleansOrphanAudioFile() throws Exception {
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_minh"), anyString())).thenReturn(1);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal));

        SongCreationPayload payload = SongCreationPayload.builder().name("Test").build();
        when(objectMapper.readValue(anyString(), eq(SongCreationPayload.class))).thenReturn(payload);

        CloudinaryStorageService.CloudinaryAsset audioAsset = new CloudinaryStorageService.CloudinaryAsset("orphan_audio_123", "https://cloud.com/audio.mp3");
        when(cloudinaryStorageService.uploadAudio(any())).thenReturn(audioAsset);
        when(cloudinaryStorageService.uploadImage(any())).thenThrow(new IOException("Cloudinary timeout"));

        assertThatThrownBy(() -> proposalService.executeProposal("prop-123", mockAudio, mockImage, "admin_minh"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.UPLOAD_FAILED);

        // Kiểm tra xóa file audio mồ côi
        verify(cloudinaryStorageService).deleteByPublicId("orphan_audio_123", "video");
        // Kiểm tra cập nhật trạng thái FAILED kèm gia hạn TTL có fencing token
        verify(transactionHelper).markFailedAndExtendTtlWithFence(eq("prop-123"), anyString(), any(), anyString(), eq("admin_minh"), eq("CREATE_SONG"));
    }

    @Test
    @DisplayName("CC-03: Khi gặp STALE_PROPOSAL_DATA, proposal bị chuyển thẳng sang CANCELLED (không gia hạn retry)")
    void executeProposal_StaleProposalData_CancelsProposalPermanently() throws Exception {
        sampleProposal.setActionType(ActionType.UPDATE_SONG);
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_minh"), anyString())).thenReturn(1);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal));

        SongUpdatePayload payload = SongUpdatePayload.builder().songId("song-1").name("Name").build();
        when(objectMapper.readValue(anyString(), eq(SongUpdatePayload.class))).thenReturn(payload);

        when(transactionHelper.executeAndCommitUpdateSong(any(), eq("admin_minh"), eq("prop-123"), anyString()))
                .thenThrow(new AppException(ErrorCode.STALE_PROPOSAL_DATA));

        assertThatThrownBy(() -> proposalService.executeProposal("prop-123", null, null, "admin_minh"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.STALE_PROPOSAL_DATA);

        verify(transactionHelper).markCancelledForStaleData(eq("prop-123"), anyString(), anyString(), eq("admin_minh"), eq("UPDATE_SONG"));
        verify(transactionHelper, never()).markFailedAndExtendTtlWithFence(anyString(), anyString(), any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Thiếu file upload: Khi thiếu file audio hoặc image, ném MISSING_UPLOAD_FILES (4006)")
    void executeProposal_MissingUploadFiles_ThrowsMissingUploadFiles() {
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_minh"), anyString())).thenReturn(1);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal));

        assertThatThrownBy(() -> proposalService.executeProposal("prop-123", null, mockImage, "admin_minh"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.MISSING_UPLOAD_FILES);
    }

    @Test
    @DisplayName("Chặn Double-Tap: Khi markExecutingIfPending trả về 0 do đang chạy, ném PROPOSAL_LOCKED")
    void executeProposal_DoubleTap_ThrowsProposalLocked() {
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_minh"), anyString())).thenReturn(0);

        sampleProposal.setStatus(ProposalStatus.EXECUTING);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal));

        assertThatThrownBy(() -> proposalService.executeProposal("prop-123", mockAudio, mockImage, "admin_minh"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PROPOSAL_LOCKED);

        verify(transactionHelper, never()).executeAndCommitCreateSong(any(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Chặn Admin khác: Khi adminUsername không khớp, trả về 404 PROPOSAL_NOT_EXISTED")
    void executeProposal_DifferentAdmin_ThrowsNotFound() {
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_hacker"), anyString())).thenReturn(0);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal)); // sampleProposal của admin_minh

        assertThatThrownBy(() -> proposalService.executeProposal("prop-123", mockAudio, mockImage, "admin_hacker"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PROPOSAL_NOT_EXISTED);
    }

    @Test
    @DisplayName("Hết hạn: Khi proposal đã quá hạn 10 phút, ném PROPOSAL_EXPIRED")
    void executeProposal_Expired_ThrowsProposalExpired() {
        sampleProposal.setExpiresAt(LocalDateTime.now().minusMinutes(1)); // Đã hết hạn
        when(transactionHelper.markExecutingIfPending(eq("prop-123"), eq("admin_minh"), anyString())).thenReturn(0);
        when(proposalRepository.findById("prop-123")).thenReturn(Optional.of(sampleProposal));

        assertThatThrownBy(() -> proposalService.executeProposal("prop-123", mockAudio, mockImage, "admin_minh"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PROPOSAL_EXPIRED);
    }
}
