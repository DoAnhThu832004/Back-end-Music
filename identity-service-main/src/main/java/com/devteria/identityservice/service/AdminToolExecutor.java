package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.request.BatchUpdateGenrePayload;
import com.devteria.identityservice.dto.request.SongCreationPayload;
import com.devteria.identityservice.dto.request.SongDeletePayload;
import com.devteria.identityservice.dto.request.SongUpdatePayload;
import com.devteria.identityservice.dto.response.AdminActionCardDto;
import com.devteria.identityservice.dto.response.SongDisambiguationCandidateDto;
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
import com.devteria.identityservice.util.VietnameseStringUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class AdminToolExecutor {

    private final SongRepository songRepository;
    private final GenreRepository genreRepository;
    private final ArtistRepository artistRepository;
    private final AdminActionProposalRepository proposalRepository;
    private final FavoriteRepository favoriteRepository;
    private final DisambiguationContextService disambiguationContextService;
    private final ObjectMapper objectMapper;
    private final CatalogStewardService catalogStewardService;

    public record SongMatchResult(
            List<Song> songs,
            boolean isFuzzyMatch
    ) {}

    public record ToolExecutionOutput(
            String textResult,
            AdminActionCardDto actionCard,
            AdminActionCardDto disambiguationCard,
            Object readOnlyData
    ) {}

    /**
     * Thực thi tool tương ứng dựa trên tên hàm được Gemini Function Calling kích hoạt.
     */
    @Transactional
    public ToolExecutionOutput execute(String toolName, Map<String, Object> arguments, String currentAdmin) {
        log.info("[Admin Tool Executor] Gọi công cụ: '{}' bởi Admin: '{}', Tham số: {}", toolName, currentAdmin, arguments);

        try {
            return switch (toolName) {
                // 4 Read-Only Lookup Tools
                case AdminToolDeclarationFactory.TOOL_SEARCH_SONGS -> executeSearchSongs(arguments);
                case AdminToolDeclarationFactory.TOOL_LIST_GENRES -> executeListGenres(arguments);
                case AdminToolDeclarationFactory.TOOL_SEARCH_ARTISTS -> executeSearchArtists(arguments);
                case AdminToolDeclarationFactory.TOOL_AUDIT_MUSIC_LIBRARY -> executeAuditMusicLibrary(arguments);

                // 4 Action Proposal Tools
                case AdminToolDeclarationFactory.TOOL_DRAFT_SONG -> executeDraftSong(arguments, currentAdmin);
                case AdminToolDeclarationFactory.TOOL_PREVIEW_UPDATE_SONG -> executePreviewUpdateSong(arguments, currentAdmin);
                case AdminToolDeclarationFactory.TOOL_REQUEST_DELETE_SONG -> executeRequestDeleteSong(arguments, currentAdmin);
                case AdminToolDeclarationFactory.TOOL_BATCH_UPDATE_GENRE -> executeBatchUpdateGenre(arguments, currentAdmin);
                case AdminToolDeclarationFactory.TOOL_RUN_CATALOG_CLEANUP -> executeRunCatalogCleanup(arguments, currentAdmin);

                default -> new ToolExecutionOutput("Không tìm thấy công cụ: " + toolName, null, null, null);
            };
        } catch (AppException e) {
            log.warn("[Admin Tool Executor] Lỗi nghiệp vụ khi chạy {}: {}", toolName, e.getMessage());
            return new ToolExecutionOutput("Không thể thực hiện tác vụ: " + e.getMessage(), null, null, null);
        } catch (Exception e) {
            log.error("[Admin Tool Executor] Lỗi không lường trước khi chạy {}: {}", toolName, e.getMessage(), e);
            return new ToolExecutionOutput("Công cụ tạm thời gặp sự cố, không thực hiện được. Hãy báo Admin thử lại sau.", null, null, null);
        }
    }

    // ==========================================
    // 4 READ-ONLY LOOKUP TOOLS
    // ==========================================

    private ToolExecutionOutput executeSearchSongs(Map<String, Object> args) {
        String query = (String) args.getOrDefault("query", "");
        int limit = Math.min(Math.max(((Number) args.getOrDefault("limit", 10)).intValue(), 1), 20);

        String queryNormalized = VietnameseStringUtils.normalizeVietnamese(query);
        List<Song> songs = songRepository.searchSongsAdmin(query, queryNormalized, PageRequest.of(0, limit));

        List<Map<String, Object>> resultList = songs.stream().map(s -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", s.getId());
            map.put("name", s.getName());
            map.put("artistNames", s.getArtists() != null ? s.getArtists().stream().map(Artist::getName).toList() : List.of());
            map.put("genreNames", s.getGenres() != null ? s.getGenres().stream().map(Genre::getName).toList() : List.of());
            map.put("status", s.getStatus() != null ? s.getStatus().name() : null);
            map.put("playCount", s.getPlayCount());
            return map;
        }).toList();

        String summary = String.format("Tìm thấy %d bài hát phù hợp với từ khóa '%s'.", resultList.size(), query);
        return new ToolExecutionOutput(summary, null, null, resultList);
    }

    private ToolExecutionOutput executeListGenres(Map<String, Object> args) {
        List<Genre> genres = genreRepository.findAll();
        List<Map<String, Object>> resultList = genres.stream().map(g -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", g.getId());
            map.put("name", g.getName());
            map.put("keyG", g.getKeyG());
            return map;
        }).toList();

        String summary = String.format("Hệ thống có %d thể loại âm nhạc.", resultList.size());
        return new ToolExecutionOutput(summary, null, null, resultList);
    }

    private ToolExecutionOutput executeSearchArtists(Map<String, Object> args) {
        String query = (String) args.getOrDefault("query", "");
        int limit = Math.min(Math.max(((Number) args.getOrDefault("limit", 10)).intValue(), 1), 20);

        String queryNormalized = VietnameseStringUtils.normalizeVietnamese(query);
        List<Artist> artists = artistRepository.findByNameNormalizedContaining(queryNormalized);
        if (artists.isEmpty()) {
            artists = artistRepository.findByNameContainingIgnoreCase(query);
        }
        if (artists.size() > limit) {
            artists = artists.subList(0, limit);
        }

        List<Map<String, Object>> resultList = artists.stream().map(a -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", a.getId());
            map.put("name", a.getName());
            return map;
        }).toList();

        String summary = String.format("Tìm thấy %d nghệ sĩ phù hợp với '%s'.", resultList.size(), query);
        return new ToolExecutionOutput(summary, null, null, resultList);
    }

    private ToolExecutionOutput executeAuditMusicLibrary(Map<String, Object> args) {
        String filter = ((String) args.getOrDefault("filter", "ZERO_PLAYS")).toUpperCase();
        int limit = Math.min(Math.max(((Number) args.getOrDefault("limit", 20)).intValue(), 1), 50);

        List<Song> songs;
        String criteriaDesc;
        PageRequest pageable = PageRequest.of(0, limit);

        switch (filter) {
            case "MISSING_AUDIO" -> {
                songs = songRepository.findSongsMissingAudio(pageable);
                criteriaDesc = "thiếu file âm thanh";
            }
            case "MISSING_IMAGE" -> {
                songs = songRepository.findSongsMissingImage(pageable);
                criteriaDesc = "thiếu ảnh bìa";
            }
            case "MISSING_GENRE" -> {
                songs = songRepository.findSongsMissingGenre(pageable);
                criteriaDesc = "chưa được gắn thể loại";
            }
            default -> {
                songs = songRepository.findSongsZeroPlays(pageable);
                criteriaDesc = "có 0 lượt nghe";
            }
        }

        List<Map<String, Object>> resultList = songs.stream().map(s -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", s.getId());
            map.put("name", s.getName());
            map.put("playCount", s.getPlayCount());
            map.put("hasAudio", s.getAudioUrl() != null && !s.getAudioUrl().isBlank());
            map.put("hasImage", s.getImageUrl() != null && !s.getImageUrl().isBlank());
            return map;
        }).toList();

        String summary = String.format("Kiểm toán kho nhạc: Phát hiện %d bài hát %s.", resultList.size(), criteriaDesc);
        return new ToolExecutionOutput(summary, null, null, resultList);
    }

    // ==========================================
    // 4 ACTION PROPOSAL TOOLS
    // ==========================================

    @SuppressWarnings("unchecked")
    private ToolExecutionOutput executeDraftSong(Map<String, Object> args, String admin) throws Exception {
        String name = (String) args.get("name");
        String genreName = (String) args.get("genreName");
        String description = (String) args.getOrDefault("description", "");
        List<String> artistNames = (List<String>) args.get("artistNames");

        if (name == null || name.isBlank()) {
            return new ToolExecutionOutput("Tên bài hát không được để trống.", null, null, null);
        }

        // 1. Kiểm tra Thể loại
        List<Genre> matchedGenres = genreRepository.findByNameIgnoreCase(genreName.trim());
        if (matchedGenres.isEmpty()) {
            matchedGenres = genreRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(genreName));
        }
        if (matchedGenres.isEmpty()) {
            return new ToolExecutionOutput(
                    String.format("Thể loại '%s' chưa có trong hệ thống. Vui lòng chọn từ danh sách thể loại có sẵn (dùng admin_list_genres) hoặc tạo thể loại mới.", genreName),
                    null, null, null);
        }
        if (matchedGenres.size() > 1) {
            return new ToolExecutionOutput(
                    String.format("Phát hiện %d thể loại có tên '%s'. Vui lòng chỉ định rõ UUID thể loại cụ thể để tránh nhầm lẫn.", matchedGenres.size(), genreName),
                    null, null, null);
        }
        Genre genre = matchedGenres.get(0);

        // 2. Kiểm tra Nghệ sĩ
        List<Artist> foundArtists = new ArrayList<>();
        if (artistNames != null) {
            for (String aName : artistNames) {
                if (aName == null || aName.isBlank()) continue;
                String trimmed = aName.trim();
                List<Artist> matchedArtists = artistRepository.findByNameIgnoreCase(trimmed);
                if (matchedArtists.isEmpty()) {
                    matchedArtists = artistRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(trimmed));
                }
                if (matchedArtists.isEmpty()) {
                    return new ToolExecutionOutput(
                            String.format("Nghệ sĩ '%s' chưa có trong hệ thống. Vui lòng tạo hồ sơ nghệ sĩ trước hoặc chọn từ danh sách hiện có.", aName),
                            null, null, null);
                }
                if (matchedArtists.size() > 1) {
                    return new ToolExecutionOutput(
                            String.format("Phát hiện %d nghệ sĩ có tên '%s'. Vui lòng cung cấp UUID nghệ sĩ cụ thể để tránh nhầm lẫn.", matchedArtists.size(), aName),
                            null, null, null);
                }
                foundArtists.add(matchedArtists.get(0));
            }
        }

        if (foundArtists.isEmpty()) {
            return new ToolExecutionOutput("Bài hát phải có ít nhất một nghệ sĩ.", null, null, null);
        }

        // 3. Đóng băng Payload sạch (không nhãn UI rác)
        SongCreationPayload payload = SongCreationPayload.builder()
                .name(name.trim())
                .genreId(genre.getId())
                .artistId(foundArtists.get(0).getId())
                .artistIds(foundArtists.stream().map(Artist::getId).toList())
                .description(description != null ? description.trim() : "")
                .releasedDate(LocalDateTime.now())
                .build();

        String frozenJson = objectMapper.writeValueAsString(payload);

        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername(admin)
                .actionType(ActionType.CREATE_SONG)
                .frozenPayloadJson(frozenJson)
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        AdminActionProposal saved = proposalRepository.save(proposal);

        AdminActionCardDto card = AdminActionCardDto.builder()
                .proposalId(saved.getId())
                .actionType(ActionType.CREATE_SONG.name())
                .status(ProposalStatus.PENDING.name())
                .title("Đề xuất Thêm Bài Hát Mới")
                .summary(String.format("Thêm bài hát '%s' của %s (%s). Vui lòng chọn file nhạc và ảnh bìa để lưu.",
                        name, String.join(", ", artistNames), genre.getName()))
                .requiresUpload(true)
                .songName(name)
                .artistNames(artistNames)
                .genreNames(List.of(genre.getName()))
                .expiresAt(saved.getExpiresAt())
                .build();

        String reply = String.format("Tôi đã soạn sẵn đề xuất thêm bài hát **%s** cho nghệ sĩ **%s**. Vui lòng kiểm tra lại thông tin, đính kèm file nhạc/ảnh bìa trên Thẻ Hành Động và bấm xác nhận để lưu.",
                name, String.join(", ", artistNames));

        return new ToolExecutionOutput(reply, card, null, null);
    }

    @SuppressWarnings("unchecked")
    private ToolExecutionOutput executePreviewUpdateSong(Map<String, Object> args, String admin) throws Exception {
        String identifier = (String) args.get("songIdentifier");
        if (identifier == null || identifier.isBlank()) {
            return new ToolExecutionOutput("Bắt buộc phải cung cấp songIdentifier (tên hoặc UUID bài hát).", null, null, null);
        }

        SongMatchResult matchResult = findSongsByIdentifier(identifier.trim());
        List<Song> candidates = matchResult.songs();

        if (candidates.isEmpty()) {
            return new ToolExecutionOutput(String.format("Không tìm thấy bài hát nào khớp với '%s'.", identifier), null, null, null);
        }

        // XỬ LÝ NHẬP NHẰNG (DISAMBIGUATION)
        // Guardrail: Kích hoạt DisambiguationCard nếu phát hiện trùng tên (size > 1) HOẶC là khớp mờ (isFuzzyMatch = true)
        if (candidates.size() > 1 || matchResult.isFuzzyMatch()) {
            String disambiguationId = UUID.randomUUID().toString();
            List<String> candidateIds = candidates.stream().map(Song::getId).toList();

            disambiguationContextService.saveContext(
                    disambiguationId,
                    admin,
                    ActionType.UPDATE_SONG,
                    candidateIds,
                    args,
                    null
            );

            List<SongDisambiguationCandidateDto> candidateDtos = candidates.stream().map(s -> SongDisambiguationCandidateDto.builder()
                    .id(s.getId())
                    .name(s.getName())
                    .artistNames(s.getArtists() != null ? s.getArtists().stream().map(Artist::getName).toList() : List.of())
                    .genreNames(s.getGenres() != null ? s.getGenres().stream().map(Genre::getName).toList() : List.of())
                    .playCount(s.getPlayCount())
                    .status(s.getStatus() != null ? s.getStatus().name() : null)
                    .build()).toList();

            String title = matchResult.isFuzzyMatch() && candidates.size() == 1
                    ? "Xác nhận bài hát khớp gần đúng"
                    : "Phát hiện nhiều bài hát phù hợp";
            String summary = matchResult.isFuzzyMatch() && candidates.size() == 1
                    ? String.format("Tìm thấy bài hát gần đúng '%s' cho từ khóa '%s'. Vui lòng xác nhận chọn bài hát này.", candidates.get(0).getName(), identifier)
                    : String.format("Tìm thấy %d bài hát khớp với '%s'. Vui lòng chọn chính xác bài hát bạn muốn chỉnh sửa.", candidates.size(), identifier);

            AdminActionCardDto disambiguationCard = AdminActionCardDto.builder()
                    .disambiguationId(disambiguationId)
                    .actionType("AMBIGUOUS_MATCH")
                    .title(title)
                    .summary(summary)
                    .candidates(candidateDtos)
                    .build();

            return new ToolExecutionOutput(summary, null, disambiguationCard, null);
        }

        // Đúng 1 bài hát duy nhất và là khớp chính xác
        Song target = candidates.get(0);

        String newName = (String) args.get("name");
        String newDescription = (String) args.get("description");
        String newGenreName = (String) args.get("genreName");
        String newStatus = (String) args.get("status");
        List<String> newArtistNames = (List<String>) args.get("artistNames");

        String targetGenreId = null;
        if (newGenreName != null && !newGenreName.isBlank()) {
            List<Genre> gList = genreRepository.findByNameIgnoreCase(newGenreName.trim());
            if (gList.isEmpty()) {
                gList = genreRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(newGenreName));
            }
            if (gList.isEmpty()) {
                throw new AppException(ErrorCode.GENRE_NOT_EXISTED);
            }
            if (gList.size() > 1) {
                return new ToolExecutionOutput(
                        String.format("Phát hiện %d thể loại mới trùng tên '%s'. Vui lòng cung cấp UUID thể loại cụ thể.", gList.size(), newGenreName),
                        null, null, null);
            }
            targetGenreId = gList.get(0).getId();
        }

        List<String> targetArtistIds = null;
        if (newArtistNames != null && !newArtistNames.isEmpty()) {
            targetArtistIds = new ArrayList<>();
            for (String aName : newArtistNames) {
                if (aName == null || aName.isBlank()) continue;
                String trimmed = aName.trim();
                List<Artist> aList = artistRepository.findByNameIgnoreCase(trimmed);
                if (aList.isEmpty()) {
                    aList = artistRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(trimmed));
                }
                if (aList.isEmpty()) {
                    throw new AppException(ErrorCode.ARTIST_NOT_EXISTED);
                }
                if (aList.size() > 1) {
                    return new ToolExecutionOutput(
                            String.format("Phát hiện %d nghệ sĩ trùng tên '%s'. Vui lòng cung cấp UUID nghệ sĩ cụ thể.", aList.size(), aName),
                            null, null, null);
                }
                targetArtistIds.add(aList.get(0).getId());
            }
        }

        if (newStatus != null && !newStatus.isBlank()) {
            try {
                Status.valueOf(newStatus.toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new AppException(ErrorCode.INVALID_STATUS);
            }
        }

        String effectiveStatus = newStatus != null && !newStatus.isBlank()
                ? newStatus
                : (target.getStatus() != null ? target.getStatus().name() : null);

        SongUpdatePayload payload = SongUpdatePayload.builder()
                .songId(target.getId())
                .name(newName != null && !newName.isBlank() ? newName.trim() : target.getName())
                .description(newDescription != null ? newDescription.trim() : target.getDescription())
                .genreId(targetGenreId)
                .artistIds(targetArtistIds)
                .status(effectiveStatus)
                .originalContentHash(ProposalTransactionHelper.computeContentHash(target))
                .build();

        String frozenJson = objectMapper.writeValueAsString(payload);

        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername(admin)
                .actionType(ActionType.UPDATE_SONG)
                .frozenPayloadJson(frozenJson)
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        AdminActionProposal saved = proposalRepository.save(proposal);

        AdminActionCardDto card = AdminActionCardDto.builder()
                .proposalId(saved.getId())
                .actionType(ActionType.UPDATE_SONG.name())
                .status(ProposalStatus.PENDING.name())
                .title("Đề xuất Cập Nhật Bài Hát")
                .summary(String.format("Cập nhật bài hát '%s' (ID: %s).", target.getName(), target.getId()))
                .requiresUpload(false)
                .songId(target.getId())
                .songName(target.getName())
                .playCount(target.getPlayCount())
                .expiresAt(saved.getExpiresAt())
                .build();

        String reply = String.format("Tôi đã tạo đề xuất cập nhật bài hát **%s**. Vui lòng kiểm tra thẻ hành động bên dưới và bấm xác nhận.", target.getName());
        return new ToolExecutionOutput(reply, card, null, null);
    }

    private ToolExecutionOutput executeRequestDeleteSong(Map<String, Object> args, String admin) throws Exception {
        String identifier = (String) args.get("songIdentifier");
        String reason = (String) args.getOrDefault("reason", "Admin yêu cầu xóa");

        if (identifier == null || identifier.isBlank()) {
            return new ToolExecutionOutput("Bắt buộc phải cung cấp songIdentifier.", null, null, null);
        }

        SongMatchResult matchResult = findSongsByIdentifier(identifier.trim());
        List<Song> candidates = matchResult.songs();

        if (candidates.isEmpty()) {
            return new ToolExecutionOutput(String.format("Không tìm thấy bài hát nào khớp với '%s'.", identifier), null, null, null);
        }

        // XỬ LÝ NHẬP NHẰNG (DISAMBIGUATION)
        // Guardrail: Kích hoạt DisambiguationCard nếu phát hiện trùng tên (size > 1) HOẶC là khớp mờ (isFuzzyMatch = true)
        if (candidates.size() > 1 || matchResult.isFuzzyMatch()) {
            String disambiguationId = UUID.randomUUID().toString();
            List<String> candidateIds = candidates.stream().map(Song::getId).toList();

            disambiguationContextService.saveContext(
                    disambiguationId,
                    admin,
                    ActionType.DELETE_SONG,
                    candidateIds,
                    null,
                    reason
            );

            List<SongDisambiguationCandidateDto> candidateDtos = candidates.stream().map(s -> SongDisambiguationCandidateDto.builder()
                    .id(s.getId())
                    .name(s.getName())
                    .artistNames(s.getArtists() != null ? s.getArtists().stream().map(Artist::getName).toList() : List.of())
                    .genreNames(s.getGenres() != null ? s.getGenres().stream().map(Genre::getName).toList() : List.of())
                    .playCount(s.getPlayCount())
                    .status(s.getStatus() != null ? s.getStatus().name() : null)
                    .build()).toList();

            String title = matchResult.isFuzzyMatch() && candidates.size() == 1
                    ? "Xác nhận bài hát khớp gần đúng để xóa"
                    : "Phát hiện nhiều bài hát phù hợp";
            String summary = matchResult.isFuzzyMatch() && candidates.size() == 1
                    ? String.format("Tìm thấy bài hát gần đúng '%s' cho từ khóa '%s'. Vui lòng xác nhận bài hát muốn xóa.", candidates.get(0).getName(), identifier)
                    : String.format("Tìm thấy %d bài hát có tên '%s'. Vui lòng chọn chính xác bài hát muốn xóa.", candidates.size(), identifier);

            AdminActionCardDto disambiguationCard = AdminActionCardDto.builder()
                    .disambiguationId(disambiguationId)
                    .actionType("AMBIGUOUS_MATCH")
                    .title(title)
                    .summary(summary)
                    .candidates(candidateDtos)
                    .build();

            return new ToolExecutionOutput(summary, null, disambiguationCard, null);
        }

        Song target = candidates.get(0);

        SongDeletePayload payload = SongDeletePayload.builder()
                .songId(target.getId())
                .reason(reason)
                .build();

        String frozenJson = objectMapper.writeValueAsString(payload);

        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername(admin)
                .actionType(ActionType.DELETE_SONG)
                .frozenPayloadJson(frozenJson)
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        AdminActionProposal saved = proposalRepository.save(proposal);

        int favoriteCount = favoriteRepository.findAllBySong(target).size();

        AdminActionCardDto card = AdminActionCardDto.builder()
                .proposalId(saved.getId())
                .actionType(ActionType.DELETE_SONG.name())
                .status(ProposalStatus.PENDING.name())
                .title("Cảnh Báo Xóa Mềm Bài Hát")
                .summary(String.format("Xóa bài hát '%s' (Lượt nghe: %d, Yêu thích: %d). Bài hát sẽ được chuyển vào Thùng rác và có thể khôi phục.",
                        target.getName(), target.getPlayCount() != null ? target.getPlayCount() : 0, favoriteCount))
                .requiresUpload(false)
                .songId(target.getId())
                .songName(target.getName())
                .playCount(target.getPlayCount())
                .favoriteCount(favoriteCount)
                .expiresAt(saved.getExpiresAt())
                .build();

        String reply = String.format("Tôi đã tạo đề xuất xóa mềm bài hát **%s** (ID: `%s`). Bài hát hiện có **%d** lượt nghe. Vui lòng xác nhận trên thẻ cảnh báo bên dưới.",
                target.getName(), target.getId(), target.getPlayCount() != null ? target.getPlayCount() : 0);

        return new ToolExecutionOutput(reply, card, null, null);
    }

    private ToolExecutionOutput executeBatchUpdateGenre(Map<String, Object> args, String admin) throws Exception {
        String currentGenreName = (String) args.get("currentGenreName");
        String targetGenreName = (String) args.get("targetGenreName");
        String reason = (String) args.getOrDefault("reason", "Cập nhật thể loại hàng loạt qua AI Admin");
        int maxSongs = Math.min(Math.max(((Number) args.getOrDefault("maxSongs", 50)).intValue(), 1), 50);

        List<Genre> currentGenres = genreRepository.findByNameIgnoreCase(currentGenreName.trim());
        if (currentGenres.isEmpty()) {
            currentGenres = genreRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(currentGenreName));
        }
        if (currentGenres.isEmpty()) {
            throw new AppException(ErrorCode.GENRE_NOT_EXISTED);
        }
        if (currentGenres.size() > 1) {
            return new ToolExecutionOutput(
                    String.format("Phát hiện %d thể loại nguồn trùng tên '%s'. Vui lòng cung cấp UUID thể loại cụ thể.", currentGenres.size(), currentGenreName),
                    null, null, null);
        }
        Genre currentGenre = currentGenres.get(0);

        List<Genre> targetGenres = genreRepository.findByNameIgnoreCase(targetGenreName.trim());
        if (targetGenres.isEmpty()) {
            targetGenres = genreRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(targetGenreName));
        }
        if (targetGenres.isEmpty()) {
            throw new AppException(ErrorCode.GENRE_NOT_EXISTED);
        }
        if (targetGenres.size() > 1) {
            return new ToolExecutionOutput(
                    String.format("Phát hiện %d thể loại đích trùng tên '%s'. Vui lòng cung cấp UUID thể loại cụ thể.", targetGenres.size(), targetGenreName),
                    null, null, null);
        }
        Genre targetGenre = targetGenres.get(0);

        // B8: Chặn nếu sourceGenreId == targetGenreId
        if (currentGenre.getId().equals(targetGenre.getId())) {
            return new ToolExecutionOutput("Thể loại nguồn và thể loại đích trùng nhau. Vui lòng chọn hai thể loại khác nhau.", null, null, null);
        }

        // B8: CEILING CHECK dựa trên COUNT query
        long totalCount = songRepository.countByGenres_IdAndDeletedAtIsNull(currentGenre.getId());
        if (totalCount > 50) {
            return new ToolExecutionOutput(
                    String.format("Thể loại '%s' hiện có %d bài hát (vượt quá giới hạn trần an toàn là 50 bài). Vui lòng thu hẹp điều kiện hoặc xử lý từng nhóm nhỏ.",
                            currentGenre.getName(), totalCount),
                    null, null, null);
        }

        if (totalCount == 0) {
            return new ToolExecutionOutput(String.format("Không có bài hát nào thuộc thể loại '%s'.", currentGenreName), null, null, null);
        }

        // B8: Sắp xếp xác định ORDER BY id ASC kết hợp maxSongs
        List<Song> songsInCurrentGenre = songRepository.findByGenres_IdAndDeletedAtIsNullOrderByIdAsc(
                currentGenre.getId(), PageRequest.of(0, maxSongs));

        List<String> frozenSongIds = songsInCurrentGenre.stream().map(Song::getId).toList();

        BatchUpdateGenrePayload payload = BatchUpdateGenrePayload.builder()
                .sourceGenreId(currentGenre.getId())
                .sourceGenreName(currentGenre.getName())
                .targetGenreId(targetGenre.getId())
                .targetGenreName(targetGenre.getName())
                .frozenSongIds(frozenSongIds)
                .affectedCount(frozenSongIds.size())
                .reason(reason)
                .build();

        String frozenJson = objectMapper.writeValueAsString(payload);

        AdminActionProposal proposal = AdminActionProposal.builder()
                .adminUsername(admin)
                .actionType(ActionType.BATCH_UPDATE_GENRE)
                .frozenPayloadJson(frozenJson)
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        AdminActionProposal saved = proposalRepository.save(proposal);

        AdminActionCardDto card = AdminActionCardDto.builder()
                .proposalId(saved.getId())
                .actionType(ActionType.BATCH_UPDATE_GENRE.name())
                .status(ProposalStatus.PENDING.name())
                .title("Đề Xuất Đổi Thể Loại Hàng Loạt")
                .summary(String.format("Chuyển %d bài hát từ '%s' sang '%s'. Snapshot ID đã được đóng băng an toàn.",
                        frozenSongIds.size(), currentGenre.getName(), targetGenre.getName()))
                .requiresUpload(false)
                .expiresAt(saved.getExpiresAt())
                .build();

        String reply = String.format("Đã tạo đề xuất chuyển **%d bài hát** từ thể loại **%s** sang **%s**. Vui lòng kiểm tra thẻ hành động hàng loạt và bấm xác nhận.",
                frozenSongIds.size(), currentGenre.getName(), targetGenre.getName());

        return new ToolExecutionOutput(reply, card, null, null);
    }

    private ToolExecutionOutput executeRunCatalogCleanup(Map<String, Object> args, String admin) {
        Integer limit = args.get("limit") instanceof Number n ? n.intValue() : null;
        AdminActionCardDto card = catalogStewardService.scan(admin, limit);
        StringBuilder text = new StringBuilder(card.getSummary());
        if (card.getWarnings() != null && !card.getWarnings().isEmpty()) {
            text.append(" Lưu ý: ").append(String.join(" ", card.getWarnings()));
        }
        // Lô rỗng thì không gửi thẻ, chỉ trả lời bằng chữ
        return new ToolExecutionOutput(text.toString(), card.getBatchId() != null ? card : null, null, null);
    }

    private SongMatchResult findSongsByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return new SongMatchResult(List.of(), false);
        }
        String trimmed = identifier.trim();

        // 1. Kiểm tra xem có phải UUID không
        Optional<Song> byId = songRepository.findById(trimmed);
        if (byId.isPresent()) {
            return new SongMatchResult(List.of(byId.get()), false);
        }

        // 2. Tìm theo tên chính xác trước
        List<Song> byName = songRepository.findByNameIgnoreCase(trimmed);
        if (!byName.isEmpty()) {
            return new SongMatchResult(byName, false);
        }

        // 3. Tìm theo tên chuẩn hóa Tiếng Việt chính xác (normalized exact match)
        String normalized = VietnameseStringUtils.normalizeVietnamese(trimmed);
        List<Song> byNormalized = songRepository.findByNameNormalized(normalized);
        if (!byNormalized.isEmpty()) {
            return new SongMatchResult(byNormalized, false);
        }

        // 4. Tìm chứa từ khóa (fuzzy / substring match) - luôn đánh dấu isFuzzyMatch = true
        List<Song> fuzzy = songRepository.findByNameNormalizedContaining(normalized, PageRequest.of(0, 10)).getContent();
        if (fuzzy.isEmpty()) {
            fuzzy = songRepository.findByNameContainingIgnoreCase(trimmed, PageRequest.of(0, 10)).getContent();
        }
        return new SongMatchResult(fuzzy, true);
    }
}
