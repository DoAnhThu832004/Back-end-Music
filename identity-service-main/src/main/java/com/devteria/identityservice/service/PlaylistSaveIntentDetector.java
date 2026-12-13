package com.devteria.identityservice.service;

import com.devteria.identityservice.util.VietnameseStringUtils;

import java.util.regex.Pattern;

/**
 * Nhận biết người dùng ĐÃ yêu cầu lưu playlist một cách rõ ràng trong chính câu chat
 * (vd. "mở 5 bài lofi rồi lưu thành playlist học bài").
 *
 * Quyết định nằm ở backend và dựa trên câu của NGƯỜI DÙNG, không dựa vào model: model chỉ đề xuất danh sách bài,
 * nên một câu trả lời bị prompt-injection cũng không thể tự lưu playlist. Có từ phủ định / "xem trước" thì vẫn hỏi lại.
 */
public final class PlaylistSaveIntentDetector {

    private static final String OBJECT = "(playlist|play list|danh sach phat|list nhac|danh sach nhac)";

    /** "lưu (thành/vào/lại) playlist ...": động từ lưu đứng trước, cách tối đa 4 từ. */
    private static final Pattern SAVE_THEN_OBJECT = Pattern.compile("\\b(luu|save)\\b(\\s+\\S+){0,4}?\\s+" + OBJECT + "\\b");
    /**
     * "tạo (giúp mình / một) playlist ...": "tao" cũng là đại từ trong văn nói ("tao muốn nghe playlist chill"),
     * nên chỉ chấp nhận vài từ đệm quen thuộc giữa "tạo" và "playlist".
     */
    private static final Pattern CREATE_THEN_OBJECT = Pattern.compile(
            "\\btao\\s+((giup|cho|minh|toi|em|anh|mot|1|cai|nhanh|luon)\\s+){0,3}" + OBJECT + "\\b");
    /** "playlist này lưu lại giúp mình". */
    private static final Pattern OBJECT_THEN_SAVE = Pattern.compile("\\b" + OBJECT + "\\b(\\s+\\S+){0,3}?\\s+(luu|save)\\b");
    private static final Pattern NEGATION = Pattern.compile(
            "\\b(dung|khong|chua|khoan|ko|k)\\s+(can\\s+)?(luu|save|tao)\\b|\\bxem truoc\\b|\\bde xuat thoi\\b|\\bgoi y thoi\\b|\\bco nen\\b");

    private PlaylistSaveIntentDetector() {
    }

    public static boolean isExplicitSaveRequest(String userMessage) {
        if (userMessage == null || userMessage.isBlank()) {
            return false;
        }
        String text = VietnameseStringUtils.normalizeVietnamese(userMessage).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ");
        if (NEGATION.matcher(text).find()) {
            return false;
        }
        return SAVE_THEN_OBJECT.matcher(text).find()
                || CREATE_THEN_OBJECT.matcher(text).find()
                || OBJECT_THEN_SAVE.matcher(text).find();
    }
}
