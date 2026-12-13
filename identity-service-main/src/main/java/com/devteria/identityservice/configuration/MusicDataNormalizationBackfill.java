package com.devteria.identityservice.configuration;

import com.devteria.identityservice.entity.Artist;
import com.devteria.identityservice.entity.Genre;
import com.devteria.identityservice.entity.Song;
import com.devteria.identityservice.repository.ArtistRepository;
import com.devteria.identityservice.repository.GenreRepository;
import com.devteria.identityservice.repository.SongRepository;
import com.devteria.identityservice.util.VietnameseStringUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Runner backfill dữ liệu cho cột name_normalized của Song, Artist, Genre khi khởi động ứng dụng.
 * Đảm bảo dữ liệu cũ trước migration V8 được đồng bộ đầy đủ để tìm kiếm không dấu / có dấu hoạt động 100%.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class MusicDataNormalizationBackfill implements ApplicationRunner {

    private final SongRepository songRepository;
    private final ArtistRepository artistRepository;
    private final GenreRepository genreRepository;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        backfillSongs();
        backfillArtists();
        backfillGenres();
    }

    private void backfillSongs() {
        try {
            List<Song> songsToBackfill = songRepository.findSongsWithNullNormalized();
            if (!songsToBackfill.isEmpty()) {
                log.info("[Backfill] Bắt đầu chuẩn hóa name_normalized cho {} bài hát...", songsToBackfill.size());
                for (Song song : songsToBackfill) {
                    song.setNameNormalized(VietnameseStringUtils.normalizeVietnamese(song.getName()));
                }
                songRepository.saveAll(songsToBackfill);
                log.info("[Backfill] Đã chuẩn hóa thành công {} bài hát.", songsToBackfill.size());
            }
        } catch (Exception e) {
            log.warn("[Backfill] Không thể backfill bài hát (có thể cột chưa sẵn sàng): {}", e.getMessage());
        }
    }

    private void backfillArtists() {
        try {
            List<Artist> artistsToBackfill = artistRepository.findArtistsWithNullNormalized();
            if (!artistsToBackfill.isEmpty()) {
                log.info("[Backfill] Bắt đầu chuẩn hóa name_normalized cho {} nghệ sĩ...", artistsToBackfill.size());
                for (Artist artist : artistsToBackfill) {
                    artist.setNameNormalized(VietnameseStringUtils.normalizeVietnamese(artist.getName()));
                }
                artistRepository.saveAll(artistsToBackfill);
                log.info("[Backfill] Đã chuẩn hóa thành công {} nghệ sĩ.", artistsToBackfill.size());
            }
        } catch (Exception e) {
            log.warn("[Backfill] Không thể backfill nghệ sĩ: {}", e.getMessage());
        }
    }

    private void backfillGenres() {
        try {
            List<Genre> genresToBackfill = genreRepository.findGenresWithNullNormalized();
            if (!genresToBackfill.isEmpty()) {
                log.info("[Backfill] Bắt đầu chuẩn hóa name_normalized cho {} thể loại...", genresToBackfill.size());
                for (Genre genre : genresToBackfill) {
                    genre.setNameNormalized(VietnameseStringUtils.normalizeVietnamese(genre.getName()));
                }
                genreRepository.saveAll(genresToBackfill);
                log.info("[Backfill] Đã chuẩn hóa thành công {} thể loại.", genresToBackfill.size());
            }
        } catch (Exception e) {
            log.warn("[Backfill] Không thể backfill thể loại: {}", e.getMessage());
        }
    }
}
