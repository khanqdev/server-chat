package com.example.chat_server.dto;

// Contract mục 1: Attachment (chưa có video nên durationSec luôn null)
public record AttachmentDto(String fileId, String name, String mimeType, long size, String url, String thumbUrl,
                            Integer width, Integer height, Integer durationSec) {}
