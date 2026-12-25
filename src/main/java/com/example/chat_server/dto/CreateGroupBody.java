package com.example.chat_server.dto;

import java.util.List;

public record CreateGroupBody(String name, List<String> memberIds, String avatarFileId) {}
