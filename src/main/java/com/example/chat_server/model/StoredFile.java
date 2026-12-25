package com.example.chat_server.model;

// Bản chụp một file đã upload, lưu kèm tin nhắn hoặc ảnh nhóm; URL được ký lại mỗi lần trả về
public record StoredFile(String fileId, String name, String mimeType, long size, String key, String thumbKey,
                         Integer width, Integer height) {}
