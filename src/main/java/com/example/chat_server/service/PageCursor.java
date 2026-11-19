package com.example.chat_server.service;

import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

// Cursor = base64url của "<key>\0<id>" (key là khóa sắp xếp của phần tử cuối: tên hoặc thời điểm tạo)
public record PageCursor(String key, String id) {

    public String encode() {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((key + "\0" + id).getBytes(StandardCharsets.UTF_8));
    }

    public static PageCursor decode(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int sep = raw.lastIndexOf('\0');
            if (sep < 0) {
                throw new IllegalArgumentException("no separator");
            }
            return new PageCursor(raw.substring(0, sep), raw.substring(sep + 1));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, "cursor is invalid",
                    Map.of("fields", List.of("cursor")));
        }
    }
}
