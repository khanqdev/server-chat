package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;

// Một document cho mỗi cặp bạn bè; pairKey unique nên tạo hai lần vẫn chỉ có một quan hệ
@Document(collection = "friendships")
public class Friendship {
    @Id
    private String id;

    @Indexed(unique = true)
    private String pairKey;

    @Indexed
    private List<String> userIds;

    private Instant createdAt;

    // Khoá của cặp, giống nhau dù ai gửi trước
    public static String pairKey(String a, String b) {
        return a.compareTo(b) < 0 ? a + ":" + b : b + ":" + a;
    }

    public String otherThan(String userId) {
        return userIds.get(0).equals(userId) ? userIds.get(1) : userIds.get(0);
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPairKey() { return pairKey; }
    public void setPairKey(String pairKey) { this.pairKey = pairKey; }
    public List<String> getUserIds() { return userIds; }
    public void setUserIds(List<String> userIds) { this.userIds = userIds; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
