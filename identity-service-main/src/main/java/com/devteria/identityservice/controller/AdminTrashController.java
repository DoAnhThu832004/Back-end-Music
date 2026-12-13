package com.devteria.identityservice.controller;

import com.devteria.identityservice.dto.request.ApiResponse;
import com.devteria.identityservice.dto.response.PageResponse;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.service.SongService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * Controller chuyên biệt cho Admin quản lý Thùng rác (Trash) và Khôi phục bài hát đã xóa mềm.
 */
@RestController
@RequestMapping("/api/admin/songs")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
@Slf4j
public class AdminTrashController {

    private final SongService songService;

    /**
     * 6a. Xem danh sách bài hát trong Thùng rác (bị xóa mềm với deleted_at IS NOT NULL)
     */
    @GetMapping("/trash")
    public ApiResponse<PageResponse<SongResponse>> getTrashSongs(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        log.info("[Admin Trash Controller] Lấy danh sách thùng rác trang {}, kích thước {}", page, size);

        PageResponse<SongResponse> trashSongs = songService.getTrashSongs(page, size);
        return ApiResponse.<PageResponse<SongResponse>>builder()
                .code(1000)
                .message("Lấy danh sách bài hát trong thùng rác thành công")
                .result(trashSongs)
                .build();
    }

    /**
     * 6b. Khôi phục bài hát từ Thùng rác (Phục hồi deleted_at = NULL & Ghi Audit Log)
     */
    @PostMapping("/{songId}/restore")
    public ApiResponse<String> restoreSong(
            @PathVariable("songId") String songId,
            Authentication authentication) {
        String adminUsername = authentication != null ? authentication.getName() : "anonymous_admin";
        log.info("[Admin Trash Controller] Admin '{}' khôi phục bài hát ID='{}'", adminUsername, songId);

        songService.restoreSong(songId, adminUsername);
        return ApiResponse.<String>builder()
                .code(1000)
                .message("Đã khôi phục bài hát thành công")
                .result("Song restored successfully")
                .build();
    }
}
