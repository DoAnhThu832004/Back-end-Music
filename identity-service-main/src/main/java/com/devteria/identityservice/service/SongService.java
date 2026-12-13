package com.devteria.identityservice.service;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.devteria.identityservice.dto.request.SongCreationRequest;
import com.devteria.identityservice.dto.request.SongUpdateRequest;
import com.devteria.identityservice.dto.response.PageResponse;
import com.devteria.identityservice.dto.response.SongAuditSnapshotDto;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.entity.*;
import com.devteria.identityservice.enums.SongType;
import com.devteria.identityservice.enums.Status;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import com.devteria.identityservice.mapper.PagingMapper;
import com.devteria.identityservice.repository.DownloadedSongRepository;
import com.devteria.identityservice.repository.FavoriteRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.devteria.identityservice.repository.UserRepository;
import org.hibernate.mapping.Collection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import org.springframework.data.domain.Pageable;
import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;

@Service
public class SongService {
    private final SongRepository songRepository;
    private final YearService yearService;
    private final Cloudinary cloudinary;
    private final FavoriteRepository favoriteRepository;
    private final UserRepository userRepository;
    private final DownloadedSongRepository downloadedSongRepository;
    private final GenreRepository genreRepository;
    private final com.devteria.identityservice.repository.UserInteractionRepository userInteractionRepository;
    private final AiSongEnrichmentService aiSongEnrichmentService;
    private final AdminAuditService adminAuditService;

    public SongService(SongRepository songRepository, YearService yearService, Cloudinary cloudinary, FavoriteRepository favoriteRepository, UserRepository userRepository, DownloadedSongRepository downloadedSongRepository, GenreRepository genreRepository, com.devteria.identityservice.repository.UserInteractionRepository userInteractionRepository, AiSongEnrichmentService aiSongEnrichmentService, AdminAuditService adminAuditService) {
        this.adminAuditService = adminAuditService;
        this.songRepository = songRepository;
        this.yearService = yearService;
        this.cloudinary = cloudinary;
        this.favoriteRepository = favoriteRepository;
        this.userRepository = userRepository;
        this.downloadedSongRepository = downloadedSongRepository;
        this.genreRepository = genreRepository;
        this.userInteractionRepository = userInteractionRepository;
        this.aiSongEnrichmentService = aiSongEnrichmentService;
    }

