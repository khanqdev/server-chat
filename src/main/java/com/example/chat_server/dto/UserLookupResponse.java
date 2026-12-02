package com.example.chat_server.dto;

// Kết quả tìm theo email và GET /users/{id}: người dùng + quan hệ với tôi (+ id lời mời đang chờ)
public record UserLookupResponse(UserSummary user, String relation, String requestId) {}
