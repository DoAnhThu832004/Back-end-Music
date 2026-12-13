package com.devteria.identityservice.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AdminActionCardDto {
    private String proposalId;
    private String disambiguationId;
    private String actionType;       // CREATE_SONG, UPDATE_SONG, DELETE_SONG, BATCH_UPDATE_GENRE, RESTORE_SONG, AMBIGUOUS_MATCH
    private String status;           // PENDING, EXECUTING, EXECUTED, CANCELLED, FAILED, EXPIRED
    private String title;
    private String summary;
    private boolean requiresUpload;
    private String songId;
    private String songName;
    private List<String> artistNames;
    private List<String> genreNames;
    private Long playCount;
    private Integer playlistCount;
    private Integer favoriteCount;
    private Map<String, Object> payload;
    private List<SongDisambiguationCandidateDto> candidates;
    private LocalDateTime expiresAt;

    // Thẻ duyệt hàng loạt (actionType = CATALOG_CLEANUP_BATCH)
    private String batchId;
    private List<CatalogCleanupItemDto> batchItems;
    /** Ghi chú chỉ để Admin xem, không tạo đề xuất (vd. tên nghệ sĩ viết lệch nhau). */
    private List<String> warnings;
}
