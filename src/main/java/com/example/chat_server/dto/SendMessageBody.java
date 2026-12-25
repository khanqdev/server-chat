package com.example.chat_server.dto;

import java.util.List;

// conversationId chỉ dùng cho STOMP; REST lấy từ đường dẫn
public record SendMessageBody(String clientMsgId, String conversationId, String type, String content,
                              List<String> attachmentFileIds, String replyToId) {}
