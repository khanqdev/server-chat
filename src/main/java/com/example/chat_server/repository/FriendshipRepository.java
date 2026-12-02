package com.example.chat_server.repository;

import com.example.chat_server.model.Friendship;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface FriendshipRepository extends MongoRepository<Friendship, String> {
    boolean existsByPairKey(String pairKey);
    List<Friendship> findByUserIds(String userId);
    long deleteByPairKey(String pairKey);
}
