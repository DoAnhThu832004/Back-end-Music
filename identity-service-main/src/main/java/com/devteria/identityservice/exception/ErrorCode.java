package com.devteria.identityservice.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import lombok.Getter;

@Getter
public enum ErrorCode {
    UNCATEGORIZED_EXCEPTION(9999, "Uncategorized error", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_KEY(1001, "Uncategorized error", HttpStatus.BAD_REQUEST),
    USER_EXISTED(1002, "User existed", HttpStatus.BAD_REQUEST),
    USERNAME_INVALID(1003, "Username must be at least {min} characters", HttpStatus.BAD_REQUEST),
    INVALID_PASSWORD(1004, "Password must be at least {min} characters", HttpStatus.BAD_REQUEST),
    USER_NOT_EXISTED(1005, "User not existed", HttpStatus.NOT_FOUND),
    UNAUTHENTICATED(1006, "Unauthenticated", HttpStatus.UNAUTHORIZED),
    UNAUTHORIZED(1007, "You do not have permission", HttpStatus.FORBIDDEN),
    INVALID_DOB(1008, "Your age must be at least {min}", HttpStatus.BAD_REQUEST),
    SONG_NOT_EXISTED(2005, "Song not existed", HttpStatus.NOT_FOUND),
    UPLOAD_FAILED(2007, "Failed to upload files to Cloudinary", HttpStatus.BAD_REQUEST),
    GENRE_NOT_EXISTED(2006, "Genre not existed", HttpStatus.NOT_FOUND),
    PLAYLIST_NOT_EXISTED(2001, "Playlist not existed", HttpStatus.NOT_FOUND),
    ALBUM_NOT_EXISTED(2002, "Album not existed", HttpStatus.NOT_FOUND),
    ARTIST_NOT_EXISTED(2003, "Artist not existed", HttpStatus.NOT_FOUND),
    WRONG_PASSWORD(1009, "Old password is incorrect", HttpStatus.BAD_REQUEST),
    PASSWORD_MISMATCH(1010, "New password and confirm password do not match", HttpStatus.BAD_REQUEST),
    USER_BLOCKED(1011, "Your account has been blocked by admin", HttpStatus.FORBIDDEN),
    SESSION_NOT_EXISTED(2008, "Chat session not existed", HttpStatus.NOT_FOUND),
    AI_RATE_LIMIT_EXCEEDED(3001, "AI request rate limit exceeded", HttpStatus.TOO_MANY_REQUESTS),
    AI_SESSION_BUSY(3002, "Another AI stream is in progress for this session", HttpStatus.CONFLICT),
    AI_SERVER_BUSY(3003, "AI service is currently busy or degraded", HttpStatus.SERVICE_UNAVAILABLE),
    PROPOSAL_NOT_EXISTED(4001, "Đề xuất không tồn tại", HttpStatus.NOT_FOUND),
    PROPOSAL_EXPIRED(4002, "Đề xuất đã hết hạn", HttpStatus.GONE),
    PROPOSAL_ALREADY_EXECUTED(4003, "Đề xuất đã được thực thi trước đó", HttpStatus.BAD_REQUEST),
    PROPOSAL_LOCKED(4004, "Đề xuất đang trong quá trình thực thi", HttpStatus.CONFLICT),
    PROPOSAL_INVALID_STATUS(4005, "Trạng thái đề xuất không hợp lệ để thao tác", HttpStatus.BAD_REQUEST),
    MISSING_UPLOAD_FILES(4006, "Bắt buộc phải đính kèm cả file âm thanh và ảnh bìa khi tạo bài hát", HttpStatus.BAD_REQUEST),
    INVALID_FILE_FORMAT(4007, "Định dạng tệp tin không hợp lệ hoặc bị cấm", HttpStatus.BAD_REQUEST),
    ACTION_EXECUTION_FAILED(4008, "Thực thi đề xuất quản trị thất bại", HttpStatus.INTERNAL_SERVER_ERROR),
    AMBIGUOUS_SONG_MATCH(4009, "Tìm thấy nhiều bài hát trùng tên. Vui lòng chọn bài hát cụ thể", HttpStatus.BAD_REQUEST),
    BATCH_LIMIT_EXCEEDED(4010, "Số lượng bài hát vượt quá giới hạn trần cho phép (tối đa 50 bài)", HttpStatus.BAD_REQUEST),
    PROPOSAL_EXECUTION_FENCE_VIOLATION(4011, "Phiên thực thi đề xuất đã bị hủy bỏ bởi timeout hoặc lần thử lại mới hơn", HttpStatus.CONFLICT),
    STALE_PROPOSAL_DATA(4012, "Dữ liệu bài hát đã bị thay đổi kể từ khi tạo đề xuất. Vui lòng tạo đề xuất mới", HttpStatus.CONFLICT),
    INVALID_STATUS(4013, "Trạng thái bài hát không hợp lệ", HttpStatus.BAD_REQUEST),
    SONG_ALREADY_DELETED(4014, "Bài hát đã bị xóa trước đó", HttpStatus.BAD_REQUEST),
    INVALID_DISAMBIGUATION_CHOICE(4015, "Bài hát được chọn không nằm trong danh sách phân giải hợp lệ", HttpStatus.BAD_REQUEST)
    ;

    ErrorCode(int code, String message, HttpStatusCode statusCode) {
        this.code = code;
        this.message = message;
        this.statusCode = statusCode;
    }

    private final int code;
    private final String message;
    private final HttpStatusCode statusCode;
}
