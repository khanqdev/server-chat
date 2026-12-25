package com.example.chat_server;

import com.example.chat_server.model.PushSubscriptionDoc;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.UserRepository;
import com.example.chat_server.security.JwtTokenProvider;
import com.example.chat_server.service.PushGateway;
import com.example.chat_server.service.TokenService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class PushIT {

    private static final PushTestKeys.Keys VAPID = PushTestKeys.generate();
    private static final String SUBSCRIPTIONS = "/api/v1/push/subscriptions";

    @DynamicPropertySource
    static void vapid(DynamicPropertyRegistry registry) {
        registry.add("app.push.vapid-public-key", VAPID::publicKey);
        registry.add("app.push.vapid-private-key", VAPID::privateKey);
        registry.add("app.push.vapid-subject", () -> "mailto:test@example.com");
    }

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired UserRepository userRepository;
    @Autowired JwtTokenProvider jwt;
    @Autowired TokenService tokenService;
    @MockitoBean PushGateway gateway;
    @LocalServerPort int port;

    @BeforeEach
    void clean() {
        mongo.getCollectionNames().forEach(c -> mongo.remove(new Query(), c));
    }

    private User user(String name) {
        User u = new User();
        u.setUsername("u" + UUID.randomUUID().toString().substring(0, 8));
        u.setEmail(u.getUsername() + "@example.com");
        u.setFullName(name);
        return userRepository.save(u);
    }

    private ResultActions call(User who, MockHttpServletRequestBuilder request, String json) throws Exception {
        request.header("Authorization", "Bearer " + jwt.generateToken(who.getUsername()));
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(request);
    }

    private static String subscription(String endpoint) {
        return "{\"endpoint\":\"" + endpoint + "\",\"keys\":{\"p256dh\":\"" + PushTestKeys.generate().publicKey()
                + "\",\"auth\":\"" + PushTestKeys.auth() + "\"}}";
    }

    private long count(User owner) {
        return mongo.findAll(PushSubscriptionDoc.class).stream().filter(s -> s.userId().equals(owner.getId())).count();
    }

    @Test
    void subscriptionsBelongToOneUserAndOnlyTheirOwnerCanDeleteThem() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        call(an, get("/api/v1/push/vapid-public-key"), null).andExpect(jsonPath("$.publicKey").value(VAPID.publicKey()));

        String endpoint = "https://fcm.googleapis.com/fcm/send/one";
        call(an, post(SUBSCRIPTIONS), subscription("https://127.0.0.1/x")).andExpect(status().isBadRequest());
        call(an, post(SUBSCRIPTIONS), "{\"endpoint\":\"" + endpoint + "\",\"keys\":{\"p256dh\":\"AA\",\"auth\":\"AA\"}}")
                .andExpect(status().isBadRequest());
        call(an, post(SUBSCRIPTIONS), subscription(endpoint)).andExpect(status().isNoContent());
        call(binh, post(SUBSCRIPTIONS), subscription(endpoint)).andExpect(status().isNoContent());
        assertThat(count(an)).isZero();
        assertThat(count(binh)).isOne();

        String delete = "{\"endpoint\":\"" + endpoint + "\"}";
        call(an, delete(SUBSCRIPTIONS), delete).andExpect(status().isNoContent());
        assertThat(count(binh)).isOne();
        call(binh, delete(SUBSCRIPTIONS), delete).andExpect(status().isNoContent());
        assertThat(count(binh)).isZero();

        for (int i = 0; i < 12; i++) {
            call(an, post(SUBSCRIPTIONS), subscription(endpoint + i)).andExpect(status().isNoContent());
        }
        assertThat(count(an)).isEqualTo(10);
        // Thu hồi mọi phiên (đổi mật khẩu) thì cũng ngừng push
        tokenService.revokeAll(an.getId());
        assertThat(count(an)).isZero();
    }

    @Test
    void aMessageIsPushedUnlessTheRecipientHasThatConversationFocused() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        when(gateway.post(any())).thenReturn(201);
        call(binh, post(SUBSCRIPTIONS), subscription("https://web.push.apple.com/binh")).andExpect(status().isNoContent());
        String conversationId = JsonPath.read(call(an, post("/api/v1/conversations/direct"),
                "{\"userId\":\"" + binh.getId() + "\"}").andReturn().getResponse().getContentAsString(), "$.id");

        send(an, conversationId);
        verify(gateway, timeout(5000).times(1)).post(any());

        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new JacksonJsonMessageConverter());
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + jwt.generateToken(binh.getUsername()));
        StompSession session = client.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(),
                headers, new StompSessionHandlerAdapter() {}).get(5, TimeUnit.SECONDS);
        session.send("/app/focus", Map.of("conversationId", conversationId));
        Thread.sleep(500);
        send(an, conversationId);
        verify(gateway, after(1000).times(1)).post(any());

        session.send("/app/focus", java.util.Collections.singletonMap("conversationId", null));
        Thread.sleep(500);
        send(an, conversationId);
        verify(gateway, timeout(5000).times(2)).post(any());

        // Ngắt kết nối khi đang focus: lại nhận push
        session.send("/app/focus", Map.of("conversationId", conversationId));
        Thread.sleep(500);
        session.disconnect();
        Thread.sleep(500);
        send(an, conversationId);
        verify(gateway, timeout(5000).times(3)).post(any());
        client.stop();
    }

    private void send(User from, String conversationId) throws Exception {
        call(from, post("/api/v1/conversations/" + conversationId + "/messages"),
                "{\"clientMsgId\":\"" + UUID.randomUUID() + "\",\"content\":\"chao\"}").andExpect(status().isCreated());
    }
}
