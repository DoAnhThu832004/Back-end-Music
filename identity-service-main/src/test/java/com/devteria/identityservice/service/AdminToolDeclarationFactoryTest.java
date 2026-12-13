package com.devteria.identityservice.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AdminToolDeclarationFactoryTest {

    private final AdminToolDeclarationFactory factory = new AdminToolDeclarationFactory();

    @Test
    @DisplayName("buildToolDeclarations - Phải sinh đủ đúng 9 công cụ quản trị chuẩn OpenAPI/Gemini")
    void buildToolDeclarations_ShouldReturnAll9Tools() {
        List<Map<String, Object>> result = factory.buildToolDeclarations();
        assertNotNull(result);
        assertEquals(1, result.size());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> functionDeclarations = (List<Map<String, Object>>) result.get(0).get("function_declarations");
        assertNotNull(functionDeclarations);
        assertEquals(9, functionDeclarations.size(), "Hệ thống phải có đủ 9 tools (4 Read-only + 5 Action Proposal)");

        List<String> toolNames = functionDeclarations.stream()
                .map(d -> (String) d.get("name"))
                .toList();

        // 4 Read-only Lookup Tools
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_SEARCH_SONGS));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_LIST_GENRES));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_SEARCH_ARTISTS));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_AUDIT_MUSIC_LIBRARY));

        // 5 Action Proposal Tools (gồm lô dọn kho nhạc)
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_RUN_CATALOG_CLEANUP));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_DRAFT_SONG));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_PREVIEW_UPDATE_SONG));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_REQUEST_DELETE_SONG));
        assertTrue(toolNames.contains(AdminToolDeclarationFactory.TOOL_BATCH_UPDATE_GENRE));

        // Kiểm tra enum và giới hạn trong OpenAPI schema
        Map<String, Object> auditTool = functionDeclarations.stream()
                .filter(d -> AdminToolDeclarationFactory.TOOL_AUDIT_MUSIC_LIBRARY.equals(d.get("name")))
                .findFirst().orElseThrow();
        Map<String, Object> auditParams = (Map<String, Object>) auditTool.get("parameters");
        Map<String, Object> auditProps = (Map<String, Object>) auditParams.get("properties");
        Map<String, Object> filterProp = (Map<String, Object>) auditProps.get("filter");
        assertEquals(List.of("MISSING_AUDIO", "MISSING_IMAGE", "MISSING_GENRE", "ZERO_PLAYS"), filterProp.get("enum"));

        Map<String, Object> previewTool = functionDeclarations.stream()
                .filter(d -> AdminToolDeclarationFactory.TOOL_PREVIEW_UPDATE_SONG.equals(d.get("name")))
                .findFirst().orElseThrow();
        Map<String, Object> previewParams = (Map<String, Object>) previewTool.get("parameters");
        Map<String, Object> previewProps = (Map<String, Object>) previewParams.get("properties");
        Map<String, Object> statusProp = (Map<String, Object>) previewProps.get("status");
        assertEquals(List.of("PUBLISHED", "HIDDEN", "UNPUBLISHED"), statusProp.get("enum"));

        Map<String, Object> batchTool = functionDeclarations.stream()
                .filter(d -> AdminToolDeclarationFactory.TOOL_BATCH_UPDATE_GENRE.equals(d.get("name")))
                .findFirst().orElseThrow();
        Map<String, Object> batchParams = (Map<String, Object>) batchTool.get("parameters");
        Map<String, Object> batchProps = (Map<String, Object>) batchParams.get("properties");
        Map<String, Object> maxSongsProp = (Map<String, Object>) batchProps.get("maxSongs");
        assertEquals(50, maxSongsProp.get("default"));
        assertEquals(50, maxSongsProp.get("maximum"));
    }
}
