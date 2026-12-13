package com.devteria.identityservice.service;

import com.devteria.identityservice.dto.response.SongAiEnrichmentDto;
import com.devteria.identityservice.dto.response.SongMetadataSuggestionResponse;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.devteria.identityservice.util.VietnameseStringUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Làm giàu metadata bài hát bằng Gemini (structured output, thể loại bị ràng buộc theo enum trong DB).
 * - enrichSongMetadata: ghi thẳng vào bài (chạy ngầm sau upload, hoặc nút bấm thủ công của Admin).
 * - suggestMetadataBatch: CHỈ gợi ý (không ghi) cho nhiều bài trong MỘT lần gọi -> Catalog Steward tạo đề xuất.
 * - suggestForNewSong: gợi ý điền sẵn form "Thêm bài hát" từ tên bài / tên file.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AiSongEnrichmentService {

    static final int MAX_BATCH_SIZE = 15;

    private static final String SYSTEM_INSTRUCTION = """
            Bạn là chuyên gia phê bình và sản xuất âm nhạc.
            Phân tích thông tin bài hát và trả về:
            1. shortDescription: đoạn mô tả bằng tiếng Việt (50-80 từ) về phong cách, giai điệu, cảm xúc.
               Không bịa năm phát hành, giải thưởng hay số liệu không có trong dữ liệu đầu vào.
            2. suggestedGenres: 1-2 thể loại phù hợp nhất, chọn CHÍNH XÁC từ danh sách thể loại có sẵn.
            3. moods: 3-5 từ khóa tâm trạng (ví dụ: Vui tươi, Lãng mạn, Thư giãn, Sôi động, Buồn da diết).
            Nếu không đủ thông tin để chắc chắn, hãy viết mô tả trung tính, ngắn gọn thay vì đoán.
            """;

    /** Hậu tố hay gặp trong tên file tải về: "(Official MV)", "[Lyrics]", "Official Audio"... */
    private static final Pattern NOISE = Pattern.compile(
            "(?i)[\\(\\[](official|lyrics?|lyric video|mv|m/v|audio|video|visualizer|live|hd|4k)[^\\)\\]]*[\\)\\]]"
                    + "|\\b(official (music )?video|official audio|official mv|lyrics? video)\\b");
    private static final Pattern AUDIO_EXTENSION = Pattern.compile("(?i)\\.(mp3|m4a|wav|flac|aac|ogg)$");

    private final SongRepository songRepository;
    private final GenreRepository genreRepository;
    private final ArtistRepository artistRepository;
    private final GeminiClientService geminiClientService;
    private final SongEmbeddingService songEmbeddingService;

    /** Kết quả gợi ý (chưa ghi DB) cho một bài có sẵn. */
    public record SongMetadataSuggestion(String songId, String shortDescription, List<Genre> genres, List<String> moods) {}

    record BatchItem(String songId, String shortDescription, List<String> suggestedGenres, List<String> moods) {}

    record BatchEnvelope(List<BatchItem> items) {}

    /**
     * Chạy ngầm (@Async) trong thread pool riêng (aiTaskExecutor), không chặn luồng upload của Admin.
     */
    @Async("aiTaskExecutor")
    public void enrichSongMetadataAsync(String songId) {
        log.info("Bắt đầu làm giàu metadata ngầm cho songId: {}", songId);
        try {
            enrichSongMetadata(songId, false);
        } catch (Exception e) {
            log.warn("enrichSongMetadataAsync cho songId {} thất bại (fail-open): {}", songId, e.getMessage());
        }
    }

    /**
     * Làm giàu và GHI vào bài hát (dùng cho cả async sau upload lẫn nút bấm thủ công của Admin).
     */
    @Transactional
    public SongResponse enrichSongMetadata(String songId, boolean overwrite) {
        Song song = songRepository.findWithDetailsById(songId)
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));

        boolean hasDescription = song.getDescription() != null && !song.getDescription().isBlank();
        boolean hasGenres = song.getGenres() != null && !song.getGenres().isEmpty();

        if (!overwrite && hasDescription && hasGenres) {
            log.info("Bài hát [{}] đã có mô tả và thể loại. Bỏ qua làm giàu AI.", song.getName());
            return SongService.toSongResponse(song);
        }

        List<Genre> allGenres = genreRepository.findAll();
        Optional<SongAiEnrichmentDto> enrichmentOpt = geminiClientService.generateStructuredOutput(
                describeSong(song.getName(), artistNames(song), artistBios(song), allGenres),
                SYSTEM_INSTRUCTION,
                singleSchema(allGenres),
                SongAiEnrichmentDto.class);

        if (enrichmentOpt.isEmpty()) {
            log.warn("Không nhận được dữ liệu làm giàu từ Gemini cho bài [{}] (fail-open)", song.getName());
            return SongService.toSongResponse(song);
        }

        SongAiEnrichmentDto dto = enrichmentOpt.get();
        if ((overwrite || !hasDescription) && dto.shortDescription() != null && !dto.shortDescription().isBlank()) {
            song.setDescription(dto.shortDescription().trim());
        }
        List<Genre> matched = matchGenres(dto.suggestedGenres(), allGenres);
        if (!matched.isEmpty()) {
            Set<Genre> genres = song.getGenres() != null ? new HashSet<>(song.getGenres()) : new HashSet<>();
            genres.addAll(matched);
            song.setGenres(genres);
        }

        Song savedSong = songRepository.save(song);
        try {
            songEmbeddingService.syncSongEmbedding(savedSong);
        } catch (Exception e) {
            log.warn("Không thể đồng bộ SongEmbedding sau khi làm giàu: {}", e.getMessage());
        }
        log.info("Làm giàu AI hoàn tất cho bài [{}], số thể loại: {}",
                savedSong.getName(), savedSong.getGenres() != null ? savedSong.getGenres().size() : 0);
        return SongService.toSongResponse(savedSong);
    }

    /**
     * Gợi ý mô tả + thể loại cho NHIỀU bài trong MỘT lần gọi Gemini (nhanh và rẻ hơn gọi từng bài).
     * Không ghi DB. Bài nào model bỏ sót hoặc có ID lạ thì bị loại khỏi kết quả.
     */
    public Map<String, SongMetadataSuggestion> suggestMetadataBatch(List<Song> songs) {
        if (songs == null || songs.isEmpty()) {
            return Map.of();
        }
        List<Song> batch = songs.size() > MAX_BATCH_SIZE ? songs.subList(0, MAX_BATCH_SIZE) : songs;
        List<Genre> allGenres = genreRepository.findAll();

        StringBuilder prompt = new StringBuilder("Danh sách thể loại có sẵn trong hệ thống: ")
                .append(allGenres.stream().map(Genre::getName).toList())
                .append("\nHãy trả về một phần tử trong 'items' cho MỖI bài dưới đây, giữ nguyên songId:\n");
        for (Song song : batch) {
            prompt.append("- songId=").append(song.getId())
                    .append(" | Tên: \"").append(song.getName()).append('"')
                    .append(" | Nghệ sĩ: \"").append(artistNames(song)).append('"');
            String bios = artistBios(song);
            if (!bios.isBlank()) {
                prompt.append(" | Phong cách nghệ sĩ: \"").append(truncate(bios, 200)).append('"');
            }
            prompt.append('\n');
        }

        Optional<BatchEnvelope> result = geminiClientService.generateStructuredOutput(
                prompt.toString(), SYSTEM_INSTRUCTION, batchSchema(allGenres), BatchEnvelope.class);
        if (result.isEmpty() || result.get().items() == null) {
            log.warn("[Enrichment] Gemini không trả gợi ý cho lô {} bài (fail-open)", batch.size());
            return Map.of();
        }

        Set<String> requestedIds = batch.stream().map(Song::getId).collect(Collectors.toSet());
        Map<String, SongMetadataSuggestion> suggestions = new LinkedHashMap<>();
        for (BatchItem item : result.get().items()) {
            if (item == null || item.songId() == null || !requestedIds.contains(item.songId())) {
                continue; // Chống ảo giác ID: chỉ nhận đúng các bài đã gửi đi
            }
            suggestions.put(item.songId(), new SongMetadataSuggestion(
                    item.songId(),
                    item.shortDescription() != null ? item.shortDescription().trim() : null,
                    matchGenres(item.suggestedGenres(), allGenres),
                    item.moods() != null ? item.moods() : List.of()));
        }
        return suggestions;
    }

    /**
     * Gợi ý điền sẵn form "Thêm bài hát": tách tên bài / nghệ sĩ từ tên file (vd. "Sơn Tùng M-TP - Lạc Trôi (Official MV).mp3"),
     * khớp nghệ sĩ với DB theo tên chuẩn hóa, rồi xin Gemini mô tả + thể loại. Gemini lỗi thì vẫn trả phần tách tên (fail-open).
     */
    public SongMetadataSuggestionResponse suggestForNewSong(String rawInput, String artistHint) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new AppException(ErrorCode.INVALID_KEY);
        }
        String cleaned = cleanTitle(rawInput);
        String title = cleaned;
        List<String> artistCandidates = new ArrayList<>();
        if (artistHint != null && !artistHint.isBlank()) {
            artistCandidates.addAll(splitArtists(artistHint));
        }

        int dash = cleaned.indexOf(" - ");
        if (dash > 0) {
            String left = cleaned.substring(0, dash).trim();
            String right = cleaned.substring(dash + 3).trim();
            boolean leftIsArtist = !findArtists(splitArtists(left)).isEmpty();
            boolean rightIsArtist = !leftIsArtist && !findArtists(splitArtists(right)).isEmpty();
            // Quy ước phổ biến của tên file là "Nghệ sĩ - Tên bài"
            title = rightIsArtist ? left : right;
            if (artistCandidates.isEmpty()) {
                artistCandidates.addAll(splitArtists(rightIsArtist ? right : left));
            }
        }

        List<Artist> matchedArtists = findArtists(artistCandidates);
        Set<String> matchedKeys = matchedArtists.stream().map(a -> compactKey(a.getName())).collect(Collectors.toSet());
        List<String> unmatched = artistCandidates.stream()
                .filter(name -> !matchedKeys.contains(compactKey(name)))
                .toList();

        String artistLine = !matchedArtists.isEmpty()
                ? matchedArtists.stream().map(Artist::getName).collect(Collectors.joining(", "))
                : String.join(", ", artistCandidates);
        String bios = matchedArtists.stream().map(Artist::getDescription).filter(Objects::nonNull)
                .collect(Collectors.joining("; "));

        List<Genre> allGenres = genreRepository.findAll();
        SongMetadataSuggestionResponse.SongMetadataSuggestionResponseBuilder response = SongMetadataSuggestionResponse.builder()
                .name(title)
                .artists(matchedArtists.stream()
                        .map(a -> SongMetadataSuggestionResponse.ArtistRef.builder().id(a.getId()).name(a.getName()).build())
                        .toList())
                .unmatchedArtistNames(unmatched)
                .genreIds(List.of())
                .genreNames(List.of())
                .moods(List.of())
                .aiAvailable(false);

        Optional<SongAiEnrichmentDto> ai = geminiClientService.generateStructuredOutput(
                describeSong(title, artistLine.isBlank() ? "Chưa rõ" : artistLine, bios, allGenres),
                SYSTEM_INSTRUCTION,
                singleSchema(allGenres),
                SongAiEnrichmentDto.class);
        ai.ifPresent(dto -> {
            List<Genre> genres = matchGenres(dto.suggestedGenres(), allGenres);
            response.description(dto.shortDescription() != null ? dto.shortDescription().trim() : null)
                    .genreIds(genres.stream().map(Genre::getId).toList())
                    .genreNames(genres.stream().map(Genre::getName).toList())
                    .moods(dto.moods() != null ? dto.moods() : List.of())
                    .aiAvailable(true);
        });
        return response.build();
    }

    // ---------------- Tiện ích ----------------

    static String cleanTitle(String raw) {
        String s = raw.trim();
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        s = AUDIO_EXTENSION.matcher(s).replaceAll("");
        s = s.replace('_', ' ');
        s = NOISE.matcher(s).replaceAll("");
        s = s.replaceAll("\\s+[–—]\\s+", " - "); // gạch ngang dài -> " - "
        s = s.replaceAll("\\s{2,}", " ").trim();
        return s.replaceAll("^[-\\s]+|[-\\s]+$", "");
    }

    static List<String> splitArtists(String text) {
        return Arrays.stream(text.split("(?i)\\s*(,|&|\\bft\\b\\.?|\\bfeat\\b\\.?|\\bx\\b)\\s*"))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .distinct()
                .toList();
    }

    /** Khóa so khớp bỏ dấu, bỏ khoảng trắng và ký tự đặc biệt: "Sơn Tùng M-TP" == "son tung mtp". */
    public static String compactKey(String name) {
        if (name == null) {
            return "";
        }
        return VietnameseStringUtils.normalizeVietnamese(name).replaceAll("[^a-z0-9]", "");
    }

    private List<Artist> findArtists(List<String> names) {
        List<Artist> result = new ArrayList<>();
        for (String name : names) {
            String key = compactKey(name);
            if (key.isEmpty()) {
                continue;
            }
            List<Artist> found = artistRepository.findByNameNormalized(VietnameseStringUtils.normalizeVietnamese(name));
            if (found.isEmpty()) {
                found = artistRepository.findByNameIgnoreCase(name);
            }
            if (found.isEmpty()) {
                // Khớp theo khóa rút gọn để bắt các biến thể viết khác nhau ("MTP" / "M-TP")
                String firstWord = VietnameseStringUtils.normalizeVietnamese(name).split("\\s+")[0];
                found = artistRepository.findByNameNormalizedContaining(firstWord).stream()
                        .filter(a -> compactKey(a.getName()).equals(key))
                        .toList();
            }
            if (found.size() == 1) {
                Artist artist = found.get(0);
                if (result.stream().noneMatch(a -> a.getId().equals(artist.getId()))) {
                    result.add(artist);
                }
            }
        }
        return result;
    }

    private static List<Genre> matchGenres(List<String> suggested, List<Genre> allGenres) {
        if (suggested == null || suggested.isEmpty()) {
            return List.of();
        }
        List<Genre> matched = new ArrayList<>();
        for (String name : suggested) {
            if (name == null) {
                continue;
            }
            allGenres.stream()
                    .filter(g -> g.getName() != null && g.getName().equalsIgnoreCase(name.trim()))
                    .findFirst()
                    .filter(g -> !matched.contains(g))
                    .ifPresent(matched::add);
        }
        return matched;
    }

    private static String describeSong(String name, String artists, String bios, List<Genre> allGenres) {
        return """
                Tên bài hát: "%s"
                Nghệ sĩ thể hiện: "%s"
                Tiểu sử / phong cách nghệ sĩ: "%s"
                Danh sách thể loại có sẵn trong hệ thống: %s
                """.formatted(name, artists, truncate(bios, 400), allGenres.stream().map(Genre::getName).toList());
    }

    private static String artistNames(Song song) {
        if (song.getArtists() == null || song.getArtists().isEmpty()) {
            return "Chưa rõ";
        }
        return song.getArtists().stream().map(Artist::getName).collect(Collectors.joining(", "));
    }

    private static String artistBios(Song song) {
        if (song.getArtists() == null) {
            return "";
        }
        return song.getArtists().stream().map(Artist::getDescription).filter(Objects::nonNull)
                .collect(Collectors.joining("; "));
    }

    private static String truncate(String text, int max) {
        return text == null ? "" : (text.length() > max ? text.substring(0, max) + "..." : text);
    }

    private static Map<String, Object> genreItemsSchema(List<Genre> allGenres) {
        Map<String, Object> genreItems = new LinkedHashMap<>();
        genreItems.put("type", "STRING");
        List<String> names = allGenres.stream().map(Genre::getName).filter(Objects::nonNull).toList();
        if (!names.isEmpty()) {
            genreItems.put("enum", names);
        }
        return genreItems;
    }

    private static Map<String, Object> singleSchema(List<Genre> allGenres) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("shortDescription", Map.of("type", "STRING"));
        properties.put("suggestedGenres", Map.of("type", "ARRAY", "items", genreItemsSchema(allGenres)));
        properties.put("moods", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        return Map.of(
                "type", "OBJECT",
                "properties", properties,
                "required", List.of("shortDescription", "suggestedGenres", "moods"));
    }

    private static Map<String, Object> batchSchema(List<Genre> allGenres) {
        Map<String, Object> itemProps = new LinkedHashMap<>();
        itemProps.put("songId", Map.of("type", "STRING"));
        itemProps.put("shortDescription", Map.of("type", "STRING"));
        itemProps.put("suggestedGenres", Map.of("type", "ARRAY", "items", genreItemsSchema(allGenres)));
        itemProps.put("moods", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        Map<String, Object> item = Map.of(
                "type", "OBJECT",
                "properties", itemProps,
                "required", List.of("songId", "shortDescription", "suggestedGenres"));
        return Map.of(
                "type", "OBJECT",
                "properties", Map.of("items", Map.of("type", "ARRAY", "items", item)),
                "required", List.of("items"));
    }
}
