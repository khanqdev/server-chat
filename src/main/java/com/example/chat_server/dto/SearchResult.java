package com.example.chat_server.dto;

import java.util.List;

public record SearchResult(List<UserSummary> friends, List<ConversationDto> groups) {}
