package com.example.chat_server.dto;

import com.example.chat_server.model.Message;

import java.time.Instant;
import java.util.List;
import java.util.Map;

// Contract mục 1: Message; các trường của M3-06/07, M5 để sẵn giá trị rỗng
public record MessageDto(String id, String conversationId, long seq, String clientMsgId, UserSummary sender,
                         String type, String content, List<Object> attachments, Object system, Object replyTo,
                         Map<String, Integer> reactions, String myReaction, boolean recalled, Instant createdAt) {

    public static MessageDto of(Message m, UserSummary sender) {
        return new MessageDto(m.getId(), m.getConversationId(), m.getSeq(), m.getClientMsgId(), sender,
                "text", m.getContent(), List.of(), null, null, Map.of(), null, false, m.getCreatedAt());
    }
}
