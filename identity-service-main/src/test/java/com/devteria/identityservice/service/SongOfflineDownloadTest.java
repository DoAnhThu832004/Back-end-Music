package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.DownloadTicketResponse;
import com.devteria.identityservice.dto.response.OfflineSyncResponse;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.entity.DownloadedSong;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.entity.User;
import com.devteria.identityservice.enums.Status;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.repository.*;
import com.cloudinary.Cloudinary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Vé tải (app tải thẳng từ CDN) và đồng bộ danh sách bài offline.
 */
class SongOfflineDownloadTest {

    private SongRepository songRepository;
    private DownloadedSongRepository downloadedSongRepository;
    private SongService songService;
    private User user;

    @BeforeEach
    void setUp() {
        songRepository = mock(SongRepository.class);
        downloadedSongRepository = mock(DownloadedSongRepository.class);
        UserRepository userRepository = mock(UserRepository.class);
        songService = new SongService(songRepository, mock(YearService.class), mock(Cloudinary.class),
                mock(FavoriteRepository.class), userRepository, downloadedSongRepository, mock(GenreRepository.class),
                mock(UserInteractionRepository.class), mock(AiSongEnrichmentService.class), mock(AdminAuditService.class));

        user = new User();
        user.setId("u-1");
        user.setUsername("thu");
        when(userRepository.findByUsername("thu")).thenReturn(Optional.of(user));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "thu", "x", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Vé tải trả link CDN và ghi nhận lượt tải đúng một lần")
    void issuesTicketWithCdnUrlAndRecordsDownloadOnce() {
        Song song = song("s-1", Status.PUBLISHED, null);
        when(songRepository.findById("s-1")).thenReturn(Optional.of(song));
        when(downloadedSongRepository.existsByUserAndSong(user, song)).thenReturn(false, true);

        DownloadTicketResponse ticket = songService.issueDownloadTicket("s-1");
        songService.issueDownloadTicket("s-1");

        assertThat(ticket.getUrl()).isEqualTo("https://res.cloudinary.com/demo/video/upload/s-1.mp3");
        assertThat(ticket.getMimeType()).isEqualTo("audio/mpeg");
        verify(downloadedSongRepository, times(1)).save(any(DownloadedSong.class));
    }

    @Test
    @DisplayName("Bài đã xóa mềm hoặc bị chặn thì không cấp vé tải")
    void refusesDeletedOrBlockedSongs() {
        when(songRepository.findById("s-del")).thenReturn(Optional.of(song("s-del", Status.PUBLISHED, LocalDateTime.now())));
        when(songRepository.findById("s-blk")).thenReturn(Optional.of(song("s-blk", Status.BLOCKED, null)));

        assertThatThrownBy(() -> songService.issueDownloadTicket("s-del"))
                .isInstanceOf(AppException.class).hasFieldOrPropertyWithValue("errorCode", ErrorCode.SONG_NOT_EXISTED);
        assertThatThrownBy(() -> songService.issueDownloadTicket("s-blk"))
                .isInstanceOf(AppException.class).hasFieldOrPropertyWithValue("errorCode", ErrorCode.SONG_NOT_EXISTED);
        verify(downloadedSongRepository, never()).save(any());
    }

    @Test
    @DisplayName("Đồng bộ offline: bài còn thì trả metadata, bài bị xóa / chặn / mất thì báo xóa")
    void syncSplitsAvailableAndRemoved() {
        when(songRepository.findWithDetailsByIdIn(any())).thenReturn(List.of(
                song("ok", Status.PUBLISHED, null),
                song("deleted", Status.PUBLISHED, LocalDateTime.now()),
                song("blocked", Status.BLOCKED, null)));

        OfflineSyncResponse result = songService.syncOfflineSongs(List.of("ok", "deleted", "blocked", "gone", "ok"));

        assertThat(result.getAvailableSongs()).extracting(SongResponse::getId).containsExactly("ok");
        assertThat(result.getRemovedSongIds()).containsExactly("deleted", "blocked", "gone");
    }

    private static Song song(String id, Status status, LocalDateTime deletedAt) {
        Song song = new Song();
        song.setId(id);
        song.setName("Bài " + id);
        song.setStatus(status);
        song.setDeletedAt(deletedAt);
        song.setAudioUrl("https://res.cloudinary.com/demo/video/upload/" + id + ".mp3");
        song.setArtists(new HashSet<>());
        song.setGenres(new HashSet<>());
        return song;
    }
}
