package com.example.chat_server.dto;

import java.util.List;

// items sắp theo seq tăng dần
public record MessageHistory(List<MessageDto> items, boolean hasMore) {}
