package com.example.chat_server.dto;

// Trường null = giữ nguyên; name rỗng = quay về tên tự ghép
public record UpdateGroupBody(String name, String avatarFileId) {}
