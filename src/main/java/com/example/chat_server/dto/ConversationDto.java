package com.example.chat_server.dto;

import java.time.Instant;

// Contract mục 1: Conversation (name, avatarUrl, ownerId chỉ dùng cho nhóm)
public record ConversationDto(String id, String type, String name, String avatarUrl, UserSummary peer,
                              String ownerId, int memberCount, MessagePreview lastMessage, long lastSeq,
                              Me me, String status, Instant updatedAt) {

    public record Me(String role, long lastReadSeq, long unreadCount, Instant mutedUntil) {}

    public record MessagePreview(String id, long seq, UserSummary sender, String type, boolean recalled,
                                 Instant createdAt, String text) {}
}
