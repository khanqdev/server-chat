package com.example.chat_server.dto;

import java.time.Instant;

// status: pending | accepted | declined | cancelled
public record FriendRequestDto(String id, UserSummary from, UserSummary to, String status, Instant createdAt) {}
