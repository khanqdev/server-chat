package com.example.chat_server.dto;

import com.example.chat_server.model.User;

// UserSummary của contract mục 1; chưa có avatar cho tới M5
public record UserSummary(String id, String displayName, String avatarUrl) {
    public static UserSummary from(User user) {
        return new UserSummary(user.getId(), user.getFullName(), null);
    }
}
