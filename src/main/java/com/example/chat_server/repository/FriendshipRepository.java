package com.example.chat_server.repository;

import com.example.chat_server.model.Friendship;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface FriendshipRepository extends MongoRepository<Friendship, String> {
    // Cũng là chỗ M3/M4 hỏi "hai người có là bạn không"
    boolean existsByPairKey(String pairKey);
}
