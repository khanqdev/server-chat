package com.example.chat_server.security;

import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

@Component
public class JwtChannelInterceptor implements ChannelInterceptor {

    // Contract mục 3: client chỉ được subscribe hai kênh riêng của mình
    private static final Set<String> ALLOWED_SUBSCRIPTIONS = Set.of("/user/queue/events", "/user/queue/acks");

    private final JwtTokenProvider jwtTokenProvider;
    private final WsSessionExpiry sessionExpiry;

    public JwtChannelInterceptor(JwtTokenProvider jwtTokenProvider, WsSessionExpiry sessionExpiry) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.sessionExpiry = sessionExpiry;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (StompCommand.CONNECT.equals(command)) {
            String authHeader = accessor.getFirstNativeHeader("Authorization");
            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                throw new StompAuthException(ErrorCode.UNAUTHORIZED, "Thiếu token xác thực trong frame CONNECT");
            }
            JwtTokenProvider.AccessToken token;
            try {
                token = jwtTokenProvider.parse(authHeader.substring(7));
            } catch (ApiException e) {
                throw new StompAuthException(e.getCode(), e.getMessage());
            }
            // Principal = username để RealtimeEventPublisher (convertAndSendToUser) tới mọi phiên của người đó
            accessor.setUser(new UsernamePasswordAuthenticationToken(token.subject(), null, List.of()));
            sessionExpiry.schedule(accessor.getSessionId(), token.expiresAt());
        } else if (SimpMessageType.MESSAGE.equals(accessor.getMessageType())
                || StompCommand.SUBSCRIBE.equals(command)) {
            if (accessor.getUser() == null) {
                throw new StompAuthException(ErrorCode.UNAUTHORIZED, "Phiên WebSocket chưa được xác thực");
            }
            if (StompCommand.SUBSCRIBE.equals(command) && !ALLOWED_SUBSCRIPTIONS.contains(accessor.getDestination())) {
                throw new StompAuthException(ErrorCode.FORBIDDEN, "Không được subscribe kênh này");
            }
            // SEND (và frame MESSAGE giả) chỉ được vào /app/**; nếu không client tự đẩy sự kiện giả vào /user/... của người khác
            if (!StompCommand.SUBSCRIBE.equals(command)
                    && (accessor.getDestination() == null || !accessor.getDestination().startsWith("/app/"))) {
                throw new StompAuthException(ErrorCode.FORBIDDEN, "Không được gửi tới kênh này");
            }
        }
        return message;
    }
}
