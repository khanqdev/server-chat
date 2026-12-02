package com.example.chat_server.security;

import org.springframework.messaging.MessagingException;

// Lỗi STOMP mang mã của contract; StompErrorHandler biến nó thành frame ERROR với header message = code
public class StompAuthException extends MessagingException {
    private final String code;

    public StompAuthException(String code, String description) {
        super(description);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
