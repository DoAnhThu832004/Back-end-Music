package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.request.BatchUpdateGenrePayload;
import com.devteria.identityservice.dto.request.SongCreationPayload;
import com.devteria.identityservice.dto.request.SongDeletePayload;
import com.devteria.identityservice.dto.request.SongUpdatePayload;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProposalTransactionHelperTest {

    @Mock
    private AdminActionProposalRepository proposalRepository;

    @Mock
    private SongRepository songRepository;

    @Mock
    private GenreRepository genreRepository;

    @Mock
    private ArtistRepository artistRepository;

    @Mock
    private AdminAuditService auditService;

    @Spy
    private Clock clock = Clock.systemDefaultZone();

    @InjectMocks
    private ProposalTransactionHelper transactionHelper;

    private Genre popGenre;
    private Genre rockGenre;
    private Genre balladGenre;
    private Artist artist;

    @BeforeEach
    void setUp() {
        popGenre = new Genre("gen-pop", "pop", "Pop");
        rockGenre = new Genre("gen-rock", "rock", "Rock");
        balladGenre = new Genre("gen-ballad", "ballad", "Ballad");
        artist = new Artist("art-1", "Sơn Tùng M-TP", "Mô tả ca sĩ", "https://img.com/artist.jpg");
    }

    @Test
    @DisplayName("CC-01 / Zombie Execution: markExecutedWithFence trả về 0 ném PROPOSAL_EXECUTION_FENCE_VIOLATION")
    void executeAndCommitCreateSong_FenceViolation_ThrowsException() {
        SongCreationPayload payload = SongCreationPayload.builder()
                .name("Chạy Ngay Đi")
                .genreId("gen-pop")
                .artistIds(List.of("art-1"))
                .build();

        when(genreRepository.findById("gen-pop")).thenReturn(Optional.of(popGenre));
        when(artistRepository.findAllById(List.of("art-1"))).thenReturn(List.of(artist));
        when(songRepository.save(any(Song.class))).thenAnswer(invocation -> {
            Song s = invocation.getArgument(0);
            s.setId("song-new-123");
            return s;
        });

        // Giả lập token đã bị scheduler vô hiệu hóa (affected == 0)
        when(proposalRepository.markExecutedWithFence(eq("prop-1"), any(), eq("old-token"))).thenReturn(0);

        assertThatThrownBy(() -> transactionHelper.executeAndCommitCreateSong(
                payload, "https://audio.mp3", "https://img.jpg", "admin_minh", "prop-1", "old-token"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PROPOSAL_EXECUTION_FENCE_VIOLATION);

        verify(auditService).logSuccess(eq("admin_minh"), eq("CREATE_SONG"), eq("song-new-123"), isNull(), any());
    }

    @Test
    @DisplayName("CC-03: Stale Content Hash phát hiện thay đổi dữ liệu nghiệp vụ ném STALE_PROPOSAL_DATA")
    void executeAndCommitUpdateSong_StaleHash_ThrowsStaleProposalData() {
        Song song = new Song();
        song.setId("song-1");
        song.setName("Nơi Này Có Anh (Đã Bị Đổi)");
        song.setStatus(Status.PUBLISHED);
        song.setGenres(new HashSet<>(Set.of(popGenre)));
        song.setArtists(new HashSet<>(List.of(artist)));

        when(songRepository.findWithDetailsById("song-1")).thenReturn(Optional.of(song));

        SongUpdatePayload payload = SongUpdatePayload.builder()
                .songId("song-1")
                .name("Nơi Này Có Anh (Remix)")
                .originalContentHash("hash-cũ-không-khớp")
                .build();

        assertThatThrownBy(() -> transactionHelper.executeAndCommitUpdateSong(
                payload, "admin_minh", "prop-2", "token-2"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.STALE_PROPOSAL_DATA);

        verify(songRepository, never()).save(any());
    }

    @Test
    @DisplayName("CC-04: Nghe nhạc làm tăng playCount không làm thay đổi Content Hash")
    void contentHash_PlayCountIncrease_HashUnchanged() {
        Song songBefore = new Song();
        songBefore.setId("song-1");
        songBefore.setName("Lạc Trôi");
        songBefore.setDescription("Mô tả gốc");
        songBefore.setStatus(Status.PUBLISHED);
        songBefore.setGenres(new HashSet<>(Set.of(popGenre)));
        songBefore.setArtists(new HashSet<>(List.of(artist)));
        songBefore.setPlayCount(10L);

        String hashBefore = ProposalTransactionHelper.computeContentHash(songBefore);

        // Giả lập người dùng nghe 10,000 lần
        Song songAfter = new Song();
        songAfter.setId("song-1");
        songAfter.setName("Lạc Trôi");
        songAfter.setDescription("Mô tả gốc");
        songAfter.setStatus(Status.PUBLISHED);
        songAfter.setGenres(new HashSet<>(Set.of(popGenre)));
        songAfter.setArtists(new HashSet<>(List.of(artist)));
        songAfter.setPlayCount(10010L);

        String hashAfter = ProposalTransactionHelper.computeContentHash(songAfter);

        assertThat(hashAfter).isEqualTo(hashBefore);
    }

    @Test
    @DisplayName("Xóa mềm bài hát: gán deletedAt và commit fence token thành công")
    void executeAndCommitSoftDeleteSong_Success() {
        Song song = new Song();
        song.setId("song-del-1");
        song.setName("Bài Cần Xóa");
        song.setStatus(Status.PUBLISHED);

        when(songRepository.findWithDetailsById("song-del-1")).thenReturn(Optional.of(song));
        when(proposalRepository.markExecutedWithFence(eq("prop-3"), any(), eq("token-3"))).thenReturn(1);

        SongDeletePayload payload = SongDeletePayload.builder()
                .songId("song-del-1")
                .reason("Bản quyền")
                .build();

        transactionHelper.executeAndCommitSoftDeleteSong(payload, "admin_minh", "prop-3", "token-3");

        verify(songRepository).save(argThat(s -> s.getDeletedAt() != null));
        verify(auditService).logSuccess(eq("admin_minh"), eq("DELETE_SONG"), eq("song-del-1"), any(), any());
    }

    @Test
    @DisplayName("Batch Update Thể Loại: Bảo lưu thể loại phụ [Pop, Rock] -> [Ballad, Rock]")
    void executeAndCommitBatchUpdateGenre_PreservesAuxiliaryGenres() {
        Song song = new Song();
        song.setId("song-multi-genre");
        song.setName("Bài Đa Thể Loại");
        song.setGenres(new HashSet<>(Set.of(popGenre, rockGenre)));

        when(genreRepository.findById("gen-ballad")).thenReturn(Optional.of(balladGenre));
        when(songRepository.findWithDetailsByIdIn(List.of("song-multi-genre"))).thenReturn(List.of(song));
        when(proposalRepository.markExecutedWithFence(eq("prop-4"), any(), eq("token-4"))).thenReturn(1);

        BatchUpdateGenrePayload payload = BatchUpdateGenrePayload.builder()
                .sourceGenreId("gen-pop")
                .targetGenreId("gen-ballad")
                .frozenSongIds(List.of("song-multi-genre"))
                .affectedCount(1)
                .build();

        int updated = transactionHelper.executeAndCommitBatchUpdateGenre(payload, "admin_minh", "prop-4", "token-4");

        assertThat(updated).isEqualTo(1);
        // Kiểm tra bài hát sau cập nhật có [Ballad, Rock] và không còn Pop
        verify(songRepository).save(argThat(s ->
                s.getGenres().contains(balladGenre) &&
                s.getGenres().contains(rockGenre) &&
                !s.getGenres().contains(popGenre)
        ));
    }

    @Test
    @DisplayName("Batch Update Thể Loại: Bỏ qua bài hát không còn thuộc thể loại nguồn (do admin khác đã sửa trước)")
    void executeAndCommitBatchUpdateGenre_SkipsNonMatchingSourceGenre() {
        Song song = new Song();
        song.setId("song-other-genre");
        song.setName("Bài Đã Đổi Thể Loại");
        song.setGenres(new HashSet<>(Set.of(rockGenre))); // Không còn popGenre

        when(genreRepository.findById("gen-ballad")).thenReturn(Optional.of(balladGenre));
        when(songRepository.findWithDetailsByIdIn(List.of("song-other-genre"))).thenReturn(List.of(song));
        when(proposalRepository.markExecutedWithFence(eq("prop-5"), any(), eq("token-5"))).thenReturn(1);

        BatchUpdateGenrePayload payload = BatchUpdateGenrePayload.builder()
                .sourceGenreId("gen-pop")
                .targetGenreId("gen-ballad")
                .frozenSongIds(List.of("song-other-genre"))
                .build();

        int updated = transactionHelper.executeAndCommitBatchUpdateGenre(payload, "admin_minh", "prop-5", "token-5");

        assertThat(updated).isEqualTo(0);
        verify(songRepository, never()).save(any());
    }
}
