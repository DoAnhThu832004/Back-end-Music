package com.devteria.identityservice.service;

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
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Catalog Steward trên H2 (chế độ MySQL) với repository thật: kiểm tra luôn các câu query tìm bài trùng / thiếu metadata.
 * Gemini (AiSongEnrichmentService) được giả lập.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(locations = "/test.properties",
        properties = "spring.datasource.url=jdbc:h2:mem:stewarddb;MODE=MYSQL;NON_KEYWORDS=USER,VALUE")
@Import({CatalogStewardService.class, CatalogStewardServiceTest.Config.class})
class CatalogStewardServiceTest {

    static final Instant NOW = Instant.parse("2026-12-13T08:00:00Z");

    @TestConfiguration
    static class Config {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired private CatalogStewardService steward;
    @Autowired private SongRepository songRepository;
    @Autowired private ArtistRepository artistRepository;
    @Autowired private GenreRepository genreRepository;
    @Autowired private AdminActionProposalRepository proposalRepository;
    @Autowired private ObjectMapper objectMapper;

    @MockBean private AiSongEnrichmentService enrichmentService;
    @MockBean private ProposalTransactionHelper transactionHelper;

    private Genre pop;
    private Genre ballad;
    private Song original;
    private Song duplicate;
    private Song cover;
    private Song deletedCopy;
    private Song missingAll;
    private Song missingGenreOnly;

    @BeforeEach
    void setUp() {
        pop = genre("Pop");
        ballad = genre("Ballad");

        original = song("Lạc Trôi", 100L, pop, "Bản gốc");
        duplicate = song("Lạc Trôi", 5L, pop, null);              // trùng tên + trùng nghệ sĩ, ít lượt nghe hơn
        cover = song("lạc trôi", 0L, ballad, "Bản cover");        // cùng tên nhưng KHÁC nghệ sĩ -> không phải trùng
        deletedCopy = song("Lạc Trôi", 1L, pop, "Đã xóa");
        deletedCopy.setDeletedAt(LocalDateTime.now());
        missingAll = song("Bài Thiếu", 0L, null, null);
        missingGenreOnly = song("Bài Có Mô Tả", 0L, null, "Mô tả admin đã viết");
        songRepository.saveAll(List.of(original, duplicate, cover, deletedCopy, missingAll, missingGenreOnly));

        artist("Sơn Tùng M-TP", original, duplicate, deletedCopy, missingAll);
        artist("Sơn Tùng MTP");                                    // biến thể viết lệch -> chỉ cảnh báo
        artist("Mỹ Tâm", cover, missingGenreOnly);

        when(enrichmentService.suggestMetadataBatch(anyList())).thenAnswer(inv -> {
            Map<String, AiSongEnrichmentService.SongMetadataSuggestion> map = new HashMap<>();
            map.put(missingAll.getId(), new AiSongEnrichmentService.SongMetadataSuggestion(
                    missingAll.getId(), "Mô tả do AI viết", List.of(ballad), List.of("Buồn")));
            map.put(missingGenreOnly.getId(), new AiSongEnrichmentService.SongMetadataSuggestion(
                    missingGenreOnly.getId(), "Mô tả AI KHÔNG được ghi đè", List.of(pop), List.of()));
            return map;
        });
    }

    @Test
    @DisplayName("Quét kho: một lô gồm xóa bản trùng + bổ sung metadata, cảnh báo nghệ sĩ viết lệch")
    void scanBuildsOneReviewableBatch() throws Exception {
        AdminActionCardDto card = steward.scan("admin_minh", 10);

        assertThat(card.getActionType()).isEqualTo(CatalogStewardService.CARD_ACTION_TYPE);
        assertThat(card.getBatchId()).isNotBlank();
        assertThat(card.getBatchItems()).hasSize(3);

        CatalogCleanupItemDto delete = only(card, ActionType.DELETE_SONG);
        assertThat(delete.getSongId()).isEqualTo(duplicate.getId());
        assertThat(delete.getIssue()).isEqualTo(CatalogStewardService.ISSUE_DUPLICATE);

        assertThat(card.getBatchItems()).filteredOn(i -> i.getActionType().equals("UPDATE_SONG"))
                .extracting(CatalogCleanupItemDto::getSongId)
                .containsExactlyInAnyOrder(missingAll.getId(), missingGenreOnly.getId());

        // Mọi đề xuất trong lô: PENDING, cùng batchId, sống 24 giờ, thuộc đúng admin
        List<AdminActionProposal> saved = proposalRepository.findAllByBatchIdAndAdminUsernameOrderByCreatedAtAsc(card.getBatchId(), "admin_minh");
        assertThat(saved).hasSize(3).allSatisfy(p -> {
            assertThat(p.getStatus()).isEqualTo(ProposalStatus.PENDING);
            assertThat(p.getExpiresAt()).isEqualTo(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).plusHours(24));
        });

