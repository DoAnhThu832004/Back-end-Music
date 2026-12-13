package com.devteria.identityservice.repository;

import com.devteria.identityservice.entity.Song;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SongRepository extends JpaRepository<Song, String> {
    Optional<Song> findByName(String name);
    List<Song> findByNameIgnoreCase(String name);
    List<Song> findByNameNormalized(String nameNormalized);
    Page<Song> findByNameNormalizedContaining(String keyword, Pageable pageable);

    @Query("SELECT s FROM Song s WHERE s.nameNormalized IS NULL AND s.name IS NOT NULL")
    List<Song> findSongsWithNullNormalized();

    @Query("SELECT DISTINCT s FROM Song s LEFT JOIN s.artists a LEFT JOIN s.genres g " +
           "WHERE (s.nameNormalized LIKE CONCAT('%', :queryNormalized, '%') OR LOWER(s.name) LIKE LOWER(CONCAT('%', :query, '%'))) " +
           "   OR (a.nameNormalized LIKE CONCAT('%', :queryNormalized, '%') OR LOWER(a.name) LIKE LOWER(CONCAT('%', :query, '%')))")
    List<Song> searchSongsAdmin(@Param("query") String query, @Param("queryNormalized") String queryNormalized, Pageable pageable);

    @Query("SELECT s FROM Song s WHERE s.audioUrl IS NULL OR s.audioUrl = ''")
    List<Song> findSongsMissingAudio(Pageable pageable);

    @Query("SELECT s FROM Song s WHERE s.imageUrl IS NULL OR s.imageUrl = ''")
    List<Song> findSongsMissingImage(Pageable pageable);

    @Query("SELECT s FROM Song s WHERE s.genres IS EMPTY")
    List<Song> findSongsMissingGenre(Pageable pageable);

    /** Bài chưa bị xóa mềm mà thiếu thể loại hoặc thiếu mô tả (đầu vào của Catalog Steward). */
    @Query("SELECT s FROM Song s WHERE s.deletedAt IS NULL " +
            "AND (s.genres IS EMPTY OR s.description IS NULL OR TRIM(s.description) = '') ORDER BY s.id ASC")
    List<Song> findSongsNeedingMetadata(Pageable pageable);

    /** Các tên chuẩn hóa xuất hiện ở nhiều bài chưa bị xóa (ứng viên trùng bài). */
    @Query("SELECT s.nameNormalized FROM Song s WHERE s.deletedAt IS NULL AND s.nameNormalized IS NOT NULL " +
            "AND s.nameNormalized <> '' GROUP BY s.nameNormalized HAVING COUNT(s) > 1 ORDER BY s.nameNormalized")
    List<String> findDuplicateNameKeys(Pageable pageable);

    List<Song> findByNameNormalizedAndDeletedAtIsNull(String nameNormalized);

    @Query("SELECT s FROM Song s WHERE s.playCount = 0 OR s.playCount IS NULL ORDER BY s.id ASC")
    List<Song> findSongsZeroPlays(Pageable pageable);
    Page<Song> findByNameContainingIgnoreCase(String keyword, Pageable pageable);
    List<Song> findTop10ByOrderByPlayCountDesc();
    Page<Song> findByPlaylists_Id(String playlistId, Pageable pageable);
    Page<Song> findByGenres_Id(String genreId, Pageable pageable);
    List<Song> findTop10ByGenres_IdOrderByPlayCountDesc(String genreId);
    long countByGenres_Id(String genreId);
    long countByGenres_IdAndDeletedAtIsNull(String genreId);
    List<Song> findByGenres_IdAndDeletedAtIsNullOrderByIdAsc(String genreId, Pageable pageable);

    /**
     * Tải nhiều bài hát theo danh sách ID trong một query duy nhất.
     */
    List<Song> findByIdIn(List<String> ids);

    /**
     * Tải nhiều bài hát theo danh sách ID trong một query duy nhất kèm quan hệ artists và genres.
     */
    @EntityGraph(attributePaths = {"artists", "genres"})
    List<Song> findWithDetailsByIdIn(List<String> ids);

    /**
     * Tải danh sách bài hát có lượt nghe cao nhất (Trending) với phân trang động kèm quan hệ artists và genres.
     */
    @EntityGraph(attributePaths = {"artists", "genres"})
    Page<Song> findAllByOrderByPlayCountDesc(Pageable pageable);

    /**
     * Tải bài hát kèm sẵn quan hệ artists và genres để tránh LazyInitializationException trong luồng Async AI.
     */
    @EntityGraph(attributePaths = {"artists", "genres"})
    Optional<Song> findWithDetailsById(String id);

    /**
     * Tải toàn bộ bài hát kèm đầy đủ quan hệ để xử lý batch embedding không bị LazyInitializationException.
     */
    @EntityGraph(attributePaths = {"artists", "genres", "album", "year"})
    @Query("SELECT s FROM Song s")
    List<Song> findAllWithDetails();

    @Query(value = "SELECT * FROM song WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC",
           countQuery = "SELECT COUNT(*) FROM song WHERE deleted_at IS NOT NULL",
           nativeQuery = true)
    Page<Song> findTrashSongs(Pageable pageable);

    @Query(value = "SELECT * FROM song WHERE deleted_at IS NOT NULL AND deleted_at < :threshold", nativeQuery = true)
    List<Song> findSongsDeletedBefore(@Param("threshold") LocalDateTime threshold);

    @Modifying(clearAutomatically = true)
    @Query(value = "UPDATE song SET deleted_at = NULL WHERE id = :id", nativeQuery = true)
    int restoreSongById(@Param("id") String id);

    @Modifying(clearAutomatically = true)
    @Query(value = "DELETE FROM song WHERE id = :id", nativeQuery = true)
    int hardDeleteSongById(@Param("id") String id);
}
