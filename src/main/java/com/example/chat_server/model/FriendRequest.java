package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

// Lời mời kết bạn. Các yêu cầu đã xử lý giữ lại làm lịch sử và để tính hạn mức theo ngày.
@Document(collection = "friend_requests")
@CompoundIndexes({
        // Mỗi cặp người chỉ có tối đa một lời mời PENDING (theo cả hai chiều)
        @CompoundIndex(name = "uniq_pending_pair", def = "{'pairKey': 1}", unique = true,
                partialFilter = "{'status': 'PENDING'}"),
        @CompoundIndex(name = "to_status_created", def = "{'toUserId': 1, 'status': 1, 'createdAt': -1}"),
        @CompoundIndex(name = "from_created", def = "{'fromUserId': 1, 'createdAt': -1}")
})
public class FriendRequest {
    @Id
    private String id;
    private String fromUserId;
    private String toUserId;
    private String pairKey;
    private FriendRequestStatus status;
    private Instant createdAt;
    private Instant respondedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getFromUserId() { return fromUserId; }
    public void setFromUserId(String fromUserId) { this.fromUserId = fromUserId; }
    public String getToUserId() { return toUserId; }
    public void setToUserId(String toUserId) { this.toUserId = toUserId; }
    public String getPairKey() { return pairKey; }
    public void setPairKey(String pairKey) { this.pairKey = pairKey; }
    public FriendRequestStatus getStatus() { return status; }
    public void setStatus(FriendRequestStatus status) { this.status = status; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
}
