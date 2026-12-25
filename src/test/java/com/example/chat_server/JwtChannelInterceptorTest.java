package com.example.chat_server;

import com.example.chat_server.security.JwtChannelInterceptor;
import com.example.chat_server.security.StompAuthException;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtChannelInterceptorTest {

    // Client Java không gửi được frame MESSAGE nên kiểm tra thẳng interceptor
    @Test
    void forgedSendAndMessageFramesAreRejected() {
        JwtChannelInterceptor interceptor = new JwtChannelInterceptor(null, null);
        for (StompCommand command : new StompCommand[]{StompCommand.SEND, StompCommand.MESSAGE}) {
            StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
            accessor.setDestination("/queue/events-user123");
            accessor.setUser(() -> "an");
            accessor.setLeaveMutable(true);
            assertThatThrownBy(() -> interceptor.preSend(
                    MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), null))
                    .isInstanceOf(StompAuthException.class);
        }
    }
}
