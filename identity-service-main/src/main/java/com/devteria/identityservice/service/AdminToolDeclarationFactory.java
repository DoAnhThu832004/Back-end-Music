package com.devteria.identityservice.service;

import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Factory định nghĩa OpenAPI JSON Schema cho 8 công cụ quản trị (Admin Gemini Tools).
 * Phân chia nghiêm ngặt:
 * - 4 Tools chỉ-đọc (Read-only Lookup): tra cứu ID, nghệ sĩ, thể loại, audit kho nhạc.
 * - 4 Tools tạo đề xuất (Action Proposals): thêm mới, cập nhật, xóa mềm, đổi thể loại hàng loạt.
 */
@Component
public class AdminToolDeclarationFactory {

    // 4 Read-Only Lookup Tools
    public static final String TOOL_SEARCH_SONGS = "admin_search_songs";
    public static final String TOOL_LIST_GENRES = "admin_list_genres";
    public static final String TOOL_SEARCH_ARTISTS = "admin_search_artists";
    public static final String TOOL_AUDIT_MUSIC_LIBRARY = "admin_audit_music_library";

    // 4 Action Proposal Tools
    public static final String TOOL_DRAFT_SONG = "admin_draft_song";
    public static final String TOOL_PREVIEW_UPDATE_SONG = "admin_preview_update_song";
    public static final String TOOL_REQUEST_DELETE_SONG = "admin_request_delete_song";
    public static final String TOOL_BATCH_UPDATE_GENRE = "admin_batch_update_genre";
    public static final String TOOL_RUN_CATALOG_CLEANUP = "admin_run_catalog_cleanup";

    public List<Map<String, Object>> buildToolDeclarations() {
        List<Map<String, Object>> declarations = new ArrayList<>();

        declarations.add(createSearchSongsDeclaration());
        declarations.add(createListGenresDeclaration());
        declarations.add(createSearchArtistsDeclaration());
        declarations.add(createAuditMusicLibraryDeclaration());

        declarations.add(createDraftSongDeclaration());
        declarations.add(createPreviewUpdateSongDeclaration());
        declarations.add(createRequestDeleteSongDeclaration());
        declarations.add(createBatchUpdateGenreDeclaration());
        declarations.add(createRunCatalogCleanupDeclaration());

        return List.of(Map.of("function_declarations", declarations));
    }

