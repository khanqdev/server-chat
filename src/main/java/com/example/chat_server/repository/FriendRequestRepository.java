package com.example.chat_server.repository;

import com.example.chat_server.model.FriendRequest;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.time.Instant;
import java.util.Optional;

public interface FriendRequestRepository extends MongoRepository<FriendRequest, String> {
    Optional<FriendRequest> findByPairKeyAndStatus(String pairKey, String status);
    long countByFromIdAndCreatedAtAfter(String fromId, Instant after);
    Optional<FriendRequest> findFirstByFromIdAndCreatedAtAfterOrderByCreatedAtAsc(String fromId, Instant after);
}
