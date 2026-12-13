package com.devteria.identityservice.service;

import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.util.Arrays;
import java.util.List;

/**
 * Bộ xác thực tệp tin an toàn (Server-side File Security Validator).
 * Kiểm tra dung lượng, phần mở rộng và Magic Bytes nhị phân (Header Signature)
 * để chống giả mạo định dạng và triệt tiêu nguy cơ Stored XSS qua file SVG.
 */
@Component
@Slf4j
public class FileSafetyValidator {

    private static final long MAX_AUDIO_SIZE = 50 * 1024 * 1024; // 50MB
    private static final long MAX_IMAGE_SIZE = 10 * 1024 * 1024; // 10MB

    private static final List<String> ALLOWED_AUDIO_EXTENSIONS = List.of(".mp3", ".m4a", ".wav", ".flac");
    private static final List<String> ALLOWED_IMAGE_EXTENSIONS = List.of(".jpg", ".jpeg", ".png", ".webp");

    public void validateUploadFiles(MultipartFile audio, MultipartFile image) {
        if (audio == null || audio.isEmpty() || image == null || image.isEmpty()) {
            throw new AppException(ErrorCode.MISSING_UPLOAD_FILES);
        }

        validateAudioFile(audio);
        validateImageFile(image);
    }

    public void validateAudioFile(MultipartFile audio) {
        if (audio.getSize() > MAX_AUDIO_SIZE) {
            log.warn("[File Security] File audio vượt quá 50MB: size={} bytes", audio.getSize());
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }

        String filename = audio.getOriginalFilename() != null ? audio.getOriginalFilename().toLowerCase() : "";
        boolean validExt = ALLOWED_AUDIO_EXTENSIONS.stream().anyMatch(filename::endsWith);
        if (!validExt) {
            log.warn("[File Security] Phần mở rộng audio bị cấm: {}", filename);
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }

        // Kiểm tra Magic Bytes
        byte[] header = readHeaderBytes(audio, 16);
        if (!isAudioSignature(header)) {
            log.warn("[File Security] Magic Bytes audio không khớp định dạng âm thanh: {}", filename);
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }
    }

    public void validateImageFile(MultipartFile image) {
        if (image.getSize() > MAX_IMAGE_SIZE) {
            log.warn("[File Security] File ảnh vượt quá 10MB: size={} bytes", image.getSize());
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }

        String filename = image.getOriginalFilename() != null ? image.getOriginalFilename().toLowerCase() : "";
        boolean validExt = ALLOWED_IMAGE_EXTENSIONS.stream().anyMatch(filename::endsWith);
        if (!validExt) {
            log.warn("[File Security] Phần mở rộng ảnh bị cấm (Chặn SVG): {}", filename);
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }

        // Kiểm tra Magic Bytes
        byte[] header = readHeaderBytes(image, 16);
        if (!isImageSignature(header)) {
            log.warn("[File Security] Magic Bytes ảnh không khớp JPEG/PNG/WEBP: {}", filename);
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }

        // Kiểm tra chống SVG giả mạo (bảo vệ XSS)
        String headerStr = new String(header).toLowerCase();
        if (headerStr.contains("<svg") || headerStr.contains("<?xml") || headerStr.contains("<html")) {
            log.error("[File Security] Phát hiện SVG/HTML giả dạng ảnh: {}", filename);
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }
    }

    private byte[] readHeaderBytes(MultipartFile file, int bytesCount) {
        byte[] buffer = new byte[bytesCount];
        try (InputStream is = file.getInputStream()) {
            int read = is.read(buffer);
            if (read < bytesCount) {
                return Arrays.copyOf(buffer, Math.max(0, read));
            }
            return buffer;
        } catch (Exception e) {
            log.warn("[File Security] Không thể đọc header file: {}", e.getMessage());
            throw new AppException(ErrorCode.INVALID_FILE_FORMAT);
        }
    }

    private boolean isAudioSignature(byte[] h) {
        if (h.length < 4) return false;

        // MP3 with ID3v2 tag: "ID3" (0x49 0x44 0x33)
        if (h[0] == 0x49 && h[1] == 0x44 && h[2] == 0x33) return true;

        // MP3 raw frame sync: 0xFF 0xFB, 0xFF 0xF3, 0xFF 0xF2
        if ((h[0] & 0xFF) == 0xFF && ((h[1] & 0xE0) == 0xE0)) return true;

        // FLAC: "fLaC" (0x66 0x4C 0x61 0x43)
        if (h[0] == 0x66 && h[1] == 0x4C && h[2] == 0x61 && h[3] == 0x43) return true;

        // WAV: RIFF ... WAVE (0x52 0x49 0x46 0x46 ... 0x57 0x41 0x56 0x45)
        if (h.length >= 12 && h[0] == 0x52 && h[1] == 0x49 && h[2] == 0x46 && h[3] == 0x46
                && h[8] == 0x57 && h[9] == 0x41 && h[10] == 0x56 && h[11] == 0x45) return true;

        // M4A / MP4: ....ftyp (byte 4-7: 0x66 0x74 0x79 0x70)
        if (h.length >= 8 && h[4] == 0x66 && h[5] == 0x74 && h[6] == 0x79 && h[7] == 0x70) return true;

        return false;
    }

    private boolean isImageSignature(byte[] h) {
        if (h.length < 4) return false;

        // JPEG: 0xFF 0xD8 0xFF
        if ((h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) return true;

        // PNG: 0x89 0x50 0x4E 0x47 0x0D 0x0A 0x1A 0x0A
        if (h.length >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 0x50 && h[2] == 0x4E && h[3] == 0x47) return true;

        // WEBP: RIFF ... WEBP (0x52 0x49 0x46 0x46 ... 0x57 0x45 0x42 0x50)
        if (h.length >= 12 && h[0] == 0x52 && h[1] == 0x49 && h[2] == 0x46 && h[3] == 0x46
                && h[8] == 0x57 && h[9] == 0x45 && h[10] == 0x42 && h[11] == 0x50) return true;

        return false;
    }
}
