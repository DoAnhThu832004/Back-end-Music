package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.SongAiEnrichmentDto;
import com.devteria.identityservice.dto.response.SongMetadataSuggestionResponse;
import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiSongEnrichmentSuggestionTest {

    private GenreRepository genreRepository;
    private ArtistRepository artistRepository;
    private GeminiClientService geminiClientService;
    private AiSongEnrichmentService service;
    private Genre ballad;
    private Genre pop;

    @BeforeEach
    void setUp() {
        genreRepository = mock(GenreRepository.class);
        artistRepository = mock(ArtistRepository.class);
        geminiClientService = mock(GeminiClientService.class);
        service = new AiSongEnrichmentService(mock(SongRepository.class), genreRepository, artistRepository,
                geminiClientService, mock(SongEmbeddingService.class));

        ballad = genre("g-ballad", "Ballad");
        pop = genre("g-pop", "Pop");
        when(genreRepository.findAll()).thenReturn(List.of(ballad, pop));
        when(artistRepository.findByNameNormalized(anyString())).thenReturn(List.of());
        when(artistRepository.findByNameIgnoreCase(anyString())).thenReturn(List.of());
        when(artistRepository.findByNameNormalizedContaining(anyString())).thenReturn(List.of());
    }

    @Test
    @DisplayName("Làm sạch tên file: bỏ đuôi, (Official MV), [Lyrics], gạch dưới")
    void cleansFileNames() {
        assertThat(AiSongEnrichmentService.cleanTitle("C:\\nhac\\Son_Tung_M-TP - Lac Troi (Official MV).mp3"))
                .isEqualTo("Son Tung M-TP - Lac Troi");
        assertThat(AiSongEnrichmentService.cleanTitle("Vũ. – Bước Qua Nhau [Lyrics Video].flac"))
                .isEqualTo("Vũ. - Bước Qua Nhau");
        assertThat(AiSongEnrichmentService.splitArtists("Đen ft. MIN & JustaTee"))
                .containsExactly("Đen", "MIN", "JustaTee");
        assertThat(AiSongEnrichmentService.compactKey("Sơn Tùng M-TP"))
                .isEqualTo(AiSongEnrichmentService.compactKey("son tung mtp"));
    }

    @Test
    @DisplayName("Gợi ý bài mới: tách 'Nghệ sĩ - Tên bài', khớp nghệ sĩ theo khóa rút gọn, thể loại phải có trong DB")
    void suggestsMetadataForNewSong() {
        Artist sonTung = artist("a-1", "Sơn Tùng M-TP");
        when(artistRepository.findByNameNormalizedContaining("son")).thenReturn(List.of(sonTung));
        when(geminiClientService.generateStructuredOutput(anyString(), anyString(), any(), eq(SongAiEnrichmentDto.class)))
                .thenReturn(Optional.of(new SongAiEnrichmentDto("Bản pop ballad da diết.", List.of("Ballad", "K-Pop không có"), List.of("Buồn"))));

        SongMetadataSuggestionResponse result = service.suggestForNewSong("Son Tung MTP - Lạc Trôi (Official MV).mp3", null);

        assertThat(result.getName()).isEqualTo("Lạc Trôi");
        assertThat(result.getArtists()).extracting(SongMetadataSuggestionResponse.ArtistRef::getId).containsExactly("a-1");
        assertThat(result.getUnmatchedArtistNames()).isEmpty();
        assertThat(result.getGenreIds()).containsExactly("g-ballad"); // thể loại ngoài DB bị loại
        assertThat(result.getDescription()).isEqualTo("Bản pop ballad da diết.");
        assertThat(result.isAiAvailable()).isTrue();
    }

    @Test
    @DisplayName("Gemini lỗi -> vẫn trả phần tách tên, báo nghệ sĩ chưa có trong DB (fail-open)")
    void failsOpenWhenGeminiUnavailable() {
        when(geminiClientService.generateStructuredOutput(anyString(), anyString(), any(), eq(SongAiEnrichmentDto.class)))
                .thenReturn(Optional.empty());

        SongMetadataSuggestionResponse result = service.suggestForNewSong("Nghệ Sĩ Mới - Bài Hát Mới.mp3", null);

        assertThat(result.getName()).isEqualTo("Bài Hát Mới");
        assertThat(result.getUnmatchedArtistNames()).containsExactly("Nghệ Sĩ Mới");
        assertThat(result.getDescription()).isNull();
        assertThat(result.isAiAvailable()).isFalse();
    }

    @Test
    @DisplayName("Gợi ý theo lô: MỘT lần gọi Gemini cho cả lô, bỏ ID lạ do model bịa")
    void batchSuggestionUsesOneCallAndDropsUnknownIds() {
        Song s1 = song("s-1", "Bài Một");
        Song s2 = song("s-2", "Bài Hai");
        when(geminiClientService.generateStructuredOutput(anyString(), anyString(), any(), eq(AiSongEnrichmentService.BatchEnvelope.class)))
                .thenReturn(Optional.of(new AiSongEnrichmentService.BatchEnvelope(List.of(
                        new AiSongEnrichmentService.BatchItem("s-1", "Mô tả một", List.of("Pop"), List.of()),
                        new AiSongEnrichmentService.BatchItem("id-bia", "???", List.of("Pop"), List.of())))));

        Map<String, AiSongEnrichmentService.SongMetadataSuggestion> result = service.suggestMetadataBatch(List.of(s1, s2));

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(geminiClientService, times(1)).generateStructuredOutput(prompt.capture(), anyString(), any(), eq(AiSongEnrichmentService.BatchEnvelope.class));
        assertThat(prompt.getValue()).contains("songId=s-1", "songId=s-2");
        assertThat(result).containsOnlyKeys("s-1");
        assertThat(result.get("s-1").genres()).containsExactly(pop);
    }

    private static Genre genre(String id, String name) {
        Genre genre = new Genre();
        genre.setId(id);
        genre.setName(name);
        return genre;
    }

    private static Artist artist(String id, String name) {
        Artist artist = new Artist();
        artist.setId(id);
        artist.setName(name);
        return artist;
    }

    private static Song song(String id, String name) {
        Song song = new Song();
        song.setId(id);
        song.setName(name);
        song.setArtists(new HashSet<>());
        song.setGenres(new HashSet<>());
        return song;
    }
}
