package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.request.BatchUpdateGenrePayload;
import com.devteria.identityservice.dto.request.SongCreationPayload;
import com.devteria.identityservice.dto.request.SongDeletePayload;
import com.devteria.identityservice.dto.request.SongUpdatePayload;
import com.devteria.identityservice.dto.response.SongAuditSnapshotDto;
import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.enums.Status;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.repository.AdminActionProposalRepository;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Spring Bean độc lập chịu trách nhiệm thực thi các pha giao dịch riêng biệt (Propagation.REQUIRES_NEW)
 * để đảm bảo tính cô lập, commit ngay tức thì và không làm nghẽn kết nối cơ sở dữ liệu khi I/O Cloudinary chạy.
 * Đóng gói nghiệp vụ đột biến + ghi audit log + markExecutedWithFence trong cùng một transaction duy nhất.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ProposalTransactionHelper {

    private final AdminActionProposalRepository proposalRepository;
    private final SongRepository songRepository;
    private final GenreRepository genreRepository;
    private final ArtistRepository artistRepository;
    private final AdminAuditService auditService;
    private final Clock clock;

    /**
     * GIAO DỊCH 1: Khóa đơn thực thi nguyên tử kèm Fencing Token (Commit ngay lập tức)
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markExecutingIfPending(String proposalId, String currentAdmin, String executionToken) {
        return proposalRepository.markExecutingIfPending(proposalId, currentAdmin, LocalDateTime.now(clock), executionToken);
    }

    /**
     * GIAO DỊCH GỘP (CREATE_SONG):
     * 1. Ghi Song mới vào DB
     * 2. Ghi Audit Log thành công
     * 3. Chuyển trạng thái proposal sang EXECUTED có kiểm tra Fencing Token
     * Nếu Fencing Token không khớp (do scheduler quét timeout hoặc Admin đã retry), ném exception để ROLLBACK.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Song executeAndCommitCreateSong(
            SongCreationPayload payload,
            String audioUrl,
            String imageUrl,
            String admin,
            String proposalId,
            String executionToken) {

        Genre genre = genreRepository.findById(payload.getGenreId())
                .orElseThrow(() -> new AppException(ErrorCode.GENRE_NOT_EXISTED));

        List<Artist> artists;
        if (payload.getArtistIds() != null && !payload.getArtistIds().isEmpty()) {
            artists = artistRepository.findAllById(payload.getArtistIds());
        } else if (payload.getArtistId() != null && !payload.getArtistId().isBlank()) {
            Artist singleArtist = artistRepository.findById(payload.getArtistId())
                    .orElseThrow(() -> new AppException(ErrorCode.ARTIST_NOT_EXISTED));
            artists = List.of(singleArtist);
        } else {
            throw new AppException(ErrorCode.ARTIST_NOT_EXISTED);
        }

        if (artists.isEmpty()) {
            throw new AppException(ErrorCode.ARTIST_NOT_EXISTED);
        }

        Song song = new Song();
        song.setName(payload.getName());
        song.setDescription(payload.getDescription());
        song.setAudioUrl(audioUrl);
        song.setImageUrl(imageUrl);
        song.setStatus(Status.PUBLISHED);
        song.setPlayCount(0L);
        song.setReleasedDate(payload.getReleasedDate() != null ? payload.getReleasedDate() : LocalDateTime.now(clock));
        song.setGenres(new HashSet<>(Set.of(genre)));
        song.setArtists(new HashSet<>(artists));

        Song savedSong = songRepository.save(song);

        SongAuditSnapshotDto afterSnapshot = SongAuditSnapshotDto.fromEntity(savedSong);
        auditService.logSuccess(admin, "CREATE_SONG", savedSong.getId(), null, afterSnapshot);

        int affected = proposalRepository.markExecutedWithFence(proposalId, LocalDateTime.now(clock), executionToken);
        if (affected == 0) {
            log.error("[CRITICAL] Zombie Execution bị chặn khi tạo bài hát! Proposal '{}' token '{}' đã bị vô hiệu hóa.",
                    proposalId, executionToken);
            throw new AppException(ErrorCode.PROPOSAL_EXECUTION_FENCE_VIOLATION);
        }

        log.info("[Transaction Helper] Đã tạo thành công bài hát mới: '{}' (ID: {}) với proposal '{}'",
                savedSong.getName(), savedSong.getId(), proposalId);
        return savedSong;
    }

    /**
     * GIAO DỊCH GỘP (UPDATE_SONG):
     * 1. Nạp Song kèm relations (findWithDetailsById)
     * 2. Kiểm tra Stale Content Hash
     * 3. Đột biến dữ liệu Song và lưu DB (thay thế thể loại bằng collection mới)
     * 4. Ghi Audit Log
     * 5. Chuyển trạng thái proposal sang EXECUTED có kiểm tra Fencing Token
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Song executeAndCommitUpdateSong(
            SongUpdatePayload payload,
            String admin,
            String proposalId,
            String executionToken) {

        Song song = songRepository.findWithDetailsById(payload.getSongId())
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));

        if (payload.getOriginalContentHash() != null && !payload.getOriginalContentHash().isBlank()) {
            String currentHash = computeContentHash(song);
            if (!currentHash.equals(payload.getOriginalContentHash())) {
                log.warn("[Transaction Helper] Stale Diff phát hiện! CurrentHash='{}', OriginalHash='{}'",
                        currentHash, payload.getOriginalContentHash());
                throw new AppException(ErrorCode.STALE_PROPOSAL_DATA);
            }
        }

        SongAuditSnapshotDto beforeSnapshot = SongAuditSnapshotDto.fromEntity(song);

        if (payload.getName() != null && !payload.getName().isBlank()) {
            song.setName(payload.getName());
        }
        if (payload.getDescription() != null) {
            song.setDescription(payload.getDescription());
        }
        if (payload.getGenreId() != null && !payload.getGenreId().isBlank()) {
            Genre genre = genreRepository.findById(payload.getGenreId())
                    .orElseThrow(() -> new AppException(ErrorCode.GENRE_NOT_EXISTED));
            song.setGenres(new HashSet<>(Set.of(genre)));
        }
        if (payload.getArtistIds() != null && !payload.getArtistIds().isEmpty()) {
            List<Artist> artists = artistRepository.findAllById(payload.getArtistIds());
            if (artists.isEmpty()) {
                throw new AppException(ErrorCode.ARTIST_NOT_EXISTED);
            }
            song.setArtists(new HashSet<>(artists));
        }
        if (payload.getStatus() != null && !payload.getStatus().isBlank()) {
            song.setStatus(Status.valueOf(payload.getStatus().toUpperCase()));
        }
        if (payload.getReleasedDate() != null) {
            song.setReleasedDate(payload.getReleasedDate());
        }

        Song updatedSong = songRepository.save(song);

        SongAuditSnapshotDto afterSnapshot = SongAuditSnapshotDto.fromEntity(updatedSong);
        auditService.logSuccess(admin, "UPDATE_SONG", updatedSong.getId(), beforeSnapshot, afterSnapshot);

        int affected = proposalRepository.markExecutedWithFence(proposalId, LocalDateTime.now(clock), executionToken);
        if (affected == 0) {
            log.error("[CRITICAL] Zombie Execution bị chặn khi cập nhật bài hát! Proposal '{}' token '{}' đã bị vô hiệu hóa.",
                    proposalId, executionToken);
            throw new AppException(ErrorCode.PROPOSAL_EXECUTION_FENCE_VIOLATION);
        }

        log.info("[Transaction Helper] Đã cập nhật bài hát: '{}' (ID: {}) với proposal '{}'",
                updatedSong.getName(), updatedSong.getId(), proposalId);
        return updatedSong;
    }

    /**
     * GIAO DỊCH GỘP (DELETE_SONG):
     * 1. Nạp Song (nếu đã bị xóa trước đó, @SQLRestriction sẽ trả về Empty -> ném SONG_NOT_EXISTED)
     * 2. Gán deletedAt = now
     * 3. Ghi Audit Log với action "DELETE_SONG"
     * 4. Chuyển trạng thái proposal sang EXECUTED có kiểm tra Fencing Token
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void executeAndCommitSoftDeleteSong(
            SongDeletePayload payload,
            String admin,
            String proposalId,
            String executionToken) {

        Song song = songRepository.findWithDetailsById(payload.getSongId())
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));

        SongAuditSnapshotDto beforeSnapshot = SongAuditSnapshotDto.fromEntity(song);

        song.setDeletedAt(LocalDateTime.now(clock));
        songRepository.save(song);

        SongAuditSnapshotDto afterSnapshot = SongAuditSnapshotDto.fromEntity(song);
        auditService.logSuccess(admin, "DELETE_SONG", song.getId(), beforeSnapshot, afterSnapshot);

        int affected = proposalRepository.markExecutedWithFence(proposalId, LocalDateTime.now(clock), executionToken);
        if (affected == 0) {
            log.error("[CRITICAL] Zombie Execution bị chặn khi xóa mềm bài hát! Proposal '{}' token '{}' đã bị vô hiệu hóa.",
                    proposalId, executionToken);
            throw new AppException(ErrorCode.PROPOSAL_EXECUTION_FENCE_VIOLATION);
        }

        log.info("[Transaction Helper] Đã xóa mềm bài hát: '{}' (ID: {}) với proposal '{}', lý do: {}",
                song.getName(), song.getId(), proposalId, payload.getReason());
    }

    /**
     * GIAO DỊCH GỘP (BATCH_UPDATE_GENRE):
     * Duyệt đúng danh sách frozenSongIds đã được Admin xem xét và phê duyệt.
     * Kiểm tra từng bài còn thuộc thể loại nguồn; nếu một bài đã bị đổi thể loại khác trước đó,
     * bỏ qua và ghi số bài bỏ qua vào audit để không làm hỏng dữ liệu.
     * Ghi Audit Log cho TỪNG bài hát để bảo toàn khả năng rollback phục hồi thảm họa.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int executeAndCommitBatchUpdateGenre(
            BatchUpdateGenrePayload payload,
            String admin,
            String proposalId,
            String executionToken) {

        Genre targetGenre = genreRepository.findById(payload.getTargetGenreId())
                .orElseThrow(() -> new AppException(ErrorCode.GENRE_NOT_EXISTED));

        List<String> songIds = payload.getFrozenSongIds();
        if (songIds == null || songIds.isEmpty()) {
            return 0;
        }

        List<Song> songsToUpdate = songRepository.findWithDetailsByIdIn(songIds);
        int updatedCount = 0;
        int skippedCount = 0;

        for (Song song : songsToUpdate) {
            // Kiểm tra bài hát còn thuộc thể loại nguồn hay không
            boolean hasSourceGenre = payload.getSourceGenreId() == null || song.getGenres().stream()
                    .anyMatch(g -> g.getId().equals(payload.getSourceGenreId()));

            if (!hasSourceGenre) {
                log.info("[Transaction Helper] Bỏ qua bài hát '{}' (ID: {}) vì không còn thuộc thể loại nguồn {}",
                        song.getName(), song.getId(), payload.getSourceGenreId());
                skippedCount++;
                continue;
            }

            SongAuditSnapshotDto before = SongAuditSnapshotDto.fromEntity(song);

            Set<Genre> currentGenres = new HashSet<>(song.getGenres());
            if (payload.getSourceGenreId() != null) {
                currentGenres.removeIf(g -> g.getId().equals(payload.getSourceGenreId()));
            }
            currentGenres.add(targetGenre);
            song.setGenres(currentGenres);
            songRepository.save(song);

            SongAuditSnapshotDto after = SongAuditSnapshotDto.fromEntity(song);
            auditService.logSuccess(admin, "BATCH_UPDATE_GENRE", song.getId(), before, after);
            updatedCount++;
        }

        int affected = proposalRepository.markExecutedWithFence(proposalId, LocalDateTime.now(clock), executionToken);
        if (affected == 0) {
            log.error("[CRITICAL] Zombie Execution bị chặn khi batch update genre! Proposal '{}' token '{}' đã bị vô hiệu hóa.",
                    proposalId, executionToken);
            throw new AppException(ErrorCode.PROPOSAL_EXECUTION_FENCE_VIOLATION);
        }

        log.info("[Transaction Helper] Đã cập nhật thể loại '{}' cho {}/{} bài hát (bỏ qua {}) với proposal '{}'",
                targetGenre.getName(), updatedCount, songIds.size(), skippedCount, proposalId);
        return updatedCount;
    }

    /**
     * Đổi trạng thái proposal sang FAILED có kiểm tra Fencing Token và gia hạn TTL
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markFailedAndExtendTtlWithFence(
            String proposalId,
            String failureReason,
            LocalDateTime extendedTtl,
            String executionToken,
            String admin,
            String actionType) {

        int affected = proposalRepository.markFailedAndExtendTtlWithFence(proposalId, failureReason, extendedTtl, executionToken);
        if (affected > 0) {
            auditService.logFailed(admin, actionType, proposalId, failureReason);
            log.warn("[Transaction Helper] Proposal '{}' bị FAILED (token '{}'), đã gia hạn TTL: {}",
                    proposalId, executionToken, failureReason);
        }
        return affected;
    }

    /**
     * Chuyển thẳng proposal sang CANCELLED khi gặp Stale Proposal Data (trạng thái cuối, không gia hạn)
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markCancelledForStaleData(
            String proposalId,
            String failureReason,
            String executionToken,
            String admin,
            String actionType) {

        int affected = proposalRepository.markCancelledForStaleData(proposalId, failureReason, executionToken);
        if (affected > 0) {
            auditService.logCancelled(admin, actionType, proposalId, failureReason);
            log.warn("[Transaction Helper] Proposal '{}' bị hủy vĩnh viễn (CANCELLED) do Stale Data: {}",
                    proposalId, failureReason);
        }
        return affected;
    }

    /**
     * Cập nhật payload đã đóng băng nguyên tử chỉ khi trạng thái PENDING
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int patchFrozenPayloadIfPending(String proposalId, String newPayloadJson, String currentAdmin) {
        return proposalRepository.patchFrozenPayloadIfPending(proposalId, newPayloadJson, currentAdmin);
    }

    /**
     * Hủy bỏ proposal nguyên tử khi còn ở trạng thái PENDING
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markCancelledIfPending(String proposalId, String currentAdmin, String actionType) {
        int affected = proposalRepository.markCancelledIfPending(proposalId, currentAdmin);
        if (affected > 0) {
            auditService.logCancelled(currentAdmin, actionType, proposalId, "Admin chủ động hủy bỏ");
            log.info("[Transaction Helper] Proposal '{}' đã bị hủy bởi '{}'", proposalId, currentAdmin);
        }
        return affected;
    }

    /**
     * Tính toán SHA-256 hash trên các trường dữ liệu kinh doanh nghiệp vụ có thể bị chỉnh sửa của Song.
     * Băm cả danh sách sortedGenreIds và sortedArtistIds để ổn định khi bài có nhiều thể loại / ca sĩ.
     * Play count, favorite count, audit timestamp không tham gia vào hash này.
     */
    public static String computeContentHash(Song song) {
        if (song == null) return "";
        String name = song.getName() != null ? song.getName().trim() : "";
        String desc = song.getDescription() != null ? song.getDescription().trim() : "";
        String sortedGenres = "";
        if (song.getGenres() != null && !song.getGenres().isEmpty()) {
            sortedGenres = song.getGenres().stream()
                    .map(Genre::getId)
                    .filter(Objects::nonNull)
                    .sorted()
                    .collect(Collectors.joining(","));
        }
        String sortedArtists = "";
        if (song.getArtists() != null && !song.getArtists().isEmpty()) {
            sortedArtists = song.getArtists().stream()
                    .map(Artist::getId)
                    .filter(Objects::nonNull)
                    .sorted()
                    .collect(Collectors.joining(","));
        }
        String status = song.getStatus() != null ? song.getStatus().name() : "";
        String raw = name + "|" + desc + "|" + sortedGenres + "|" + sortedArtists + "|" + status;

        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Thuật toán SHA-256 không khả dụng trong môi trường JVM", e);
        }
    }
}
