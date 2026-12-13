package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.request.SongDeletePayload;
import com.devteria.identityservice.dto.request.SongUpdatePayload;
import com.devteria.identityservice.dto.response.AdminActionCardDto;
import com.devteria.identityservice.dto.response.CatalogCleanupItemDto;
import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import com.devteria.identityservice.repository.AdminActionProposalRepository;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Catalog Steward: agent dọn kho nhạc. Quét các lỗi dữ liệu rồi gom thành MỘT lô đề xuất để Admin duyệt một lần.
 * Agent KHÔNG tự sửa dữ liệu: mọi thay đổi vẫn đi qua AdminActionProposal (fencing token, chống stale data, audit log).
 *
 * Các loại lỗi:
 * - MISSING_METADATA: thiếu thể loại / mô tả -> UPDATE_SONG, nội dung do Gemini gợi ý trong MỘT lần gọi cho cả lô.
 * - DUPLICATE: cùng tên chuẩn hóa + cùng bộ nghệ sĩ -> DELETE_SONG (xóa mềm) các bản ít lượt nghe hơn, giữ bản nghe nhiều nhất.
 * - Tên nghệ sĩ viết lệch ("Sơn Tùng M-TP" / "Sơn Tùng MTP"): chỉ cảnh báo, vì gộp nghệ sĩ chưa có action an toàn.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CatalogStewardService {

    public static final String CARD_ACTION_TYPE = "CATALOG_CLEANUP_BATCH";
    public static final String ISSUE_MISSING_METADATA = "MISSING_METADATA";
    public static final String ISSUE_DUPLICATE = "DUPLICATE";

    static final int DEFAULT_LIMIT = 10;
    static final int MAX_LIMIT = AiSongEnrichmentService.MAX_BATCH_SIZE;
    /** Lô dọn kho thường được duyệt sau, nên sống lâu hơn đề xuất chat thường (10 phút). */
    static final long BATCH_TTL_HOURS = 24;
    private static final int MAX_DUPLICATE_GROUPS = 20;
    private static final int MAX_WARNINGS = 10;

    private final SongRepository songRepository;
    private final ArtistRepository artistRepository;
    private final AdminActionProposalRepository proposalRepository;
    private final ProposalTransactionHelper transactionHelper;
    private final AiSongEnrichmentService enrichmentService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * Quét kho nhạc và tạo một lô đề xuất. Lô cũ còn chờ duyệt của Admin này bị hủy trước,
     * để một bài không có hai đề xuất song song.
     *
     * @param limit số bài thiếu metadata tối đa xử lý trong lô (1..15, mỗi lô là một lần gọi Gemini)
     */
    @Transactional
    public AdminActionCardDto scan(String admin, Integer limit) {
        int effectiveLimit = Math.min(Math.max(limit == null ? DEFAULT_LIMIT : limit, 1), MAX_LIMIT);
        int cancelled = cancelStalePendingBatches(admin);

        String batchId = UUID.randomUUID().toString();
        LocalDateTime expiresAt = LocalDateTime.now(clock).plusHours(BATCH_TTL_HOURS);
        List<CatalogCleanupItemDto> items = new ArrayList<>();

        // 1. Trùng bài: quyết định bằng luật (không cần LLM)
        Set<String> songsProposedForDeletion = new HashSet<>();
        for (Song duplicate : findDuplicatesToRemove()) {
            items.add(proposeDelete(duplicate, admin, batchId, expiresAt));
            songsProposedForDeletion.add(duplicate.getId());
        }

        // 2. Thiếu metadata: một lần gọi Gemini cho cả lô
        List<Song> needMetadata = songRepository.findSongsNeedingMetadata(PageRequest.of(0, effectiveLimit + songsProposedForDeletion.size()))
                .stream()
                .filter(s -> !songsProposedForDeletion.contains(s.getId()))
                .limit(effectiveLimit)
                .toList();
        int aiMissed = 0;
        if (!needMetadata.isEmpty()) {
            List<Song> detailed = songRepository.findWithDetailsByIdIn(needMetadata.stream().map(Song::getId).toList());
            Map<String, AiSongEnrichmentService.SongMetadataSuggestion> suggestions = enrichmentService.suggestMetadataBatch(detailed);
            for (Song song : detailed) {
                Optional<CatalogCleanupItemDto> item = proposeMetadataUpdate(song, suggestions.get(song.getId()), admin, batchId, expiresAt);
                if (item.isPresent()) {
                    items.add(item.get());
                } else {
                    aiMissed++;
                }
            }
        }

        List<String> warnings = new ArrayList<>(findArtistNameVariants());
        if (aiMissed > 0) {
            warnings.add(String.format("%d bài thiếu dữ liệu nhưng AI chưa đưa ra gợi ý đủ tin cậy, cần sửa tay.", aiMissed));
        }
        if (cancelled > 0) {
            warnings.add(String.format("Đã hủy %d đề xuất còn chờ duyệt của lần quét trước.", cancelled));
        }

        long updates = items.stream().filter(i -> ActionType.UPDATE_SONG.name().equals(i.getActionType())).count();
        long deletes = items.size() - updates;
        String summary = items.isEmpty()
                ? "Không tìm thấy lỗi dữ liệu nào cần sửa trong lần quét này."
                : String.format("Tìm thấy %d việc cần làm: %d bài cần bổ sung thể loại/mô tả, %d bài trùng cần xóa mềm. "
                        + "Bạn có thể duyệt tất cả, duyệt theo từng loại hoặc hủy.", items.size(), updates, deletes);
        log.info("[Catalog Steward] Admin '{}' quét kho: lô={}, cập nhật={}, xóa trùng={}, cảnh báo={}",
                admin, batchId, updates, deletes, warnings.size());

        return AdminActionCardDto.builder()
                .actionType(CARD_ACTION_TYPE)
                .status(items.isEmpty() ? "EMPTY" : ProposalStatus.PENDING.name())
                .title("Dọn dẹp kho nhạc")
                .summary(summary)
                .batchId(items.isEmpty() ? null : batchId)
                .batchItems(items)
                .warnings(warnings)
                .expiresAt(items.isEmpty() ? null : expiresAt)
                .build();
    }

    // ---------------- Trùng bài ----------------

    /**
     * Nhóm theo tên chuẩn hóa, rồi tách tiếp theo bộ nghệ sĩ (cùng tên khác ca sĩ là bản cover, KHÔNG phải trùng).
     * Trong mỗi nhóm giữ bài có lượt nghe cao nhất (hòa thì giữ bài tạo trước), đề xuất xóa mềm phần còn lại.
     */
    List<Song> findDuplicatesToRemove() {
        List<Song> toRemove = new ArrayList<>();
        for (String nameKey : songRepository.findDuplicateNameKeys(PageRequest.of(0, MAX_DUPLICATE_GROUPS))) {
            List<Song> sameName = songRepository.findByNameNormalizedAndDeletedAtIsNull(nameKey);
            Map<String, List<Song>> byArtists = sameName.stream()
                    .collect(Collectors.groupingBy(CatalogStewardService::artistKey, LinkedHashMap::new, Collectors.toList()));
            for (List<Song> group : byArtists.values()) {
                if (group.size() < 2) {
                    continue;
                }
                Song keep = group.stream()
                        .max(Comparator.comparingLong((Song s) -> s.getPlayCount() == null ? 0L : s.getPlayCount())
                                .thenComparing(s -> s.getCreatedAt() == null ? LocalDateTime.MAX : s.getCreatedAt(),
                                        Comparator.reverseOrder()))
                        .orElseThrow();
                group.stream().filter(s -> !s.getId().equals(keep.getId())).forEach(toRemove::add);
            }
        }
        return toRemove;
    }

    private static String artistKey(Song song) {
        if (song.getArtists() == null || song.getArtists().isEmpty()) {
            return "";
        }
        return song.getArtists().stream().map(Artist::getId).sorted().collect(Collectors.joining(","));
    }

    private CatalogCleanupItemDto proposeDelete(Song song, String admin, String batchId, LocalDateTime expiresAt) {
        SongDeletePayload payload = SongDeletePayload.builder()
                .songId(song.getId())
                .songTitle(song.getName())
                .reason("Catalog Steward: bài trùng tên và nghệ sĩ với một bài khác có nhiều lượt nghe hơn")
                .build();
        AdminActionProposal saved = saveProposal(ActionType.DELETE_SONG, payload, admin, batchId, expiresAt);
        return CatalogCleanupItemDto.builder()
                .proposalId(saved.getId())
                .actionType(ActionType.DELETE_SONG.name())
                .issue(ISSUE_DUPLICATE)
                .songId(song.getId())
                .songName(song.getName())
                .change(String.format("Xóa mềm bản trùng (%d lượt nghe), giữ bản nghe nhiều hơn",
                        song.getPlayCount() == null ? 0 : song.getPlayCount()))
                .status(ProposalStatus.PENDING.name())
                .build();
    }

    // ---------------- Thiếu metadata ----------------

    private Optional<CatalogCleanupItemDto> proposeMetadataUpdate(Song song, AiSongEnrichmentService.SongMetadataSuggestion suggestion,
                                                                  String admin, String batchId, LocalDateTime expiresAt) {
        if (suggestion == null) {
            return Optional.empty();
        }
        boolean missingGenre = song.getGenres() == null || song.getGenres().isEmpty();
        boolean missingDescription = song.getDescription() == null || song.getDescription().isBlank();

        // Chỉ điền vào chỗ trống, không ghi đè dữ liệu Admin đã nhập
        Genre newGenre = missingGenre && !suggestion.genres().isEmpty() ? suggestion.genres().get(0) : null;
        String newDescription = missingDescription && suggestion.shortDescription() != null && !suggestion.shortDescription().isBlank()
                ? suggestion.shortDescription()
                : null;
        if (newGenre == null && newDescription == null) {
            return Optional.empty();
        }

        SongUpdatePayload payload = SongUpdatePayload.builder()
                .songId(song.getId())
                .name(song.getName())
                .description(newDescription != null ? newDescription : song.getDescription())
                .genreId(newGenre != null ? newGenre.getId() : null)
                .status(song.getStatus() != null ? song.getStatus().name() : null)
                // Bài bị sửa tay sau khi quét -> hash lệch -> đề xuất tự hủy thay vì ghi đè
                .originalContentHash(ProposalTransactionHelper.computeContentHash(song))
                .build();
        AdminActionProposal saved = saveProposal(ActionType.UPDATE_SONG, payload, admin, batchId, expiresAt);

        List<String> changes = new ArrayList<>();
        if (newGenre != null) {
            changes.add("Thêm thể loại: " + newGenre.getName());
        }
        if (newDescription != null) {
            changes.add("Thêm mô tả: \"" + abbreviate(newDescription, 90) + "\"");
        }
        return Optional.of(CatalogCleanupItemDto.builder()
                .proposalId(saved.getId())
                .actionType(ActionType.UPDATE_SONG.name())
                .issue(ISSUE_MISSING_METADATA)
                .songId(song.getId())
                .songName(song.getName())
                .change(String.join("; ", changes))
                .status(ProposalStatus.PENDING.name())
                .build());
    }

    // ---------------- Nghệ sĩ viết lệch ----------------

    List<String> findArtistNameVariants() {
        Map<String, List<String>> byKey = new LinkedHashMap<>();
        for (Artist artist : artistRepository.findAll()) {
            String key = AiSongEnrichmentService.compactKey(artist.getName());
            if (!key.isEmpty()) {
                byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(artist.getName());
            }
        }
        return byKey.values().stream()
                .filter(names -> names.size() > 1)
                .limit(MAX_WARNINGS)
                .map(names -> "Nghệ sĩ có thể bị trùng do viết khác nhau: " + String.join(" / ", names))
                .toList();
    }

    // ---------------- Hỗ trợ ----------------

    private int cancelStalePendingBatches(String admin) {
        int cancelled = 0;
        for (AdminActionProposal old : proposalRepository.findAllByAdminUsernameAndStatusAndBatchIdIsNotNull(admin, ProposalStatus.PENDING)) {
            cancelled += transactionHelper.markCancelledIfPending(old.getId(), admin, old.getActionType().name());
        }
        return cancelled;
    }

    private AdminActionProposal saveProposal(ActionType type, Object payload, String admin, String batchId, LocalDateTime expiresAt) {
        try {
            return proposalRepository.save(AdminActionProposal.builder()
                    .adminUsername(admin)
                    .actionType(type)
                    .frozenPayloadJson(objectMapper.writeValueAsString(payload))
                    .status(ProposalStatus.PENDING)
                    .expiresAt(expiresAt)
                    .batchId(batchId)
                    .build());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không thể đóng băng payload đề xuất", e);
        }
    }

    private static String abbreviate(String text, int max) {
        return text.length() > max ? text.substring(0, max) + "…" : text;
    }
}
