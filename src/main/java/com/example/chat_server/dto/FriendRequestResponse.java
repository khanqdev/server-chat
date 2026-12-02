package com.example.chat_server.dto;

import java.time.Instant;

// FriendRequest của contract mục 1
public record FriendRequestResponse(String id, UserSummary from, UserSummary to, String status, Instant createdAt) {}
