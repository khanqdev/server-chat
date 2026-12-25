package com.example.chat_server.dto;

public record UploadBody(String fileName, String mimeType, Long size, String purpose) {}
