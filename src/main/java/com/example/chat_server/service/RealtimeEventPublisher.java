package com.example.chat_server.service;

import com.example.chat_server.dto.RealtimeEvent;
import com.example.chat_server.model.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;

// Gửi sự kiện tới /user/queue/events của một người (ADR 0001). Không phụ thuộc endpoint WS nào.
@Service
public class RealtimeEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(RealtimeEventPublisher.class);

    private final SimpMessagingTemplate messagingTemplate;

    public RealtimeEventPublisher(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    // Best effort: trạng thái đã lưu rồi, lỗi gửi chỉ ghi log, client có thể tải lại qua REST
    public void publishToUser(User recipient, String type, Object data) {
        try {
            messagingTemplate.convertAndSendToUser(recipient.getUsername(), "/queue/events",
                    new RealtimeEvent(type, Instant.now().toString(), data));
        } catch (RuntimeException e) {
            log.warn("Could not publish {} to user {}: {}", type, recipient.getId(), e.getMessage());
        }
    }
}
