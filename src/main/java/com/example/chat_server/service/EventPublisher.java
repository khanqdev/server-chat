package com.example.chat_server.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;

// Gửi sự kiện tới mọi phiên của một người qua /user/queue/events, vỏ { type, ts, data } của contract mục 3.3
@Service
public class EventPublisher {

    public record Event(String type, Instant ts, Object data) {}

    private final SimpMessagingTemplate messagingTemplate;

    public EventPublisher(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    public void publish(String userId, String type, Object data) {
        messagingTemplate.convertAndSendToUser(userId, "/queue/events", new Event(type, Instant.now(), data));
    }
}
