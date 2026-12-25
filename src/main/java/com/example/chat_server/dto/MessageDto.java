package com.example.chat_server.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

// Contract mục 1: Message; replyTo và myReaction theo từng người xem
public record MessageDto(String id, String conversationId, long seq, String clientMsgId, UserSummary sender,
                         String type, String content, List<AttachmentDto> attachments, SystemEvent system, ReplyTo replyTo,
                         Map<String, Integer> reactions, String myReaction, boolean recalled, Instant createdAt) {

    public record SystemEvent(String event, UserSummary actor, List<UserSummary> targets, Map<String, String> data) {}

    public record ReplyTo(String id, long seq, UserSummary sender, String preview, String type) {}
}
