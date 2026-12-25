package com.example.chat_server.service;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

// So khớp không phân biệt hoa thường và dấu tiếng Việt: "nguyen dan" khớp "Nguyễn Đan"
final class SearchText {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    static String fold(String s) {
        if (s == null) {
            return "";
        }
        // đ không tách được bằng NFD nên đổi riêng
        return MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("")
                .toLowerCase(Locale.ROOT).replace('đ', 'd');
    }

    // q của /search: 1 đến 50 ký tự, trả về dạng đã bỏ dấu
    static String query(String q) {
        String trimmed = q == null ? "" : q.strip();
        String folded = fold(trimmed);
        if (folded.isEmpty() || trimmed.length() > 50) {
            throw UserService.invalid("q", "q must be 1 to 50 characters");
        }
        return folded;
    }

    private SearchText() {}
}
