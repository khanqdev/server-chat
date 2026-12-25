package com.example.chat_server.dto;

import java.util.List;

public record AddMembersBody(List<String> userIds) {}