    @Transactional
    public SongResponse createSong(SongCreationRequest request) {
        Song song = new Song();
        song.setName(request.getName());
        song.setDescription(request.getDescription());
        song.setDuration(request.getDuration());
        song.setReleasedDate(request.getReleasedDate());
        song.setStatus(Status.DRAFT);
        song.setType(SongType.AUDIO);
        Year year = yearService.createYear(request.getReleasedDate().getYear());
        song.setYear(year);
        if (request.getGenreIds() != null) {
            List<Genre> genres = genreRepository.findAllById(request.getGenreIds());
            song.setGenres(new java.util.HashSet<>(genres));
        }
        song = songRepository.save(song);
        return toSongResponse(song);
    }
    public PageResponse<SongResponse> getSongs(int page, int size) {
        Pageable pageable = PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "releasedDate"));
        Page<Song> songPage = songRepository.findAll(pageable);

        Set<String> likedSongIds = getLikedSongIdsOfCurrentUser();

        List<SongResponse> songResponses = songPage.getContent().stream()
                .map(song -> {
                    SongResponse response = toSongResponse(song);
                    response.setFavorite(likedSongIds.contains(song.getId()));
                    return response;
                })
                .collect(Collectors.toList());

        return PagingMapper.toPageResponse(songPage, songResponses);
    }
    public PageResponse<SongResponse> getSongsByGenre(String genreId, int page, int size) {
        Pageable pageable = PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "releasedDate"));
        Page<Song> songPage = songRepository.findByGenres_Id(genreId, pageable);

        Set<String> likedSongIds = getLikedSongIdsOfCurrentUser();

        List<SongResponse> songResponses = songPage.getContent().stream()
                .map(song -> {
                    SongResponse response = toSongResponse(song);
                    response.setFavorite(likedSongIds.contains(song.getId()));
                    return response;
                })
                .collect(Collectors.toList());

        return PagingMapper.toPageResponse(songPage, songResponses);
    }
    public SongResponse getSong(String id) {
        Song song = songRepository.findById(id)
                .orElseThrow(()-> new AppException(ErrorCode.SONG_NOT_EXISTED));
        SongResponse response = toSongResponse(song);
        response.setFavorite(isSongLikedByCurrentUser(song));
        return response;
    }
    public SongResponse getSongByName(String name) {
        Song song = songRepository.findByName(name)
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));

        SongResponse response = toSongResponse(song);
        response.setFavorite(isSongLikedByCurrentUser(song));
        return response;
    }
    public List<SongResponse> searchSongs(String key) {
        if(key == null || key.trim().isEmpty()) {
            return List.of();
        }
        Pageable limit = PageRequest.of(0,50);
        List<Song> songs = songRepository.findByNameContainingIgnoreCase(key,limit).getContent();
        Set<String> likedSongIds = getLikedSongIdsOfCurrentUser();
        return songs.stream()
                .map(song -> {
                    SongResponse response = toSongResponse(song);
                    response.setFavorite(likedSongIds.contains(song.getId()));
                    return response;
                })
                .collect(Collectors.toList());
    }
    public PageResponse<SongResponse> searchSongsForAdmin(String key, int page, int size) {
        if (key == null || key.trim().isEmpty()) {
            return new PageResponse<>(page, 0, size, 0, Collections.emptyList());
        }

        Pageable pageable = PageRequest.of(page - 1, size);

        Page<Song> songPage = songRepository.findByNameContainingIgnoreCase(key, pageable);

        Set<String> likedSongIds = getLikedSongIdsOfCurrentUser();

        List<SongResponse> songResponses = songPage.getContent().stream()
                .map(song -> {
                    SongResponse response = toSongResponse(song);
                    response.setFavorite(likedSongIds.contains(song.getId()));
                    return response;
                })
                .collect(Collectors.toList());

        return new PageResponse<>(
                page,
                songPage.getTotalPages(),
                songPage.getSize(),
                songPage.getTotalElements(),
                songResponses
        );
    }
    @Transactional
    public void deleteSong(String id) {
        songRepository.findById(id)
                        .orElseThrow(()-> new AppException(ErrorCode.SONG_NOT_EXISTED));
        songRepository.deleteById(id);
    }
    @Transactional
    public SongResponse updateSong(String id, SongUpdateRequest request) {
        Song song = songRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));
        song.setName(request.getName());
        song.setDescription(request.getDescription());
        song.setStatus(request.getStatus());
        song.setDuration(request.getDuration());
        song.setType(request.getType());
        if(request.getReleasedDate() != null) {
            song.setReleasedDate(request.getReleasedDate());
            Year year = yearService.createYear(request.getReleasedDate().getYear());
            song.setYear(year);
        }
        if (request.getGenreIds() != null) {
            List<Genre> genres = genreRepository.findAllById(request.getGenreIds());
            song.setGenres(new java.util.HashSet<>(genres));
        }
        Song updateSong = songRepository.save(song);
        return toSongResponse(updateSong);
    }
    @Transactional
    public Song uploadSongFile(String songId, MultipartFile image,MultipartFile audio) throws IOException {
        Song song = songRepository.findById(songId)
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));
        if (image == null || image.isEmpty() || audio == null || audio.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_KEY);
        }

        Map uploadImage = cloudinary.uploader().upload(image.getBytes(),
                ObjectUtils.asMap("folder", "music_app/images"));
        Map uploadAudio = cloudinary.uploader().upload(audio.getBytes(),
                ObjectUtils.asMap(
                        "resource_type", "video", // Cloudinary yêu cầu kiểu này cho file audio/mp3
                        "folder", "music_app/audios"
                ));
        song.setImageUrl(uploadImage.get("secure_url").toString());
        song.setAudioUrl(uploadAudio.get("secure_url").toString());
        song.setStatus(Status.PUBLISHED);

        Song savedSong = songRepository.save(song);
        aiSongEnrichmentService.enrichSongMetadataAsync(songId);
        return savedSong;

    }
    @Transactional
    public void incrementPlayCount(String songId) {
        Song song = songRepository.findById(songId)
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));

        Long currentCount = song.getPlayCount() == null ? 0L : song.getPlayCount();
        song.setPlayCount(currentCount + 1);

        songRepository.save(song);
    }
    public List<SongResponse> getTopSongs() {
        List<Song> topSongs = songRepository.findTop10ByOrderByPlayCountDesc();
        Set<String> likedSongIds = getLikedSongIdsOfCurrentUser();

        return topSongs.stream()
                .map(song -> {
                    SongResponse response = toSongResponse(song);
                    response.setFavorite(likedSongIds.contains(song.getId()));
                    return response;
                })
                .collect(Collectors.toList());
    }
    // Tiêm DownloadedSongRepository vào Constructor
    public boolean isSongDownloadedByCurrentUser(String songId) {
        User user = getCurrentUser();
        if (user == null) return false;

        Song song = songRepository.findById(songId).orElse(null);
        if (song == null) return false;

        return downloadedSongRepository.existsByUserAndSong(user, song);
    }
    /**
     * Cách cũ: server đọc file từ Cloudinary rồi chuyển tiếp cho app (tốn băng thông server gấp đôi,
     * không hỗ trợ tải tiếp từ giữa chừng). Giữ lại cho bản app cũ; bản mới dùng {@link #issueDownloadTicket}.
     */
    @Transactional
    public ResponseEntity<Resource> downloadSong(String id) {
        Song song = findDownloadableSong(id);
        recordDownload(song);

        try {
            Resource resource = new UrlResource(song.getAudioUrl());
            ContentDisposition contentDisposition = ContentDisposition.attachment()
                    .filename(song.getName() + ".mp3", StandardCharsets.UTF_8)
                    .build();

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition.toString())
                    .contentType(MediaType.parseMediaType("audio/mpeg"))
                    .body(resource);
        } catch (MalformedURLException e) {
            throw new AppException(ErrorCode.UNCATEGORIZED_EXCEPTION);
        }
    }

    /**
     * Cấp "vé tải": ghi nhận lượt tải rồi trả link CDN để app tải THẲNG từ Cloudinary
     * (server không phải chuyển file, CDN hỗ trợ HTTP Range nên app tải tiếp được khi rớt mạng).
     */
    @Transactional
    public com.devteria.identityservice.dto.response.DownloadTicketResponse issueDownloadTicket(String id) {
        Song song = findDownloadableSong(id);
        if (song.getAudioUrl() == null || song.getAudioUrl().isBlank()) {
            throw new AppException(ErrorCode.SONG_NOT_EXISTED);
        }
        recordDownload(song);
        return com.devteria.identityservice.dto.response.DownloadTicketResponse.builder()
                .songId(song.getId())
                .url(song.getAudioUrl())
                .fileName(song.getName() + ".mp3")
                .mimeType("audio/mpeg")
                .build();
    }

    /**
     * Đối chiếu danh sách bài app đang giữ offline: bài đã bị xóa mềm / ẩn / không còn tồn tại
     * nằm trong removedSongIds để app xóa bản tải; bài còn lại trả metadata mới nhất.
     */
    @Transactional(readOnly = true)
    public com.devteria.identityservice.dto.response.OfflineSyncResponse syncOfflineSongs(List<String> songIds) {
        List<String> requested = songIds == null ? List.of() : songIds.stream()
                .filter(java.util.Objects::nonNull).distinct().limit(500).toList();
        Map<String, Song> found = songRepository.findWithDetailsByIdIn(requested).stream()
                .collect(Collectors.toMap(Song::getId, s -> s, (a, b) -> a));

        List<SongResponse> available = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        for (String songId : requested) {
            Song song = found.get(songId);
            if (song == null || !isDownloadable(song)) {
                removed.add(songId);
            } else {
                available.add(toSongResponse(song));
            }
        }
        return com.devteria.identityservice.dto.response.OfflineSyncResponse.builder()
                .availableSongs(available)
                .removedSongIds(removed)
                .build();
    }

    private Song findDownloadableSong(String id) {
        Song song = songRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.SONG_NOT_EXISTED));
        if (!isDownloadable(song)) {
            throw new AppException(ErrorCode.SONG_NOT_EXISTED);
        }
        return song;
    }

    private static boolean isDownloadable(Song song) {
        return song.getDeletedAt() == null && song.getStatus() != Status.BLOCKED && song.getStatus() != Status.DELETED;
    }

    /** Ghi nhận user đã tải bài (mỗi cặp user-bài chỉ lưu một lần). */
    private void recordDownload(Song song) {
        User currentUser = getCurrentUser();
        if (currentUser != null && !downloadedSongRepository.existsByUserAndSong(currentUser, song)) {
            DownloadedSong download = new DownloadedSong();
            download.setUser(currentUser);
            download.setSong(song);
            download.setDownloadedAt(LocalDateTime.now());
            downloadedSongRepository.save(download);
        }
    }

    // Hàm lấy danh sách bài hát đã tải
    public List<SongResponse> getDownloadedSongs() {
        User user = getCurrentUser();
        if (user == null) return Collections.emptyList();

        List<DownloadedSong> downloads = downloadedSongRepository.findAllByUserOrderByDownloadedAtDesc(user);

        return downloads.stream()
                .map(download -> {
                    SongResponse response = toSongResponse(download.getSong());
                    response.setFavorite(isSongLikedByCurrentUser(download.getSong()));
                    return response;
                })
                .collect(Collectors.toList());
    }

    public List<SongResponse> getRecentlyPlayedSongs() {
        User user = getCurrentUser();
        if (user == null) return Collections.emptyList();

        Pageable limit = PageRequest.of(0, 20);
        Page<com.devteria.identityservice.entity.UserInteraction> interactions = 
            userInteractionRepository.findByUserAndInteractionTypeOrderByUpdatedAtDesc(user, "LISTEN", limit);

        Set<String> likedSongIds = getLikedSongIdsOfCurrentUser();

        return interactions.getContent().stream()
                .map(interaction -> {
                    SongResponse response = toSongResponse(interaction.getSong());
                    response.setFavorite(likedSongIds.contains(interaction.getSong().getId()));
                    return response;
                })
                .collect(Collectors.toList());
    }
    public static SongResponse toSongResponse(Song song) {
        if (song == null) return null;
        SongResponse response = new SongResponse();
        response.setId(song.getId());
        response.setName(song.getName());
        response.setDescription(song.getDescription());
        response.setStatus(song.getStatus());
        response.setDuration(song.getDuration());
        response.setReleasedDate(song.getReleasedDate());
        response.setType(song.getType());
        response.setImageUrl(song.getImageUrl());
        response.setAudioUrl(song.getAudioUrl());
        response.setFavorite(false);
        response.setPlayCount(song.getPlayCount() != null ? song.getPlayCount() : 0L);
        if (song.getArtists() != null && !song.getArtists().isEmpty()) {
            // Cách 1: Sử dụng Stream API (Hiện đại, an toàn)
            Artist firstArtist = song.getArtists().stream().findFirst().orElse(null);

            if (firstArtist != null) {
                response.setArtistName(firstArtist.getName());
            }

            // Cách 2 (Truyền thống - Dùng Iterator):
            // response.setArtistName(song.getArtists().iterator().next().getName());
        }
        if (song.getGenres() != null && !song.getGenres().isEmpty()) {
            response.setGenres(song.getGenres().stream()
                    .map(GenreService::toGenreResponse)
                    .collect(Collectors.toList()));
        }
        return response;
    }
    private User getCurrentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null &&
                authentication.isAuthenticated() &&
                !"anonymousUser".equals(authentication.getPrincipal())) {
            String username = authentication.getName();
            return userRepository.findByUsername(username).orElse(null);
        }
        return null;
    }
    private Set<String> getLikedSongIdsOfCurrentUser() {
        User user = getCurrentUser();
        if (user == null) {
            return Collections.emptySet();
        }
        return favoriteRepository.findAllByUser(user).stream()
                .map(favorite -> favorite.getSong().getId())
                .collect(Collectors.toSet());
    }
    private boolean isSongLikedByCurrentUser(Song song) {
        User user = getCurrentUser();
        if (user == null) return false;
        return favoriteRepository.existsByUserAndSong(user, song);
    }

    public SongResponse enrichSongMetadata(String songId, boolean overwrite) {
        return aiSongEnrichmentService.enrichSongMetadata(songId, overwrite);
    }

    public com.devteria.identityservice.dto.response.SongMetadataSuggestionResponse suggestNewSongMetadata(String input, String artistHint) {
        return aiSongEnrichmentService.suggestForNewSong(input, artistHint);
    }

    @Transactional(readOnly = true)
    public PageResponse<SongResponse> getTrashSongs(int page, int size) {
        Pageable pageable = PageRequest.of(page > 0 ? page - 1 : 0, size);
        Page<Song> trashPage = songRepository.findTrashSongs(pageable);

        List<SongResponse> dtoList = trashPage.getContent().stream()
                .map(SongService::toSongResponse)
                .collect(Collectors.toList());

        return new PageResponse<>(
                trashPage.getNumber() + 1,
                trashPage.getTotalPages(),
                trashPage.getSize(),
                trashPage.getTotalElements(),
                dtoList
        );
    }

    @Transactional
    public void restoreSong(String songId, String currentAdmin) {
        int restored = songRepository.restoreSongById(songId);
        if (restored == 0) {
            throw new AppException(ErrorCode.SONG_NOT_EXISTED);
        }
        Song restoredSong = songRepository.findById(songId).orElse(null);
        if (restoredSong != null && adminAuditService != null) {
            SongAuditSnapshotDto after = SongAuditSnapshotDto.fromEntity(restoredSong);
            adminAuditService.logSuccess(currentAdmin, "RESTORE_SONG", songId, null, after);
        }
    }
}
