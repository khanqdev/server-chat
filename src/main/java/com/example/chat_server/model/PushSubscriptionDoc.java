package com.example.chat_server.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

// Một trình duyệt đăng ký nhận push; endpoint thuộc về đúng một người (người đăng ký sau cùng)
@Document(collection = "push_subscriptions")
public record PushSubscriptionDoc(@Id String id, @Indexed String userId, @Indexed(unique = true) String endpoint,
                                  String p256dh, String auth, Instant createdAt) {

    // Không để khóa lọt vào log
    @Override
    public String toString() {
        return "PushSubscriptionDoc[id=" + id + "]";
    }
}
