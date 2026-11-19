package com.example.chat_server.repository;

import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.FriendRequestStatus;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface FriendRequestRepository extends MongoRepository<FriendRequest, String> {
    Optional<FriendRequest> findByPairKeyAndStatus(String pairKey, FriendRequestStatus status);
}
