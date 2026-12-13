package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.request.BatchUpdateGenrePayload;
import com.devteria.identityservice.dto.request.DisambiguateSelectRequest;
import com.devteria.identityservice.dto.request.PatchProposalRequest;
import com.devteria.identityservice.dto.request.SongCreationPayload;
import com.devteria.identityservice.dto.request.SongDeletePayload;
import com.devteria.identityservice.dto.request.SongUpdatePayload;
import com.devteria.identityservice.dto.response.AdminActionCardDto;
import com.devteria.identityservice.dto.response.BatchExecutionResultDto;
import com.devteria.identityservice.dto.response.CatalogCleanupItemDto;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import com.devteria.identityservice.enums.Status;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.repository.AdminActionProposalRepository;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.FavoriteRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AdminActionProposalService {

    private final AdminActionProposalRepository proposalRepository;
    private final ProposalTransactionHelper transactionHelper;
    private final CloudinaryStorageService cloudinaryStorageService;
    private final FileSafetyValidator fileSafetyValidator;
    private final SongRepository songRepository;
    private final GenreRepository genreRepository;
    private final ArtistRepository artistRepository;
    private final FavoriteRepository favoriteRepository;
    private final DisambiguationContextService disambiguationContextService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * Cổng thực thi hành động quản trị an toàn (3-Phase Execution):
     * 1. Khóa nguyên tử sang EXECUTING kèm UUID Fencing Token qua REQUIRES_NEW.
     * 2. Thực thi I/O Cloudinary ngoài transaction DB (tự động dọn dẹp file mồ côi nếu lỗi).
     * 3. Ghi DB nghiệp vụ, ghi audit log và markExecutedWithFence trong CÙNG 1 TRANSACTION DUY NHẤT.
     * 4. Bắt ngoại lệ và dọn dẹp file mồ côi nếu rollback xảy ra.
     */
    public Object executeProposal(String proposalId, MultipartFile audio, MultipartFile image, String currentAdmin) {
        log.info("[AI Admin Service] Bắt đầu thực thi proposal: ID='{}', Admin='{}'", proposalId, currentAdmin);

        String executionToken = UUID.randomUUID().toString();

        // BƯỚC 1: KHÓA NGUYÊN TỬ (Atomic Conditional Update)
        int updatedRows = transactionHelper.markExecutingIfPending(proposalId, currentAdmin, executionToken);

        if (updatedRows == 0) {
            handleFailedLockAttempt(proposalId, currentAdmin);
        }

        AdminActionProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new AppException(ErrorCode.PROPOSAL_NOT_EXISTED));

        CloudinaryStorageService.CloudinaryAsset audioAsset = null;
        CloudinaryStorageService.CloudinaryAsset imageAsset = null;

        try {
            Object executionResult = null;

            switch (proposal.getActionType()) {
                case CREATE_SONG -> {
                    if (audio == null || audio.isEmpty() || image == null || image.isEmpty()) {
                        throw new AppException(ErrorCode.MISSING_UPLOAD_FILES);
                    }
                    fileSafetyValidator.validateUploadFiles(audio, image);

                    SongCreationPayload payload = objectMapper.readValue(proposal.getFrozenPayloadJson(), SongCreationPayload.class);

                    try {
                        audioAsset = cloudinaryStorageService.uploadAudio(audio);
                        imageAsset = cloudinaryStorageService.uploadImage(image);
                    } catch (Exception ex) {
                        throw new AppException(ErrorCode.UPLOAD_FAILED);
                    }

                    Song savedSong = transactionHelper.executeAndCommitCreateSong(
                            payload,
                            audioAsset.secureUrl(),
                            imageAsset.secureUrl(),
                            currentAdmin,
                            proposalId,
                            executionToken
                    );
                    executionResult = SongService.toSongResponse(savedSong);
                }
                case UPDATE_SONG -> {
                    SongUpdatePayload payload = objectMapper.readValue(proposal.getFrozenPayloadJson(), SongUpdatePayload.class);
                    Song updatedSong = transactionHelper.executeAndCommitUpdateSong(
                            payload,
                            currentAdmin,
                            proposalId,
                            executionToken
                    );
                    executionResult = SongService.toSongResponse(updatedSong);
                }
                case DELETE_SONG -> {
                    SongDeletePayload payload = objectMapper.readValue(proposal.getFrozenPayloadJson(), SongDeletePayload.class);
                    transactionHelper.executeAndCommitSoftDeleteSong(
                            payload,
                            currentAdmin,
                            proposalId,
                            executionToken
                    );
                    executionResult = "Đã xóa mềm bài hát thành công";
                }
                case BATCH_UPDATE_GENRE -> {
                    BatchUpdateGenrePayload payload = objectMapper.readValue(proposal.getFrozenPayloadJson(), BatchUpdateGenrePayload.class);
                    int count = transactionHelper.executeAndCommitBatchUpdateGenre(
                            payload,
                            currentAdmin,
                            proposalId,
                            executionToken
                    );
                    executionResult = count;
                }
                case RESTORE_SONG -> {
                    executionResult = executeRestoreSong(proposal, currentAdmin, executionToken);
                }
            }

            log.info("[AI Admin Service] Thực thi thành công proposal ID='{}'", proposalId);
            return executionResult;

        } catch (AppException e) {
            safeDeleteCloudinary(audioAsset, imageAsset);
            String failureReason = truncateFailureReason(e.getMessage());
            if (e.getErrorCode() == ErrorCode.STALE_PROPOSAL_DATA) {
                transactionHelper.markCancelledForStaleData(
                        proposalId, failureReason, executionToken, currentAdmin, proposal.getActionType().name());
            } else {
                transactionHelper.markFailedAndExtendTtlWithFence(
                        proposalId, failureReason, LocalDateTime.now(clock).plusMinutes(10), executionToken, currentAdmin, proposal.getActionType().name());
            }
            throw e;
        } catch (Exception e) {
            log.error("[AI Admin Service] Lỗi không xác định khi thực thi proposal ID='{}': {}",
                    proposalId, e.getMessage(), e);
            safeDeleteCloudinary(audioAsset, imageAsset);
            String failureReason = truncateFailureReason(e.getMessage());
            transactionHelper.markFailedAndExtendTtlWithFence(
                    proposalId, failureReason, LocalDateTime.now(clock).plusMinutes(10), executionToken, currentAdmin, proposal.getActionType().name());
            throw new AppException(ErrorCode.ACTION_EXECUTION_FAILED);
        }
    }

    private String executeRestoreSong(AdminActionProposal proposal, String admin, String executionToken) {
        String songId = proposal.getFrozenPayloadJson().replaceAll("[\"{}]", "").trim();
        int restored = songRepository.restoreSongById(songId);
        if (restored == 0) {
            throw new AppException(ErrorCode.SONG_NOT_EXISTED);
        }
        int affected = proposalRepository.markExecutedWithFence(proposal.getId(), LocalDateTime.now(clock), executionToken);
        if (affected == 0) {
            throw new AppException(ErrorCode.PROPOSAL_EXECUTION_FENCE_VIOLATION);
        }
        return "Đã khôi phục bài hát từ thùng rác thành công";
    }

    /**
     * "Duyệt tất cả" một lô đề xuất (Catalog Steward). Mỗi đề xuất đi qua đúng cổng executeProposal
     * (khóa nguyên tử + fencing token + kiểm tra stale data + audit), và chạy ĐỘC LẬP:
     * một bài lỗi chỉ đánh dấu bài đó, các bài còn lại vẫn được thực thi.
     *
     * @param actionTypeFilter null = mọi loại; UPDATE_SONG / DELETE_SONG = chỉ duyệt các đề xuất cùng loại
     */
    public BatchExecutionResultDto executeBatch(String batchId, ActionType actionTypeFilter, String currentAdmin) {
        List<AdminActionProposal> targets = pendingInBatch(batchId, actionTypeFilter, currentAdmin);
        List<CatalogCleanupItemDto> results = new ArrayList<>();
        int succeeded = 0;
        for (AdminActionProposal proposal : targets) {
            CatalogCleanupItemDto.CatalogCleanupItemDtoBuilder item = batchItem(proposal);
            try {
                executeProposal(proposal.getId(), null, null, currentAdmin);
                item.status(ProposalStatus.EXECUTED.name());
                succeeded++;
            } catch (AppException e) {
                item.status(e.getErrorCode() == ErrorCode.STALE_PROPOSAL_DATA ? ProposalStatus.CANCELLED.name() : ProposalStatus.FAILED.name())
                        .failureReason(e.getErrorCode().getMessage());
            } catch (Exception e) {
                log.error("[AI Admin Service] Lỗi khi duyệt proposal '{}' trong lô '{}'", proposal.getId(), batchId, e);
                item.status(ProposalStatus.FAILED.name()).failureReason("Thực thi thất bại");
            }
            results.add(item.build());
        }
        log.info("[AI Admin Service] Admin '{}' duyệt lô '{}' (lọc={}): {}/{} thành công",
                currentAdmin, batchId, actionTypeFilter, succeeded, targets.size());
        return BatchExecutionResultDto.builder()
                .batchId(batchId)
                .requested(targets.size())
                .succeeded(succeeded)
                .failed(targets.size() - succeeded)
                .items(results)
                .build();
    }

    /** "Hủy tất cả" một lô (hoặc chỉ các đề xuất cùng loại trong lô). */
    public BatchExecutionResultDto cancelBatch(String batchId, ActionType actionTypeFilter, String currentAdmin) {
        List<AdminActionProposal> targets = pendingInBatch(batchId, actionTypeFilter, currentAdmin);
        List<CatalogCleanupItemDto> results = new ArrayList<>();
        int cancelled = 0;
        for (AdminActionProposal proposal : targets) {
            int affected = transactionHelper.markCancelledIfPending(proposal.getId(), currentAdmin, proposal.getActionType().name());
            cancelled += affected;
            results.add(batchItem(proposal)
                    .status(affected > 0 ? ProposalStatus.CANCELLED.name() : "SKIPPED")
                    .build());
        }
        return BatchExecutionResultDto.builder()
                .batchId(batchId)
                .requested(targets.size())
                .succeeded(cancelled)
                .failed(targets.size() - cancelled)
                .items(results)
                .build();
    }

    private List<AdminActionProposal> pendingInBatch(String batchId, ActionType actionTypeFilter, String currentAdmin) {
        List<AdminActionProposal> all = proposalRepository.findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(batchId, currentAdmin);
        if (all.isEmpty()) {
            // Không lộ việc lô có tồn tại với admin khác hay không
            throw new AppException(ErrorCode.PROPOSAL_NOT_EXISTED);
        }
        return all.stream()
                .filter(p -> p.getStatus() == ProposalStatus.PENDING || p.getStatus() == ProposalStatus.FAILED)
                // Thêm bài mới cần file upload, không thể duyệt hàng loạt
                .filter(p -> p.getActionType() != ActionType.CREATE_SONG)
                .filter(p -> actionTypeFilter == null || p.getActionType() == actionTypeFilter)
                .toList();
    }

    private CatalogCleanupItemDto.CatalogCleanupItemDtoBuilder batchItem(AdminActionProposal proposal) {
        String songId = null;
        String songName = null;
        try {
            var node = objectMapper.readTree(proposal.getFrozenPayloadJson());
            songId = node.path("songId").asText(null);
            songName = node.hasNonNull("name") ? node.get("name").asText() : node.path("songTitle").asText(null);
        } catch (Exception ignored) {
            // Payload hỏng không chặn việc trả kết quả cho các bài khác
        }
        return CatalogCleanupItemDto.builder()
                .proposalId(proposal.getId())
                .actionType(proposal.getActionType().name())
                .songId(songId)
                .songName(songName);
    }

    public void cancelProposal(String proposalId, String currentAdmin) {
        AdminActionProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new AppException(ErrorCode.PROPOSAL_NOT_EXISTED));

        if (!proposal.getAdminUsername().equals(currentAdmin)) {
            throw new AppException(ErrorCode.PROPOSAL_NOT_EXISTED);
        }

        if (proposal.getStatus() != ProposalStatus.PENDING) {
            throw new AppException(ErrorCode.PROPOSAL_INVALID_STATUS);
        }

        transactionHelper.markCancelledIfPending(proposalId, currentAdmin, proposal.getActionType().name());
    }

    public AdminActionCardDto patchPendingProposal(String proposalId, PatchProposalRequest patchRequest, String currentAdmin) {
        AdminActionProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new AppException(ErrorCode.PROPOSAL_NOT_EXISTED));

        if (!proposal.getAdminUsername().equals(currentAdmin)) {
            throw new AppException(ErrorCode.PROPOSAL_NOT_EXISTED);
        }

        if (proposal.getStatus() != ProposalStatus.PENDING) {
            throw new AppException(ErrorCode.PROPOSAL_INVALID_STATUS);
        }

        if (proposal.getExpiresAt().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.PROPOSAL_EXPIRED);
        }

        try {
            if (proposal.getActionType() == ActionType.CREATE_SONG) {
                SongCreationPayload payload = objectMapper.readValue(proposal.getFrozenPayloadJson(), SongCreationPayload.class);
                if (patchRequest.getName() != null && !patchRequest.getName().isBlank()) {
                    payload.setName(patchRequest.getName().trim());
                }
                if (patchRequest.getDescription() != null) {
                    payload.setDescription(patchRequest.getDescription().trim());
                }
                if (patchRequest.getGenreId() != null && !patchRequest.getGenreId().isBlank()) {
                    genreRepository.findById(patchRequest.getGenreId())
                            .orElseThrow(() -> new AppException(ErrorCode.GENRE_NOT_EXISTED));
                    payload.setGenreId(patchRequest.getGenreId());
                }
                if (patchRequest.getArtistIds() != null && !patchRequest.getArtistIds().isEmpty()) {
                    List<Artist> artists = artistRepository.findAllById(patchRequest.getArtistIds());
                    if (artists.isEmpty()) {
                        throw new AppException(ErrorCode.ARTIST_NOT_EXISTED);
                    }
                    payload.setArtistIds(patchRequest.getArtistIds());
                }
                if (patchRequest.getReleasedDate() != null) {
                    payload.setReleasedDate(patchRequest.getReleasedDate());
                }

                String updatedJson = objectMapper.writeValueAsString(payload);
                int updatedRows = transactionHelper.patchFrozenPayloadIfPending(proposalId, updatedJson, currentAdmin);
                if (updatedRows == 0) {
                    throw new AppException(ErrorCode.PROPOSAL_INVALID_STATUS);
                }

                Genre genre = genreRepository.findById(payload.getGenreId()).orElse(null);
                List<Artist> artists = artistRepository.findAllById(payload.getArtistIds());

                return AdminActionCardDto.builder()
                        .proposalId(proposal.getId())
                        .actionType(ActionType.CREATE_SONG.name())
                        .status(ProposalStatus.PENDING.name())
                        .title("Đề xuất Thêm Bài Hát Mới (Đã chỉnh sửa)")
                        .summary(String.format("Thêm bài hát '%s'. Vui lòng chọn file nhạc và ảnh bìa để lưu.", payload.getName()))
                        .requiresUpload(true)
                        .songName(payload.getName())
                        .artistNames(artists.stream().map(Artist::getName).toList())
                        .genreNames(genre != null ? List.of(genre.getName()) : List.of())
                        .expiresAt(proposal.getExpiresAt())
                        .build();

            } else if (proposal.getActionType() == ActionType.UPDATE_SONG) {
                SongUpdatePayload payload = objectMapper.readValue(proposal.getFrozenPayloadJson(), SongUpdatePayload.class);
                if (patchRequest.getName() != null && !patchRequest.getName().isBlank()) {
                    payload.setName(patchRequest.getName().trim());
                }
                if (patchRequest.getDescription() != null) {
                    payload.setDescription(patchRequest.getDescription().trim());
                }
                if (patchRequest.getGenreId() != null && !patchRequest.getGenreId().isBlank()) {
                    genreRepository.findById(patchRequest.getGenreId())
                            .orElseThrow(() -> new AppException(ErrorCode.GENRE_NOT_EXISTED));
                    payload.setGenreId(patchRequest.getGenreId());
                }
                if (patchRequest.getArtistIds() != null && !patchRequest.getArtistIds().isEmpty()) {
                    List<Artist> artists = artistRepository.findAllById(patchRequest.getArtistIds());
                    if (artists.isEmpty()) {
                        throw new AppException(ErrorCode.ARTIST_NOT_EXISTED);
                    }
                    payload.setArtistIds(patchRequest.getArtistIds());
                }
                if (patchRequest.getStatus() != null && !patchRequest.getStatus().isBlank()) {
                    try {
                        Status.valueOf(patchRequest.getStatus().toUpperCase());
                    } catch (IllegalArgumentException e) {
                        throw new AppException(ErrorCode.INVALID_STATUS);
                    }
                    payload.setStatus(patchRequest.getStatus());
                }

                String updatedJson = objectMapper.writeValueAsString(payload);
                int updatedRows = transactionHelper.patchFrozenPayloadIfPending(proposalId, updatedJson, currentAdmin);
                if (updatedRows == 0) {
                    throw new AppException(ErrorCode.PROPOSAL_INVALID_STATUS);
                }

                return AdminActionCardDto.builder()
                        .proposalId(proposal.getId())
                        .actionType(ActionType.UPDATE_SONG.name())
                        .status(ProposalStatus.PENDING.name())
                        .title("Đề xuất Cập Nhật Bài Hát (Đã chỉnh sửa)")
                        .summary(String.format("Cập nhật bài hát '%s' (ID: %s).", payload.getName(), payload.getSongId()))
                        .requiresUpload(false)
                        .songId(payload.getSongId())
                        .songName(payload.getName())
                        .expiresAt(proposal.getExpiresAt())
                        .build();
            } else {
                throw new AppException(ErrorCode.PROPOSAL_INVALID_STATUS);
            }
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            log.error("[AI Admin Service] Lỗi khi patch proposal ID='{}': {}", proposalId, e.getMessage(), e);
            throw new AppException(ErrorCode.UNCATEGORIZED_EXCEPTION);
        }
    }

    public AdminActionCardDto createProposalFromSelectedSong(DisambiguateSelectRequest request, String currentAdmin) {
        // Anti-Spoofing Guardrail: Nếu có disambiguationId, kiểm tra context và candidateIds
        if (request.getDisambiguationId() != null && !request.getDisambiguationId().isBlank()) {
            DisambiguationContextService.DisambiguationContext context =
                    disambiguationContextService.getContext(request.getDisambiguationId());
            if (context != null) {
                if (context.candidateIds() != null && !context.candidateIds().contains(request.getSelectedSongId())) {
                    log.warn("[Anti-Spoofing] Admin '{}' cố gắng chọn songId='{}' không nằm trong candidateIds của context '{}'",
                            currentAdmin, request.getSelectedSongId(), request.getDisambiguationId());
                    throw new AppException(ErrorCode.INVALID_DISAMBIGUATION_CHOICE);
                }
                disambiguationContextService.removeContext(request.getDisambiguationId());
            }
        }

        Song song = songRepository.findById(request.getSelectedSongId())
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));

        try {
            if (request.getIntentAction() == ActionType.DELETE_SONG) {
                String reason = request.getReason() != null && !request.getReason().isBlank()
                        ? request.getReason()
                        : "Admin yêu cầu xóa sau khi chọn từ danh sách phân giải";
                SongDeletePayload payload = SongDeletePayload.builder()
                        .songId(song.getId())
                        .songTitle(song.getName())
                        .reason(reason)
                        .build();

                AdminActionProposal proposal = AdminActionProposal.builder()
                        .adminUsername(currentAdmin)
                        .actionType(ActionType.DELETE_SONG)
                        .frozenPayloadJson(objectMapper.writeValueAsString(payload))
                        .status(ProposalStatus.PENDING)
                        .expiresAt(LocalDateTime.now(clock).plusMinutes(10))
                        .build();

                AdminActionProposal saved = proposalRepository.save(proposal);
                int favCount = favoriteRepository.findAllBySong(song).size();

                return AdminActionCardDto.builder()
                        .proposalId(saved.getId())
                        .actionType(ActionType.DELETE_SONG.name())
                        .status(ProposalStatus.PENDING.name())
                        .title("Cảnh Báo Xóa Mềm Bài Hát")
                        .summary(String.format("Xóa bài hát '%s' (Lượt nghe: %d, Yêu thích: %d).",
                                song.getName(), song.getPlayCount() != null ? song.getPlayCount() : 0, favCount))
                        .requiresUpload(false)
                        .songId(song.getId())
                        .songName(song.getName())
                        .playCount(song.getPlayCount())
                        .favoriteCount(favCount)
                        .expiresAt(saved.getExpiresAt())
                        .build();

            } else { // UPDATE_SONG
                Map<String, Object> updates = request.getTargetUpdates() != null ? request.getTargetUpdates() : Map.of();
                String newName = (String) updates.getOrDefault("name", song.getName());
                String newDesc = (String) updates.getOrDefault("description", song.getDescription());
                String newStatus = (String) updates.getOrDefault("status", song.getStatus() != null ? song.getStatus().name() : null);

                SongUpdatePayload payload = SongUpdatePayload.builder()
                        .songId(song.getId())
                        .name(newName)
                        .description(newDesc)
                        .status(newStatus)
                        .originalContentHash(ProposalTransactionHelper.computeContentHash(song))
                        .build();

                AdminActionProposal proposal = AdminActionProposal.builder()
                        .adminUsername(currentAdmin)
                        .actionType(ActionType.UPDATE_SONG)
                        .frozenPayloadJson(objectMapper.writeValueAsString(payload))
                        .status(ProposalStatus.PENDING)
                        .expiresAt(LocalDateTime.now(clock).plusMinutes(10))
                        .build();

                AdminActionProposal saved = proposalRepository.save(proposal);

                return AdminActionCardDto.builder()
                        .proposalId(saved.getId())
                        .actionType(ActionType.UPDATE_SONG.name())
                        .status(ProposalStatus.PENDING.name())
                        .title("Đề xuất Cập Nhật Bài Hát")
                        .summary(String.format("Cập nhật bài hát '%s' (ID: %s).", song.getName(), song.getId()))
                        .requiresUpload(false)
                        .songId(song.getId())
                        .songName(song.getName())
                        .playCount(song.getPlayCount())
                        .expiresAt(saved.getExpiresAt())
                        .build();
            }
        } catch (AppException e) {
            throw e;
        } catch (Exception e) {
            log.error("[AI Admin Service] Lỗi khi tạo proposal từ bài hát chọn ID='{}': {}", request.getSelectedSongId(), e.getMessage(), e);
            throw new AppException(ErrorCode.UNCATEGORIZED_EXCEPTION);
        }
    }

    private void safeDeleteCloudinary(CloudinaryStorageService.CloudinaryAsset audioAsset, CloudinaryStorageService.CloudinaryAsset imageAsset) {
        if (audioAsset != null && audioAsset.publicId() != null) {
            try {
                log.info("[AI Admin Service] Dọn dẹp file audio Cloudinary mồ côi: {}", audioAsset.publicId());
                cloudinaryStorageService.deleteByPublicId(audioAsset.publicId(), "video");
            } catch (Exception ex) {
                log.warn("[AI Admin Service] Không thể xóa audio Cloudinary mồ côi '{}': {}", audioAsset.publicId(), ex.getMessage());
            }
        }
        if (imageAsset != null && imageAsset.publicId() != null) {
            try {
                log.info("[AI Admin Service] Dọn dẹp file ảnh Cloudinary mồ côi: {}", imageAsset.publicId());
                cloudinaryStorageService.deleteByPublicId(imageAsset.publicId(), "image");
            } catch (Exception ex) {
                log.warn("[AI Admin Service] Không thể xóa ảnh Cloudinary mồ côi '{}': {}", imageAsset.publicId(), ex.getMessage());
            }
        }
    }

    private String truncateFailureReason(String reason) {
        if (reason == null) return "Thực thi thất bại";
        return reason.length() > 250 ? reason.substring(0, 247) + "..." : reason;
    }

    private void handleFailedLockAttempt(String proposalId, String currentAdmin) {
        AdminActionProposal existing = proposalRepository.findById(proposalId).orElse(null);

        if (existing == null || !existing.getAdminUsername().equals(currentAdmin)) {
            throw new AppException(ErrorCode.PROPOSAL_NOT_EXISTED);
        }

        if (existing.getExpiresAt().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.PROPOSAL_EXPIRED);
        }

        if (existing.getStatus() == ProposalStatus.EXECUTING) {
            throw new AppException(ErrorCode.PROPOSAL_LOCKED);
        }

        if (existing.getStatus() == ProposalStatus.EXECUTED) {
            throw new AppException(ErrorCode.PROPOSAL_ALREADY_EXECUTED);
        }

        throw new AppException(ErrorCode.PROPOSAL_INVALID_STATUS);
    }
}
