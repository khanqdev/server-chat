package com.example.chat_server.repository;

import com.example.chat_server.model.Block;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface BlockRepository extends MongoRepository<Block, String> {
    boolean existsByBlockerIdAndBlockedId(String blockerId, String blockedId);
}
