package com.devteria.identityservice.service;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.devteria.identityservice.exception.AppException;
import com.devteria.identityservice.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class CloudinaryStorageService {

    private final Cloudinary cloudinary;

    public record CloudinaryAsset(String publicId, String secureUrl) {}

    public CloudinaryAsset uploadAudio(MultipartFile audio) throws IOException {
        if (audio == null || audio.isEmpty()) {
            throw new AppException(ErrorCode.MISSING_UPLOAD_FILES);
        }

        @SuppressWarnings("rawtypes")
        Map result = cloudinary.uploader().upload(audio.getBytes(),
                ObjectUtils.asMap(
                        "resource_type", "video", // Cloudinary dùng 'video' cho file âm thanh MP3/M4A
                        "folder", "music_app/audios"
                ));

        String publicId = (String) result.get("public_id");
        String secureUrl = (String) result.get("secure_url");
        log.info("[Cloudinary] Upload audio thành công: publicId={}, url={}", publicId, secureUrl);
        return new CloudinaryAsset(publicId, secureUrl);
    }

    public CloudinaryAsset uploadImage(MultipartFile image) throws IOException {
        if (image == null || image.isEmpty()) {
            throw new AppException(ErrorCode.MISSING_UPLOAD_FILES);
        }

        @SuppressWarnings("rawtypes")
        Map result = cloudinary.uploader().upload(image.getBytes(),
                ObjectUtils.asMap("folder", "music_app/images"));

        String publicId = (String) result.get("public_id");
        String secureUrl = (String) result.get("secure_url");
        log.info("[Cloudinary] Upload image thành công: publicId={}, url={}", publicId, secureUrl);
        return new CloudinaryAsset(publicId, secureUrl);
    }

    public void deleteByPublicId(String publicId, String resourceType) {
        if (publicId == null || publicId.isBlank()) return;
        try {
            @SuppressWarnings("rawtypes")
            Map params = (resourceType != null) ? ObjectUtils.asMap("resource_type", resourceType) : ObjectUtils.emptyMap();
            cloudinary.uploader().destroy(publicId, params);
            log.info("[Cloudinary] Đã xóa file: publicId={}, resourceType={}", publicId, resourceType);
        } catch (Exception e) {
            log.warn("[Cloudinary] Không thể xóa file publicId {}: {}", publicId, e.getMessage());
        }
    }

    public void deleteByUrl(String fileUrl) {
        if (fileUrl == null || fileUrl.isBlank() || !fileUrl.contains("cloudinary.com")) return;
        try {
            // Trích xuất publicId từ Cloudinary URL (ví dụ: .../music_app/images/xyz.jpg -> music_app/images/xyz)
            String resourceType = fileUrl.contains("/video/") ? "video" : "image";
            String publicId = extractPublicId(fileUrl);
            if (publicId != null) {
                deleteByPublicId(publicId, resourceType);
            }
        } catch (Exception e) {
            log.warn("[Cloudinary] Lỗi khi trích xuất và xóa theo URL {}: {}", fileUrl, e.getMessage());
        }
    }

    private String extractPublicId(String url) {
        int uploadIndex = url.indexOf("/upload/");
        if (uploadIndex == -1) return null;
        String afterUpload = url.substring(uploadIndex + 8);
        // Bỏ qua version (v123456789/) nếu có
        if (afterUpload.startsWith("v") && afterUpload.indexOf('/') != -1) {
            afterUpload = afterUpload.substring(afterUpload.indexOf('/') + 1);
        }
        int dotIndex = afterUpload.lastIndexOf('.');
        return dotIndex != -1 ? afterUpload.substring(0, dotIndex) : afterUpload;
    }
}
