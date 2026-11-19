package com.example.chat_server.dto;

import com.example.chat_server.model.User;

// Thông tin công khai tối thiểu của một người dùng (contract: UserSummary), không có email/username
public record UserSummary(String id, String displayName, String avatarUrl) {

    public static UserSummary of(User user) {
        String name = user.getFullName() != null ? user.getFullName() : user.getUsername();
        return new UserSummary(user.getId(), name, avatarUrlOf(user));
    }

    // Nơi duy nhất suy ra avatarUrl; module file (M5) sẽ dựng URL từ avatarFileId ở đây
    public static String avatarUrlOf(User user) {
        return null;
    }
}
