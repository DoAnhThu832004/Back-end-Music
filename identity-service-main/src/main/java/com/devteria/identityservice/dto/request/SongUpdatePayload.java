package com.devteria.identityservice.dto.request;

import lombok.*;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SongUpdatePayload {
    private String songId;
    private String name;
    private String description;
    private String genreId;
    private List<String> artistIds;
    private String status; // PUBLISHED, HIDDEN, DRAFT
    private LocalDateTime releasedDate;
    private String originalContentHash; // SHA-256 hash các trường nghiệp vụ lúc tạo proposal để chống Stale Diff
}
