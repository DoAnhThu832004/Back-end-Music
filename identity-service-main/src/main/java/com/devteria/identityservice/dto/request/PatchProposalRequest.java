package com.devteria.identityservice.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PatchProposalRequest {
    private String name;
    private String description;
    private String genreId;
    private List<String> artistIds;
    private LocalDateTime releasedDate;
    private String status;
}
