package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

// attachedTo null = chưa gắn (quá 24 giờ thì xóa); "gc" = chờ xóa; còn lại là tin nhắn/nhóm đang dùng
@Document(collection = "uploads")
@CompoundIndex(name = "attached_created", def = "{'attachedTo': 1, 'createdAt': 1}")
public record Upload(@Id String id, String ownerId, String name, String mimeType, long size, String purpose,
                     String key, String thumbKey, Integer width, Integer height, boolean completed,
                     String attachedTo, Instant createdAt) {

    // Nơi client PUT vào; sau complete, bản dùng thật nằm ở key khác mà client không ghi được
    public String pendingKey() {
        return "p/" + id;
    }

    public StoredFile stored() {
        return new StoredFile(id, name, mimeType, size, key, thumbKey, width, height);
    }
}
