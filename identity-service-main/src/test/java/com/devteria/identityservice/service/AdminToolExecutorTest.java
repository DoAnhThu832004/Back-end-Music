package com.devteria.identityservice.service;

import com.devteria.identityservice.entity.AdminActionProposal;
import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.enums.ActionType;
import com.devteria.identityservice.enums.ProposalStatus;
import com.devteria.identityservice.enums.Status;
import com.devteria.identityservice.repository.AdminActionProposalRepository;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.FavoriteRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminToolExecutorTest {

    @Mock
    private SongRepository songRepository;

    @Mock
    private GenreRepository genreRepository;

    @Mock
    private ArtistRepository artistRepository;

    @Mock
    private AdminActionProposalRepository proposalRepository;

    @Mock
    private FavoriteRepository favoriteRepository;

    @Mock
    private DisambiguationContextService disambiguationContextService;

    private ObjectMapper objectMapper;
    private AdminToolExecutor executor;

    @Mock
    private CatalogStewardService catalogStewardService;

    private static final String ADMIN_USER = "admin_minh";

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        executor = new AdminToolExecutor(
                songRepository,
                genreRepository,
                artistRepository,
                proposalRepository,
                favoriteRepository,
                disambiguationContextService,
                objectMapper,
                catalogStewardService
        );
    }

    @Test
    @DisplayName("Tool: admin_search_songs - Tìm kiếm bài hát theo từ khóa và chuẩn hóa Tiếng Việt")
    void testSearchSongs() {
        Song song = new Song();
        song.setId("song-1");
        song.setName("Nơi Này Có Anh");
        song.setStatus(Status.PUBLISHED);
        song.setPlayCount(1000L);

        when(songRepository.searchSongsAdmin(eq("Nơi Này"), eq("noi nay"), any(PageRequest.class)))
                .thenReturn(List.of(song));

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_SEARCH_SONGS,
                Map.of("query", "Nơi Này", "limit", 5),
                ADMIN_USER
        );

        assertNotNull(output);
        assertTrue(output.textResult().contains("1 bài hát"));
        assertNotNull(output.readOnlyData());
    }

    @Test
    @DisplayName("Tool: admin_list_genres - Liệt kê danh sách thể loại")
    void testListGenres() {
        Genre g1 = new Genre("genre-1", "pop", "Pop");
        Genre g2 = new Genre("genre-2", "ballad", "Ballad");

        when(genreRepository.findAll()).thenReturn(List.of(g1, g2));

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_LIST_GENRES,
                Map.of(),
                ADMIN_USER
        );

        assertNotNull(output);
        assertTrue(output.textResult().contains("2 thể loại"));
        assertNotNull(output.readOnlyData());
    }

    @Test
    @DisplayName("Tool: admin_draft_song - Thành công tạo đề xuất CREATE_SONG")
    void testDraftSong_Success() {
        Genre genre = new Genre("genre-pop", "pop", "Pop");
        Artist artist = new Artist();
        artist.setId("artist-mtp");
        artist.setName("Sơn Tùng M-TP");

        when(genreRepository.findByNameIgnoreCase("Pop")).thenReturn(List.of(genre));
        when(artistRepository.findByNameIgnoreCase("Sơn Tùng M-TP")).thenReturn(List.of(artist));

        AdminActionProposal mockSaved = AdminActionProposal.builder()
                .id("prop-draft-1")
                .adminUsername(ADMIN_USER)
                .actionType(ActionType.CREATE_SONG)
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        when(proposalRepository.save(any(AdminActionProposal.class))).thenReturn(mockSaved);

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_DRAFT_SONG,
                Map.of(
                        "name", "Cơn Mưa Ngang Qua",
                        "genreName", "Pop",
                        "artistNames", List.of("Sơn Tùng M-TP"),
                        "description", "Ca khúc debut nổi tiếng"
                ),
                ADMIN_USER
        );

        assertNotNull(output.actionCard());
        assertEquals("prop-draft-1", output.actionCard().getProposalId());
        assertEquals("CREATE_SONG", output.actionCard().getActionType());
        assertTrue(output.actionCard().isRequiresUpload());
        assertTrue(output.textResult().contains("Cơn Mưa Ngang Qua"));
        verify(proposalRepository, times(1)).save(any(AdminActionProposal.class));
    }

    @Test
    @DisplayName("Tool: admin_draft_song - Thất bại khi nghệ sĩ chưa có trong hệ thống")
    void testDraftSong_ArtistNotFound() {
        Genre genre = new Genre("genre-pop", "pop", "Pop");
        when(genreRepository.findByNameIgnoreCase("Pop")).thenReturn(List.of(genre));
        when(artistRepository.findByNameIgnoreCase("Nghệ Sĩ Lạ")).thenReturn(List.of());
        when(artistRepository.findByNameNormalized("nghe si la")).thenReturn(List.of());

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_DRAFT_SONG,
                Map.of(
                        "name", "Bài Hát Mới",
                        "genreName", "Pop",
                        "artistNames", List.of("Nghệ Sĩ Lạ")
                ),
                ADMIN_USER
        );

        assertNull(output.actionCard());
        assertTrue(output.textResult().contains("chưa có trong hệ thống"));
        verify(proposalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Tool: admin_draft_song - Chặn khi nghệ sĩ trùng tên (Collision Guardrail)")
    void testDraftSong_ArtistCollision() {
        Genre genre = new Genre("genre-pop", "pop", "Pop");
        Artist a1 = new Artist("a-1", "Đức Phúc", "Desc 1", "");
        Artist a2 = new Artist("a-2", "Duc Phuc", "Desc 2", "");

        when(genreRepository.findByNameIgnoreCase("Pop")).thenReturn(List.of(genre));
        when(artistRepository.findByNameIgnoreCase("Đức Phúc")).thenReturn(List.of(a1, a2));

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_DRAFT_SONG,
                Map.of(
                        "name", "Hết Thương Cạn Nhớ",
                        "genreName", "Pop",
                        "artistNames", List.of("Đức Phúc")
                ),
                ADMIN_USER
        );

        assertNull(output.actionCard());
        assertTrue(output.textResult().contains("Phát hiện 2 nghệ sĩ"));
        verify(proposalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Tool: admin_preview_update_song - Phát hiện trùng tên (Disambiguation Card)")
    void testPreviewUpdateSong_AmbiguousMatch() {
        Song s1 = new Song();
        s1.setId("song-1");
        s1.setName("Mưa");
        s1.setStatus(Status.PUBLISHED);
        s1.setPlayCount(500L);

        Song s2 = new Song();
        s2.setId("song-2");
        s2.setName("Mưa");
        s2.setStatus(Status.PUBLISHED);
        s2.setPlayCount(1200L);

        when(songRepository.findById("Mưa")).thenReturn(Optional.empty());
        when(songRepository.findByNameIgnoreCase("Mưa")).thenReturn(List.of(s1, s2));

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_PREVIEW_UPDATE_SONG,
                Map.of("songIdentifier", "Mưa", "description", "Mô tả mới"),
                ADMIN_USER
        );

        assertNull(output.actionCard());
        assertNotNull(output.disambiguationCard());
        assertEquals("AMBIGUOUS_MATCH", output.disambiguationCard().getActionType());
        assertEquals(2, output.disambiguationCard().getCandidates().size());
        assertTrue(output.textResult().contains("bài hát"));
        verify(proposalRepository, never()).save(any());
        verify(disambiguationContextService).saveContext(anyString(), eq(ADMIN_USER), eq(ActionType.UPDATE_SONG), any(), any(), isNull());
    }

    @Test
    @DisplayName("Tool: admin_preview_update_song - Khớp mờ luôn kích hoạt DisambiguationCard kể cả khi chỉ có 1 bài khớp")
    void testPreviewUpdateSong_FuzzyMatchSingleSong_TriggersDisambiguation() {
        Song song = new Song();
        song.setId("song-rain-1");
        song.setName("Cơn Mưa Ngang Qua");
        song.setStatus(Status.PUBLISHED);
        song.setPlayCount(3000L);

        when(songRepository.findById("mưa")).thenReturn(Optional.empty());
        when(songRepository.findByNameIgnoreCase("mưa")).thenReturn(List.of());
        when(songRepository.findByNameNormalized("mua")).thenReturn(List.of());
        when(songRepository.findByNameNormalizedContaining(eq("mua"), any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of(song)));

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_PREVIEW_UPDATE_SONG,
                Map.of("songIdentifier", "mưa", "description", "Cập nhật mô tả"),
                ADMIN_USER
        );

        assertNull(output.actionCard());
        assertNotNull(output.disambiguationCard());
        assertEquals(1, output.disambiguationCard().getCandidates().size());
        assertTrue(output.disambiguationCard().getTitle().contains("khớp gần đúng"));
        verify(proposalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Tool: admin_request_delete_song - Tạo đề xuất DELETE_SONG kèm cảnh báo")
    void testRequestDeleteSong_Success() {
        Song song = new Song();
        song.setId("song-del-1");
        song.setName("Lạc Trôi");
        song.setStatus(Status.PUBLISHED);
        song.setPlayCount(5000L);

        when(songRepository.findById("song-del-1")).thenReturn(Optional.of(song));
        when(favoriteRepository.findAllBySong(song)).thenReturn(List.of());

        AdminActionProposal mockSaved = AdminActionProposal.builder()
                .id("prop-del-1")
                .adminUsername(ADMIN_USER)
                .actionType(ActionType.DELETE_SONG)
                .status(ProposalStatus.PENDING)
                .expiresAt(LocalDateTime.now().plusMinutes(10))
                .build();

        when(proposalRepository.save(any(AdminActionProposal.class))).thenReturn(mockSaved);

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_REQUEST_DELETE_SONG,
                Map.of("songIdentifier", "song-del-1", "reason", "Bản quyền hết hạn"),
                ADMIN_USER
        );

        assertNotNull(output.actionCard());
        assertEquals("prop-del-1", output.actionCard().getProposalId());
        assertEquals("DELETE_SONG", output.actionCard().getActionType());
        assertFalse(output.actionCard().isRequiresUpload());
        assertTrue(output.textResult().contains("đề xuất xóa mềm"));
    }

    @Test
    @DisplayName("Tool: admin_batch_update_genre - Chặn khi vượt quá trần 50 bài (Ceiling Check)")
    void testBatchUpdateGenre_CeilingCheckExceeded() {
        Genre g1 = new Genre("g-old", "old_pop", "Old Pop");
        Genre g2 = new Genre("g-new", "modern_pop", "Modern Pop");

        when(genreRepository.findByNameIgnoreCase("Old Pop")).thenReturn(List.of(g1));
        when(genreRepository.findByNameIgnoreCase("Modern Pop")).thenReturn(List.of(g2));
        when(songRepository.countByGenres_IdAndDeletedAtIsNull("g-old")).thenReturn(60L);

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_BATCH_UPDATE_GENRE,
                Map.of("currentGenreName", "Old Pop", "targetGenreName", "Modern Pop"),
                ADMIN_USER
        );

        assertNull(output.actionCard());
        assertTrue(output.textResult().contains("vượt quá giới hạn trần an toàn là 50 bài"));
        verify(proposalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Tool: admin_batch_update_genre - Chặn khi thể loại nguồn và đích trùng nhau")
    void testBatchUpdateGenre_SameSourceAndTarget_Rejected() {
        Genre g1 = new Genre("g-pop", "pop", "Pop");

        when(genreRepository.findByNameIgnoreCase("Pop")).thenReturn(List.of(g1));

        var output = executor.execute(
                AdminToolDeclarationFactory.TOOL_BATCH_UPDATE_GENRE,
                Map.of("currentGenreName", "Pop", "targetGenreName", "Pop"),
                ADMIN_USER
        );

        assertNull(output.actionCard());
        assertTrue(output.textResult().contains("trùng nhau"));
        verify(proposalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Tool: admin_run_catalog_cleanup - trả thẻ duyệt hàng loạt; lô rỗng thì chỉ trả lời bằng chữ")
    void testRunCatalogCleanup() {
        when(catalogStewardService.scan(ADMIN_USER, 5)).thenReturn(com.devteria.identityservice.dto.response.AdminActionCardDto.builder()
                .actionType("CATALOG_CLEANUP_BATCH").batchId("batch-1").summary("Tìm thấy 2 việc cần làm.")
                .warnings(List.of("Nghệ sĩ có thể bị trùng: A / A.")).build());

        AdminToolExecutor.ToolExecutionOutput output = executor.execute(
                AdminToolDeclarationFactory.TOOL_RUN_CATALOG_CLEANUP, Map.of("limit", 5), ADMIN_USER);

        assertNotNull(output.actionCard());
        assertEquals("batch-1", output.actionCard().getBatchId());
        assertTrue(output.textResult().contains("Tìm thấy 2 việc cần làm.") && output.textResult().contains("Nghệ sĩ có thể bị trùng"));

        when(catalogStewardService.scan(ADMIN_USER, null)).thenReturn(com.devteria.identityservice.dto.response.AdminActionCardDto.builder()
                .actionType("CATALOG_CLEANUP_BATCH").summary("Không tìm thấy lỗi dữ liệu nào.").build());
        AdminToolExecutor.ToolExecutionOutput empty = executor.execute(
                AdminToolDeclarationFactory.TOOL_RUN_CATALOG_CLEANUP, Map.of(), ADMIN_USER);
        assertNull(empty.actionCard());
    }
}