        assertThat(card.getWarnings()).anyMatch(w -> w.contains("Sơn Tùng M-TP") && w.contains("Sơn Tùng MTP"));
    }

    @Test
    @DisplayName("Chỉ điền chỗ trống: không ghi đè mô tả Admin đã viết, có hash chống dữ liệu cũ")
    void metadataProposalsOnlyFillBlanks() throws Exception {
        AdminActionCardDto card = steward.scan("admin_minh", 10);

        SongUpdatePayload keepDescription = payloadFor(card, missingGenreOnly);
        assertThat(keepDescription.getDescription()).isEqualTo("Mô tả admin đã viết");
        assertThat(keepDescription.getGenreId()).isEqualTo(pop.getId());
        assertThat(keepDescription.getOriginalContentHash()).isNotBlank();

        SongUpdatePayload fillBoth = payloadFor(card, missingAll);
        assertThat(fillBoth.getDescription()).isEqualTo("Mô tả do AI viết");
        assertThat(fillBoth.getGenreId()).isEqualTo(ballad.getId());
    }

    @Test
    @DisplayName("Bài đã đề xuất xóa vì trùng không bị gửi cho AI làm giàu nữa")
    void duplicatesAreNotEnriched() {
        steward.scan("admin_minh", 10);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Song>> sent = ArgumentCaptor.forClass(List.class);
        verify(enrichmentService).suggestMetadataBatch(sent.capture());
        assertThat(sent.getValue()).extracting(Song::getId)
                .contains(missingAll.getId(), missingGenreOnly.getId())
                .doesNotContain(duplicate.getId(), deletedCopy.getId());
    }

    @Test
    @DisplayName("Quét lại: hủy các đề xuất còn chờ của lô cũ trước khi tạo lô mới")
    void rescanCancelsPreviousPendingBatch() {
        AdminActionCardDto first = steward.scan("admin_minh", 10);
        when(transactionHelper.markCancelledIfPending(anyString(), eq("admin_minh"), anyString())).thenReturn(1);

        AdminActionCardDto second = steward.scan("admin_minh", 10);

        verify(transactionHelper, times(3)).markCancelledIfPending(anyString(), eq("admin_minh"), anyString());
        assertThat(second.getBatchId()).isNotEqualTo(first.getBatchId());
        assertThat(second.getWarnings()).anyMatch(w -> w.contains("Đã hủy 3 đề xuất"));
    }

    // ---------------- Dữ liệu ----------------

    private SongUpdatePayload payloadFor(AdminActionCardDto card, Song song) throws Exception {
        String proposalId = card.getBatchItems().stream()
                .filter(i -> song.getId().equals(i.getSongId()))
                .findFirst().orElseThrow().getProposalId();
        return objectMapper.readValue(proposalRepository.findById(proposalId).orElseThrow().getFrozenPayloadJson(),
                SongUpdatePayload.class);
    }

    private static CatalogCleanupItemDto only(AdminActionCardDto card, ActionType type) {
        List<CatalogCleanupItemDto> items = card.getBatchItems().stream()
                .filter(i -> i.getActionType().equals(type.name())).toList();
        assertThat(items).hasSize(1);
        return items.get(0);
    }

    private Genre genre(String name) {
        Genre genre = new Genre();
        genre.setName(name);
        return genreRepository.save(genre);
    }

    private Song song(String name, Long plays, Genre genre, String description) {
        Song song = new Song();
        song.setName(name);
        song.setPlayCount(plays);
        song.setDescription(description);
        song.setGenres(genre == null ? new HashSet<>() : new HashSet<>(Set.of(genre)));
        song.setArtists(new HashSet<>());
        return song;
    }

    private void artist(String name, Song... songs) {
        Artist artist = new Artist();
        artist.setName(name);
        artist.setSong(new HashSet<>(Arrays.asList(songs)));
        artistRepository.save(artist);
        for (Song song : songs) {
            song.getArtists().add(artist);
        }
    }
}
