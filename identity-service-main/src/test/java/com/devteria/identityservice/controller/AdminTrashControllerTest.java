package com.devteria.identityservice.controller;

import com.devteria.identityservice.dto.response.PageResponse;
import com.devteria.identityservice.dto.response.SongResponse;
import com.devteria.identityservice.service.SongService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class AdminTrashControllerTest {

    private MockMvc mockMvc;

    @Mock
    private SongService songService;

    @InjectMocks
    private AdminTrashController adminTrashController;

    private Authentication adminAuth;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(adminTrashController).build();
        adminAuth = new UsernamePasswordAuthenticationToken(
                "admin_minh",
                "password",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
        );
    }

    @Test
    @DisplayName("GET /api/admin/songs/trash - Lấy danh sách thùng rác thành công")
    void testGetTrashSongs_Success() throws Exception {
        SongResponse song = new SongResponse();
        song.setId("trash-1");
        song.setName("Bài Hát Cũ Bị Xóa");

        PageResponse<SongResponse> pageResponse = new PageResponse<>(1, 1, 10, 1, List.of(song));
        when(songService.getTrashSongs(1, 10)).thenReturn(pageResponse);

        mockMvc.perform(get("/api/admin/songs/trash")
                        .principal(adminAuth)
                        .param("page", "1")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.result.totalElements").value(1))
                .andExpect(jsonPath("$.result.result[0].id").value("trash-1"));
    }

    @Test
    @DisplayName("POST /api/admin/songs/{id}/restore - Khôi phục bài hát từ thùng rác thành công")
    void testRestoreSong_Success() throws Exception {
        doNothing().when(songService).restoreSong(eq("trash-1"), eq("admin_minh"));

        mockMvc.perform(post("/api/admin/songs/trash-1/restore")
                        .principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.message").value("Đã khôi phục bài hát thành công"));
    }
}
