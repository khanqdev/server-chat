package com.example.chat_server.service;

import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Hội thoại đang mở của từng phiên WebSocket (/app/focus), trong bộ nhớ của một instance
@Component
public class FocusRegistry {

    private final Map<String, String> focused = new ConcurrentHashMap<>();
    private final SimpUserRegistry users;

    public FocusRegistry(@Lazy SimpUserRegistry users) {
        this.users = users;
    }

    public void focus(String sessionId, String conversationId) {
        if (conversationId == null || conversationId.length() > 24) {
            focused.remove(sessionId);
        } else {
            focused.put(sessionId, conversationId);
        }
    }

    // Chỉ tính phiên còn sống: frame focus xử lý trễ sau khi ngắt kết nối không chặn push mãi
    boolean isFocused(String username, String conversationId) {
        SimpUser user = users.getUser(username);
        return user != null && user.getSessions().stream()
                .anyMatch(s -> conversationId.equals(focused.get(s.getId())));
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        focused.remove(event.getSessionId());
    }
}
