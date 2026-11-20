package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

// Một chiều: blockerId chặn blockedId. Mỗi cặp có tối đa một document.
@Document(collection = "blocks")
@CompoundIndexes({
        @CompoundIndex(name = "uniq_block", def = "{'blockerId': 1, 'blockedId': 1}", unique = true),
        @CompoundIndex(name = "blocker_created", def = "{'blockerId': 1, 'createdAt': -1}")
})
public class Block {
    @Id
    private String id;
    private String blockerId;
    private String blockedId;
    private Instant createdAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getBlockerId() { return blockerId; }
    public void setBlockerId(String blockerId) { this.blockerId = blockerId; }
    public String getBlockedId() { return blockedId; }
    public void setBlockedId(String blockedId) { this.blockedId = blockedId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