    private Map<String, Object> createRunCatalogCleanupDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("limit", Map.of(
                "type", "INTEGER",
                "description", "Số bài thiếu thể loại/mô tả tối đa cần xử lý trong lô (1-15, mặc định 10)."
        ));
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        return Map.of(
                "name", TOOL_RUN_CATALOG_CLEANUP,
                "description", "Quét toàn bộ kho nhạc để dọn dẹp: tìm bài thiếu thể loại hoặc mô tả (AI soạn sẵn nội dung bổ sung), "
                        + "bài bị trùng (cùng tên, cùng nghệ sĩ) và tên nghệ sĩ viết lệch nhau. Tạo MỘT lô đề xuất để Admin duyệt tất cả "
                        + "hoặc duyệt theo loại. Dùng khi Admin nhờ dọn dẹp, chuẩn hóa, rà soát chất lượng kho nhạc.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createSearchSongsDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", Map.of(
                "type", "STRING",
                "description", "Tên bài hát, từ khóa hoặc câu miêu tả bài hát cần tìm kiếm."
        ));
        properties.put("artist", Map.of(
                "type", "STRING",
                "description", "Lọc theo tên nghệ sĩ / ca sĩ thể hiện (tùy chọn)."
        ));
        properties.put("genre", Map.of(
                "type", "STRING",
                "description", "Lọc theo tên thể loại nhạc (tùy chọn)."
        ));
        properties.put("limit", Map.of(
                "type", "INTEGER",
                "description", "Số lượng kết quả tối đa cần lấy (mặc định 10)."
        ));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("query"));

        return Map.of(
                "name", TOOL_SEARCH_SONGS,
                "description", "Tìm kiếm bài hát trong cơ sở dữ liệu hệ thống theo tên, nghệ sĩ hoặc thể loại. Trả về UUID thật, tên, ca sĩ, thể loại, trạng thái, lượt nghe.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createListGenresDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("limit", Map.of(
                "type", "INTEGER",
                "description", "Số lượng thể loại tối đa cần liệt kê (mặc định 50)."
        ));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);

        return Map.of(
                "name", TOOL_LIST_GENRES,
                "description", "Liệt kê toàn bộ thể loại nhạc hiện có trong hệ thống kèm ID UUID thật và tên thể loại.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createSearchArtistsDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", Map.of(
                "type", "STRING",
                "description", "Tên ca sĩ hoặc nghệ sĩ cần tìm kiếm."
        ));
        properties.put("limit", Map.of(
                "type", "INTEGER",
                "description", "Số lượng nghệ sĩ tối đa cần lấy (mặc định 10)."
        ));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("query"));

        return Map.of(
                "name", TOOL_SEARCH_ARTISTS,
                "description", "Tìm kiếm thông tin nghệ sĩ / ca sĩ trong hệ thống theo tên. Trả về ID UUID thật, tên nghệ sĩ, số người theo dõi.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createAuditMusicLibraryDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> filterProp = new LinkedHashMap<>();
        filterProp.put("type", "STRING");
        filterProp.put("enum", List.of("MISSING_AUDIO", "MISSING_IMAGE", "MISSING_GENRE", "ZERO_PLAYS"));
        filterProp.put("description", "Tiêu chí kiểm toán kho nhạc: 'MISSING_AUDIO', 'MISSING_IMAGE', 'MISSING_GENRE', hoặc 'ZERO_PLAYS'.");
        properties.put("filter", filterProp);
        properties.put("limit", Map.of(
                "type", "INTEGER",
                "description", "Số lượng bài hát tối đa cần lấy (mặc định 20)."
        ));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("filter"));

        return Map.of(
                "name", TOOL_AUDIT_MUSIC_LIBRARY,
                "description", "Quét và kiểm toán chất lượng kho nhạc (tìm các bài hát thiếu file âm thanh, thiếu ảnh bìa, thiếu thể loại hoặc không có lượt nghe).",
                "parameters", parameters
        );
    }

    private Map<String, Object> createDraftSongDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("name", Map.of(
                "type", "STRING",
                "description", "Tên bài hát mới cần thêm."
        ));
        properties.put("artistNames", Map.of(
                "type", "ARRAY",
                "items", Map.of("type", "STRING"),
                "description", "Danh sách tên nghệ sĩ thể hiện bài hát."
        ));
        properties.put("genreName", Map.of(
                "type", "STRING",
                "description", "Tên thể loại của bài hát (ví dụ: Pop, Ballad, Rap, Rock)."
        ));
        properties.put("description", Map.of(
                "type", "STRING",
                "description", "Mô tả bài hát hoặc lời giới thiệu ngắn (không đính kèm nhãn phụ UI)."
        ));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("name", "artistNames", "genreName"));

        return Map.of(
                "name", TOOL_DRAFT_SONG,
                "description", "Tạo đề xuất THÊM MỚI bài hát (CREATE_SONG). Hệ thống sẽ tự động tra cứu ID nghệ sĩ và thể loại thật từ cơ sở dữ liệu. Không ghi trực tiếp vào DB.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createPreviewUpdateSongDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("songIdentifier", Map.of(
                "type", "STRING",
                "description", "Tên bài hát hoặc UUID của bài hát cần cập nhật."
        ));
        properties.put("name", Map.of(
                "type", "STRING",
                "description", "Tên bài hát mới nếu muốn sửa tên (tùy chọn)."
        ));
        properties.put("description", Map.of(
                "type", "STRING",
                "description", "Mô tả mới (tùy chọn)."
        ));
        properties.put("genreName", Map.of(
                "type", "STRING",
                "description", "Tên thể loại mới nếu muốn đổi (tùy chọn)."
        ));
        properties.put("artistNames", Map.of(
                "type", "ARRAY",
                "items", Map.of("type", "STRING"),
                "description", "Danh sách tên nghệ sĩ mới nếu muốn đổi (tùy chọn)."
        ));
        Map<String, Object> statusProp = new LinkedHashMap<>();
        statusProp.put("type", "STRING");
        statusProp.put("enum", List.of("PUBLISHED", "HIDDEN", "UNPUBLISHED"));
        statusProp.put("description", "Trạng thái mới của bài hát (PUBLISHED, HIDDEN hoặc UNPUBLISHED).");
        properties.put("status", statusProp);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("songIdentifier"));

        return Map.of(
                "name", TOOL_PREVIEW_UPDATE_SONG,
                "description", "Tạo đề xuất CẬP NHẬT bài hát (UPDATE_SONG). Tự động tra cứu ID thật và kiểm tra trùng tên để yêu cầu phân giải (disambiguation) nếu cần.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createRequestDeleteSongDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("songIdentifier", Map.of(
                "type", "STRING",
                "description", "Tên bài hát hoặc UUID của bài hát cần xóa."
        ));
        properties.put("reason", Map.of(
                "type", "STRING",
                "description", "Lý do xóa bài hát (bắt buộc, dùng cho kiểm toán)."
        ));

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("songIdentifier"));

        return Map.of(
                "name", TOOL_REQUEST_DELETE_SONG,
                "description", "Tạo đề xuất XÓA MỀM bài hát (DELETE_SONG). Hiển thị mức độ tác động (lượt nghe, danh sách phát) và yêu cầu Admin xác nhận trước khi thực hiện.",
                "parameters", parameters
        );
    }

    private Map<String, Object> createBatchUpdateGenreDeclaration() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("currentGenreName", Map.of(
                "type", "STRING",
                "description", "Tên thể loại cũ hiện tại của các bài hát."
        ));
        properties.put("targetGenreName", Map.of(
                "type", "STRING",
                "description", "Tên thể loại mới đích muốn chuyển sang."
        ));
        properties.put("reason", Map.of(
                "type", "STRING",
                "description", "Lý do cập nhật hàng loạt (tùy chọn)."
        ));
        Map<String, Object> maxSongsProp = new LinkedHashMap<>();
        maxSongsProp.put("type", "INTEGER");
        maxSongsProp.put("default", 50);
        maxSongsProp.put("maximum", 50);
        maxSongsProp.put("description", "Số lượng bài hát tối đa muốn cập nhật (mặc định 50, trần an toàn tối đa 50 bài).");
        properties.put("maxSongs", maxSongsProp);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "OBJECT");
        parameters.put("properties", properties);
        parameters.put("required", List.of("currentGenreName", "targetGenreName"));

        return Map.of(
                "name", TOOL_BATCH_UPDATE_GENRE,
                "description", "Tạo đề xuất ĐỔI THỂ LOẠI HÀNG LOẠT (BATCH_UPDATE_GENRE) cho các bài hát. Đóng băng snapshot danh sách ID bài hát và áp trần tối đa 50 bài.",
                "parameters", parameters
        );
    }
}
