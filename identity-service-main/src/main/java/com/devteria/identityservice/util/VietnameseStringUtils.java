package com.devteria.identityservice.util;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * Tiện ích chuẩn hóa chuỗi Tiếng Việt phục vụ tìm kiếm không dấu / có dấu chuẩn xác.
 * Xử lý triệt để:
 * - Tách dấu thanh qua NFD và xóa bỏ Combining Diacritical Marks.
 * - Thay thế 'đ' -> 'd' và 'Đ' -> 'd' (vì chữ Đ trong Unicode là phụ âm độc lập, Normalizer NFD không tự bóc tách).
 * - Chuyển chữ thường (lowercase) và cắt khoảng trắng thừa.
 */
public final class VietnameseStringUtils {

    private static final Pattern DIACRITICAL_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");

    private VietnameseStringUtils() {
        // Utility class
    }

    /**
     * Chuẩn hóa văn bản Tiếng Việt thành dạng không dấu, chữ thường, không khoảng trắng thừa.
     *
     * @param input Chuỗi đầu vào (có thể null hoặc rỗng)
     * @return Chuỗi đã chuẩn hóa, hoặc null nếu input là null
     */
    public static String normalizeVietnamese(String input) {
        if (input == null) {
            return null;
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return "";
        }

        // Bước 1: Phân rã NFD để tách ký tự gốc và dấu thanh
        String nfd = Normalizer.normalize(trimmed, Normalizer.Form.NFD);

        // Bước 2: Loại bỏ toàn bộ dấu thanh
        String noAccents = DIACRITICAL_MARKS.matcher(nfd).replaceAll("");

        // Bước 3: Thay thế đ/Đ và chuyển về lowercase
        return noAccents
                .replace('đ', 'd')
                .replace('Đ', 'd')
                .toLowerCase()
                .trim();
    }
}
