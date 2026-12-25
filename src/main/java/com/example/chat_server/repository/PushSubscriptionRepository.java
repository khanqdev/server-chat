package com.example.chat_server.repository;

import com.example.chat_server.model.PushSubscriptionDoc;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Collection;
import java.util.List;

public interface PushSubscriptionRepository extends MongoRepository<PushSubscriptionDoc, String> {
    List<PushSubscriptionDoc> findByUserIdIn(Collection<String> userIds);
    List<PushSubscriptionDoc> findByUserIdOrderByCreatedAtDesc(String userId);
    void deleteByUserId(String userId);
    void deleteByUserIdAndEndpoint(String userId, String endpoint);
}
