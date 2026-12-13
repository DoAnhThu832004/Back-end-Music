package com.devteria.identityservice.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PlaylistSaveIntentDetectorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "Mở 5 bài lofi rồi lưu thành playlist học bài",
            "lưu vào playlist giúp mình nhé",
            "Tạo playlist nhạc chill buổi tối",
            "tạo giúp mình một playlist chạy bộ",
            "Lưu lại danh sách phát này",
            "playlist này lưu lại đi",
            "save playlist nhạc buồn",
            "LƯU THÀNH PLAYLIST 'Đêm mưa'"
    })
    void detectsExplicitSaveRequests(String message) {
        assertThat(PlaylistSaveIntentDetector.isExplicitSaveRequest(message)).as(message).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Gợi ý cho mình một playlist lofi",
            "tao muốn nghe playlist chill",
            "đừng lưu playlist nhé, mình chỉ nghe thử",
            "không cần lưu playlist đâu",
            "cho mình xem trước playlist rồi tính",
            "có nên lưu playlist này không?",
            "mở nhạc Sơn Tùng",
            "lưu bài này vào yêu thích",
            ""
    })
    void ignoresSuggestionsNegationsAndOtherSaves(String message) {
        assertThat(PlaylistSaveIntentDetector.isExplicitSaveRequest(message)).as(message).isFalse();
    }
}
