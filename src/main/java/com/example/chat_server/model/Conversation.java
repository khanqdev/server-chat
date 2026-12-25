package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;

// type null = chat 1-1 (tài liệu S5). pairKey unique: mỗi cặp một chat; nhóm dùng khóa giả "group:<id>"
@Document(collection = "conversations")
@CompoundIndex(name = "participant_updated", def = "{'participants.userId': 1, 'updatedAt': -1}")
public class Conversation {

    // joinedSeq/joinedAt null = có từ đầu (tài liệu S5 không có hai trường này)
    public record Participant(String userId, long lastReadSeq, long lastDeliveredSeq, Long joinedSeq,
                              Instant joinedAt) {
        // Chỉ được thấy tin có seq > giá trị này
        public long visibleAfter() {
            return joinedSeq == null ? 0 : joinedSeq;
        }
    }

    // type null = "text"; senderId null = tin hệ thống
    public record LastMessage(String messageId, long seq, String senderId, String text, Instant createdAt,
                              String type, Boolean recalled) {}

    @Id
    private String id;
    @Indexed(unique = true)
    private String pairKey;
    private String type;
    private String name;
    private String ownerId;
    private StoredFile avatar;
    // null = "active"
    private String status;
    private List<Participant> participants;
    private long lastSeq;
    // null cho tới khi có tin đầu tiên
    private LastMessage lastMessage;
    private Instant createdAt;
    private Instant updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPairKey() { return pairKey; }
    public void setPairKey(String pairKey) { this.pairKey = pairKey; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public boolean isGroup() { return "group".equals(type); }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getOwnerId() { return ownerId; }
    public void setOwnerId(String ownerId) { this.ownerId = ownerId; }
    public StoredFile getAvatar() { return avatar; }
    public void setAvatar(StoredFile avatar) { this.avatar = avatar; }
    public boolean isDissolved() { return "dissolved".equals(status); }
    public List<Participant> getParticipants() { return participants; }
    public void setParticipants(List<Participant> participants) { this.participants = participants; }
    public long getLastSeq() { return lastSeq; }
    public void setLastSeq(long lastSeq) { this.lastSeq = lastSeq; }
    public LastMessage getLastMessage() { return lastMessage; }
    public void setLastMessage(LastMessage lastMessage) { this.lastMessage = lastMessage; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
