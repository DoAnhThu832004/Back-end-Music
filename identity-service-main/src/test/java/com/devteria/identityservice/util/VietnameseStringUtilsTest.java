package com.devteria.identityservice.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class VietnameseStringUtilsTest {

    @Test
    @DisplayName("Chuẩn hóa các từ có chữ đ và Đ hoa/thường")
    void normalizeVietnamese_DWithStroke_ReplacedWithD() {
        assertThat(VietnameseStringUtils.normalizeVietnamese("Đức Phúc")).isEqualTo("duc phuc");
        assertThat(VietnameseStringUtils.normalizeVietnamese("Đoàn Thúy Trang")).isEqualTo("doan thuy trang");
        assertThat(VietnameseStringUtils.normalizeVietnamese("điều ước giản đơn")).isEqualTo("dieu uoc gian don");
        assertThat(VietnameseStringUtils.normalizeVietnamese("ĐỒNG DAO")).isEqualTo("dong dao");
    }

    @Test
    @DisplayName("Chuẩn hóa các nguyên âm có dấu tiếng Việt đa dạng")
    void normalizeVietnamese_VowelsWithAccents() {
        assertThat(VietnameseStringUtils.normalizeVietnamese("Nơi Này Có Anh")).isEqualTo("noi nay co anh");
        assertThat(VietnameseStringUtils.normalizeVietnamese("Cơn Mưa Ngang Qua")).isEqualTo("con mua ngang qua");
        assertThat(VietnameseStringUtils.normalizeVietnamese("Ánh Nắng Của Anh")).isEqualTo("anh nang cua anh");
        assertThat(VietnameseStringUtils.normalizeVietnamese("Lạc Trôi (Acoustic Version)")).isEqualTo("lac troi (acoustic version)");
    }

    @Test
    @DisplayName("Xử lý chuỗi null, rỗng và khoảng trắng")
    void normalizeVietnamese_NullAndEmpty_HandledGracefully() {
        assertThat(VietnameseStringUtils.normalizeVietnamese(null)).isNull();
        assertThat(VietnameseStringUtils.normalizeVietnamese("")).isEqualTo("");
        assertThat(VietnameseStringUtils.normalizeVietnamese("   ")).isEqualTo("");
        assertThat(VietnameseStringUtils.normalizeVietnamese("  Sơn Tùng M-TP  ")).isEqualTo("son tung m-tp");
    }
}
