package com.example.chat_server.dto;

// conversationId chỉ dùng cho STOMP; REST lấy từ đường dẫn
public record SeqBody(String conversationId, Long seq) {}
