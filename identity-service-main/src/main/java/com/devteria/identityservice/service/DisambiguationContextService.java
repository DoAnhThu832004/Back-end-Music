package com.devteria.identityservice.service;

import com.devteria.identityservice.enums.ActionType;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service lưu trữ và quản lý ngữ cảnh phân giải bài hát trùng tên (Disambiguation Context).
 * Ngăn chặn ID Spoofing bằng cách đảm bảo selectedSongId của Admin bắt buộc phải nằm trong danh sách candidateIds
 * của thẻ DisambiguationCard do hệ thống vừa sinh ra.
 */
@Service
public class DisambiguationContextService {

    public record DisambiguationContext(
            String disambiguationId,
            String adminUsername,
            ActionType intentAction,
            List<String> candidateIds,
            Map<String, Object> targetUpdates,
            String reason,
            LocalDateTime expiresAt
    ) {}

    private final Map<String, DisambiguationContext> contextMap = new ConcurrentHashMap<>();

    public void saveContext(String disambiguationId, String adminUsername, ActionType intentAction,
                            List<String> candidateIds, Map<String, Object> targetUpdates, String reason) {
        DisambiguationContext ctx = new DisambiguationContext(
                disambiguationId,
                adminUsername,
                intentAction,
                candidateIds,
                targetUpdates,
                reason,
                LocalDateTime.now().plusMinutes(10)
        );
        contextMap.put(disambiguationId, ctx);
    }

    public DisambiguationContext getContext(String disambiguationId) {
        if (disambiguationId == null) {
            return null;
        }
        DisambiguationContext ctx = contextMap.get(disambiguationId);
        if (ctx != null && ctx.expiresAt().isBefore(LocalDateTime.now())) {
            contextMap.remove(disambiguationId);
            return null;
        }
        return ctx;
    }

    public void removeContext(String disambiguationId) {
        if (disambiguationId != null) {
            contextMap.remove(disambiguationId);
        }
    }
}
