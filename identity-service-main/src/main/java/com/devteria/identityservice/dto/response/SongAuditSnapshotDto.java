package com.devteria.identityservice.dto.response;

import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import lombok.*;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Snapshot DTO độc lập dùng cho Audit Log và Diff Before/After.
 * Tuyệt đối không chứa JPA Entity để tránh LazyInitializationException và vòng lặp quan hệ.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SongAuditSnapshotDto {
    private String id;
    private String name;
    private String description;
    private String audioUrl;
    private String imageUrl;
    private Long playCount;
    private String status;
    private LocalDateTime releasedDate;
    private List<String> genreNames;
    private List<String> artistNames;
    private LocalDateTime deletedAt;

    public static SongAuditSnapshotDto fromEntity(Song song) {
        if (song == null) {
            return null;
        }

        List<String> genres = List.of();
        if (song.getGenres() != null) {
            try {
                genres = song.getGenres().stream()
                        .map(Genre::getName)
                        .toList();
            } catch (Exception ignored) {
                // Đề phòng Lazy loading khi entity chưa initialize
            }
        }

        List<String> artists = List.of();
        if (song.getArtists() != null) {
            try {
                artists = song.getArtists().stream()
                        .map(Artist::getName)
                        .toList();
            } catch (Exception ignored) {
                // Đề phòng Lazy loading khi entity chưa initialize
            }
        }

        return SongAuditSnapshotDto.builder()
                .id(song.getId())
                .name(song.getName())
                .description(song.getDescription())
                .audioUrl(song.getAudioUrl())
                .imageUrl(song.getImageUrl())
                .playCount(song.getPlayCount())
                .status(song.getStatus() != null ? song.getStatus().name() : null)
                .releasedDate(song.getReleasedDate())
                .genreNames(genres)
                .artistNames(artists)
                .deletedAt(song.getDeletedAt())
                .build();
    }
}
