package com.example.chat_server;

import com.example.chat_server.model.User;
import com.example.chat_server.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;
import java.time.Instant;
import com.example.chat_server.security.JwtTokenProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// STOMP thuần ở /ws (contract mục 3). Không dùng IntegrationTestBase vì cần SimpMessagingTemplate thật và cổng thật.
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class WebSocketIT {

    private static final String API = "/api/v1";

    @Autowired MockMvc mvc;
    @Autowired MongoTemplate mongo;
    @Autowired UserRepository userRepository;
    @Autowired JwtTokenProvider jwt;
    @Value("${app.jwt.secret}") String jwtSecret;

    @LocalServerPort int port;

    private WebSocketStompClient client;
    private ThreadPoolTaskScheduler scheduler;

    // Ghi lại mọi frame ERROR và message nhận được
    record Frame(StompHeaders headers, Object payload) {}

    static class Recorder extends StompSessionHandlerAdapter {
        final BlockingQueue<Frame> errors = new LinkedBlockingQueue<>();

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return Map.class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errors.add(new Frame(headers, payload));
        }
    }

    @BeforeEach
    void setUpClient() {
        mongo.getCollectionNames().forEach(c -> mongo.remove(new org.springframework.data.mongodb.core.query.Query(), c));
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.initialize();
        client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new JacksonJsonMessageConverter());
        client.setTaskScheduler(scheduler);
    }

    @AfterEach
    void tearDown() {
        client.stop();
        scheduler.shutdown();
    }

    private User user(String displayName, String email) {
        User user = new User();
        user.setUsername(email.substring(0, email.indexOf('@')) + System.nanoTime());
        user.setEmail(email);
        user.setFullName(displayName);
        user.setCreatedAt(Instant.now());
        return userRepository.save(user);
    }

    private String token(User user) {
        return jwt.generateToken(user.getUsername());
    }

    private MockHttpServletRequestBuilder as(User user, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + token(user));
    }

    private StompSession connect(String bearer, Recorder recorder) {
        StompHeaders connectHeaders = new StompHeaders();
        if (bearer != null) {
            connectHeaders.add("Authorization", "Bearer " + bearer);
        }
        try {
            return client.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), connectHeaders, recorder)
                    .get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null; // ERROR ở CONNECT: phiên không được mở, frame nằm trong recorder
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertError(Recorder recorder, String code) throws InterruptedException {
        Frame frame = recorder.errors.poll(5, TimeUnit.SECONDS);
        assertThat(frame).as("ERROR " + code).isNotNull();
        assertThat(frame.headers().getFirst("message")).isEqualTo(code);
        assertThat(((Map<String, Object>) frame.payload()).get("error")).isEqualTo(Map.of("code", code));
    }

    @Test
    void connectWithoutTokenGetsUnauthorized() throws Exception {
        Recorder recorder = new Recorder();
        connect(null, recorder);
        assertError(recorder, "UNAUTHORIZED");

        Recorder bad = new Recorder();
        connect("garbage", bad);
        assertError(bad, "UNAUTHORIZED");
    }

    @Test
    void connectWithExpiredTokenGetsTokenExpired() throws Exception {
        User an = user("An", "an@test.vn");
        Recorder recorder = new Recorder();
        connect(new JwtTokenProvider(jwtSecret, -1000).generateToken(an.getUsername()), recorder);
        assertError(recorder, "TOKEN_EXPIRED");
    }

    @Test
    void sessionIsClosedWhenTheTokenExpires() throws Exception {
        User an = user("An", "an@test.vn");
        Recorder recorder = new Recorder();
        StompSession session = connect(new JwtTokenProvider(jwtSecret, 1500).generateToken(an.getUsername()), recorder);
        assertThat(session).isNotNull();
        assertError(recorder, "TOKEN_EXPIRED");
    }

    @Test
    void subscribingToAnotherDestinationIsForbidden() throws Exception {
        User an = user("An", "an@test.vn");
        Recorder recorder = new Recorder();
        StompSession session = connect(token(an), recorder);
        session.subscribe("/topic/public", recorder);
        assertError(recorder, "FORBIDDEN");
    }

    @Test
    @SuppressWarnings("unchecked")
    void friendEventsReachEveryDeviceOfTheUser() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");

        Recorder phone = new Recorder();
        Recorder laptop = new Recorder();
        connect(token(binh), phone).subscribe("/user/queue/events", phone);
        connect(token(binh), laptop).subscribe("/user/queue/events", laptop);
        Recorder anEvents = new Recorder();
        connect(token(an), anEvents).subscribe("/user/queue/events", anEvents);
        Thread.sleep(500);

        mvc.perform(as(an, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"toUserId\":\"" + binh.getId() + "\"}")).andExpect(status().isCreated());

        for (Recorder device : new Recorder[]{phone, laptop}) {
            Frame frame = device.errors.poll(5, TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            Map<String, Object> event = (Map<String, Object>) frame.payload();
            assertThat(event.get("type")).isEqualTo("friend.requested");
            assertThat(event.get("ts")).isInstanceOf(String.class);
            Map<String, Object> data = (Map<String, Object>) event.get("data");
            assertThat(data.get("status")).isEqualTo("pending");
            assertThat(((Map<String, Object>) data.get("from")).get("id")).isEqualTo(an.getId());
        }

        // Bình gửi lại -> tự chấp nhận -> An nhận friend.accepted
        mvc.perform(as(binh, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"toUserId\":\"" + an.getId() + "\"}")).andExpect(status().isCreated());
        Frame accepted = anEvents.errors.poll(5, TimeUnit.SECONDS);
        assertThat(accepted).isNotNull();
        Map<String, Object> event = (Map<String, Object>) accepted.payload();
        assertThat(event.get("type")).isEqualTo("friend.accepted");
        assertThat(((Map<String, Object>) ((Map<String, Object>) event.get("data")).get("user")).get("id"))
                .isEqualTo(binh.getId());
    }

    private BlockingQueue<Frame> listen(User user, StompSession[] out, String destination) {
        Recorder recorder = new Recorder();
        StompSession session = connect(token(user), recorder);
        session.subscribe(destination, recorder);
        if (out != null) {
            out[0] = session;
        }
        return recorder.errors;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> next(BlockingQueue<Frame> queue) throws InterruptedException {
        Frame frame = queue.poll(5, TimeUnit.SECONDS);
        assertThat(frame).isNotNull();
        return (Map<String, Object>) frame.payload();
    }

    @Test
    @SuppressWarnings("unchecked")
    void messageSendAckEventsDeliveredAndRead() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Binh", "binh@test.vn");
        String conversationId = com.jayway.jsonpath.JsonPath.read(mvc.perform(as(an, post(API + "/conversations/direct"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + binh.getId() + "\"}"))
                .andReturn().getResponse().getContentAsString(), "$.id");

        StompSession[] anSession = new StompSession[1];
        StompSession[] binhSession = new StompSession[1];
        var anAcks = listen(an, anSession, "/user/queue/acks");
        var anEvents = listen(an, null, "/user/queue/events");
        var binhEvents = listen(binh, binhSession, "/user/queue/events");
        Thread.sleep(500);

        String clientMsgId = java.util.UUID.randomUUID().toString();
        Map<String, Object> send = Map.of("clientMsgId", clientMsgId, "conversationId", conversationId,
                "type", "text", "content", "chao");
        anSession[0].send("/app/messages.send", send);

        Map<String, Object> ack = next(anAcks);
        assertThat(ack).containsEntry("ok", true).containsEntry("clientMsgId", clientMsgId).doesNotContainKey("error");
        Map<String, Object> message = (Map<String, Object>) ack.get("message");
        assertThat(message).containsEntry("seq", 1).containsEntry("content", "chao");
        for (var queue : java.util.List.of(anEvents, binhEvents)) {
            // Kênh outbound đa luồng: không đảm bảo thứ tự giữa hai sự kiện
            assertThat(java.util.List.of(next(queue).get("type"), next(queue).get("type")))
                    .containsExactlyInAnyOrder("conversation.created", "message.new");
        }

        anSession[0].send("/app/messages.send", send);
        assertThat(((Map<String, Object>) next(anAcks).get("message")).get("id")).isEqualTo(message.get("id"));

        binhSession[0].send("/app/messages.delivered", Map.of("conversationId", conversationId, "seq", 1));
        assertThat(next(anEvents)).containsEntry("type", "delivery.updated")
                .containsEntry("data", Map.of("conversationId", conversationId, "userId", binh.getId(), "seq", 1));
        binhSession[0].send("/app/messages.read", Map.of("conversationId", conversationId, "seq", 1));
        assertThat(next(anEvents)).containsEntry("type", "read.updated");

        anSession[0].send("/app/messages.send", Map.of("clientMsgId", clientMsgId.replace(clientMsgId.substring(0, 8), "00000000"),
                "conversationId", "000000000000000000000000", "content", "x"));
        Map<String, Object> failed = next(anAcks);
        assertThat(failed).containsEntry("ok", false).containsEntry("error", Map.of("code", "NOT_FOUND"));
        assertThat(anSession[0].isConnected()).isTrue();
    }

    @Test
    void sendingOutsideAppIsForbiddenSoEventsCannotBeForged() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Binh", "binh@test.vn");
        var binhEvents = listen(binh, null, "/user/queue/events");
        Recorder attacker = new Recorder();
        StompSession session = connect(token(an), attacker);
        Thread.sleep(500);
        session.send("/user/" + binh.getUsername() + "/queue/events", Map.of("type", "message.new"));
        assertError(attacker, "FORBIDDEN");
        assertThat(binhEvents.poll(1, TimeUnit.SECONDS)).isNull();
    }
}
