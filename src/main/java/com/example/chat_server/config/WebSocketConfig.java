package com.example.chat_server.config;

import com.example.chat_server.security.JwtChannelInterceptor;
import com.example.chat_server.security.StompErrorHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final JwtChannelInterceptor jwtChannelInterceptor;
    private final StompErrorHandler stompErrorHandler;

    // Frontend (Vercel) kết nối WebSocket thẳng tới server nên phải liệt kê origin được phép
    @Value("${app.cors.allowed-origins}")
    private String[] allowedOrigins;

    public WebSocketConfig(@Lazy JwtChannelInterceptor jwtChannelInterceptor, StompErrorHandler stompErrorHandler) {
        this.jwtChannelInterceptor = jwtChannelInterceptor;
        this.stompErrorHandler = stompErrorHandler;
    }

    // Dùng cho heartbeat của broker và hẹn giờ đóng phiên khi token hết hạn
    @Bean
    public ThreadPoolTaskScheduler wsTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("ws-");
        return scheduler;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // Contract mục 3: chỉ có kênh riêng /user/queue/events và /user/queue/acks; heartbeat 10 giây
        registry.enableSimpleBroker("/queue")
                .setHeartbeatValue(new long[]{10_000, 10_000})
                .setTaskScheduler(wsTaskScheduler());
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    // STOMP trên WebSocket thuần, không SockJS
    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws").setAllowedOriginPatterns(allowedOrigins);
        registry.setErrorHandler(stompErrorHandler);
    }

    // JwtChannelInterceptor kiểm tra token ở CONNECT và chặn subscribe sai kênh
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(jwtChannelInterceptor);
    }
}
