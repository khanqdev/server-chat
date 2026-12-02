package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Document(collection = "friend_requests")
@CompoundIndexes({
        // Mỗi cặp người dùng chỉ có tối đa một lời mời đang chờ (theo cả hai chiều): khoá theo cặp khi hai người gửi cùng lúc
        @CompoundIndex(name = "pending_pair", def = "{'pairKey': 1}", unique = true,
                partialFilter = "{'status': 'pending'}"),
        @CompoundIndex(name = "incoming", def = "{'toId': 1, 'status': 1, 'createdAt': -1}"),
        @CompoundIndex(name = "outgoing", def = "{'fromId': 1, 'status': 1, 'createdAt': -1}"),
        // Đếm số lời mời đã gửi trong 24 giờ trượt
        @CompoundIndex(name = "sent_window", def = "{'fromId': 1, 'createdAt': 1}")
})
public class FriendRequest {

    public static final String PENDING = "pending";
    public static final String ACCEPTED = "accepted";
    public static final String DECLINED = "declined";
    public static final String CANCELLED = "cancelled";

    @Id
    private String id;
    private String fromId;
    private String toId;
    private String pairKey;
    private String status;
    private Instant createdAt;
    private Instant respondedAt;

    public FriendRequest() {}

    public FriendRequest(String fromId, String toId, String status, Instant createdAt) {
        this.fromId = fromId;
        this.toId = toId;
        this.pairKey = Friendship.pairKey(fromId, toId);
        this.status = status;
        this.createdAt = createdAt;
        this.respondedAt = PENDING.equals(status) ? null : createdAt;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getFromId() { return fromId; }
    public void setFromId(String fromId) { this.fromId = fromId; }
    public String getToId() { return toId; }
    public void setToId(String toId) { this.toId = toId; }
    public String getPairKey() { return pairKey; }
    public void setPairKey(String pairKey) { this.pairKey = pairKey; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
}
