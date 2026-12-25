package com.example.chat_server.repository;

import com.example.chat_server.model.Message;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Optional;

public interface MessageRepository extends MongoRepository<Message, String> {
    Optional<Message> findBySenderIdAndClientMsgId(String senderId, String clientMsgId);
}
