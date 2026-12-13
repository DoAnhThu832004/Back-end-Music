package com.devteria.identityservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SongDisambiguationCandidateDto {
    private String id;
    private String name;
    private List<String> artistNames;
    private List<String> genreNames;
    private Long playCount;
    private String status;
}
