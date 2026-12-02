package com.example.chat_server.exception;

import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

// Các lỗi dùng nhiều nơi, đúng định dạng contract
public final class Errors {

    public static ApiException invalid(String... fields) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "Invalid fields: " + String.join(", ", fields), Map.of("fields", List.of(fields)));
    }

    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "Not found");
    }

    private Errors() {}
}
