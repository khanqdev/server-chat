package com.example.chat_server.dto;

import java.time.Instant;
import java.util.Map;

public record UploadTicket(String fileId, String uploadUrl, String method, Map<String, String> headers,
                           Instant expiresAt) {}
