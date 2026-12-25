package com.example.chat_server.dto;

import java.time.Instant;

public record MemberDto(UserSummary user, String role, Instant joinedAt, long lastReadSeq, long lastDeliveredSeq) {}
