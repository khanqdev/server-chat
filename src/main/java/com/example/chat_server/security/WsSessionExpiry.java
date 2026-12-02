package com.example.chat_server.security;

import com.example.chat_server.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.MessageChannel;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

// Khi access token của một phiên STOMP hết hạn: gửi ERROR TOKEN_EXPIRED (Spring đóng kết nối), client refresh rồi nối lại
@Component
public class WsSessionExpiry {

    private final MessageChannel clientOutboundChannel;
    private final TaskScheduler scheduler;
    private final Map<String, ScheduledFuture<?>> timers = new ConcurrentHashMap<>();

    public WsSessionExpiry(@Lazy @Qualifier("clientOutboundChannel") MessageChannel clientOutboundChannel,
                           @Lazy @Qualifier("wsTaskScheduler") TaskScheduler scheduler) {
        this.clientOutboundChannel = clientOutboundChannel;
        this.scheduler = scheduler;
    }

    public void schedule(String sessionId, Instant expiresAt) {
        ScheduledFuture<?> previous = timers.put(sessionId, scheduler.schedule(() -> {
            timers.remove(sessionId);
            clientOutboundChannel.send(StompErrorHandler.errorFrame(ErrorCode.TOKEN_EXPIRED, sessionId));
        }, expiresAt));
        if (previous != null) {
            previous.cancel(false);
        }
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        ScheduledFuture<?> timer = timers.remove(event.getSessionId());
        if (timer != null) {
            timer.cancel(false);
        }
    }
}
