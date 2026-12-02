package com.example.chat_server.security;

import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;

import java.nio.charset.StandardCharsets;

// Contract mục 3: ERROR có header message = mã lỗi và body {"error":{"code":"..."}}; Spring đóng kết nối sau ERROR
@Component
public class StompErrorHandler extends StompSubProtocolErrorHandler {

    @Override
    public Message<byte[]> handleClientMessageProcessingError(Message<byte[]> clientMessage, Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof StompAuthException authEx) {
                return errorFrame(authEx.getCode(), null);
            }
        }
        return super.handleClientMessageProcessingError(clientMessage, ex);
    }

    // sessionId != null: frame gửi chủ động từ server (vd. token hết hạn giữa chừng)
    public static Message<byte[]> errorFrame(String code, String sessionId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.ERROR);
        accessor.setMessage(code);
        accessor.setContentType(MimeTypeUtils.APPLICATION_JSON);
        if (sessionId != null) {
            accessor.setSessionId(sessionId);
        }
        accessor.setLeaveMutable(true);
        byte[] body = ("{\"error\":{\"code\":\"" + code + "\"}}").getBytes(StandardCharsets.UTF_8);
        return MessageBuilder.createMessage(body, accessor.getMessageHeaders());
    }
}
