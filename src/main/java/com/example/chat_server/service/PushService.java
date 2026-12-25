package com.example.chat_server.service;

import com.example.chat_server.dto.PushSubscriptionBody;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.Conversation;
import com.example.chat_server.model.Message;
import com.example.chat_server.model.PushSubscriptionDoc;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.ConversationRepository;
import com.example.chat_server.repository.MessageRepository;
import com.example.chat_server.repository.PushSubscriptionRepository;
import com.example.chat_server.repository.UserRepository;
import com.zerodeplibs.webpush.PushSubscription;
import com.zerodeplibs.webpush.VAPIDKeyPair;
import com.zerodeplibs.webpush.VAPIDKeyPairs;
import com.zerodeplibs.webpush.httpclient.StandardHttpClientRequestPreparer;
import com.zerodeplibs.webpush.key.PrivateKeySources;
import com.zerodeplibs.webpush.key.PublicKeySources;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.net.URI;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

// Web push (M6-01). Thiếu VAPID_* thì API trả 503 và không gửi gì. Mọi lần gửi chạy ngoài luồng của request.
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    private static final int BODY_MAX = 50;
    // Chặn một tài khoản đăng ký hàng loạt endpoint để khuếch đại số request server gửi ra
    static final int SUBSCRIPTIONS_PER_USER = 10;

    private final UserService userService;
    private final UserRepository users;
    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final PushSubscriptionRepository subscriptions;
    private final MongoTemplate mongo;
    private final FocusRegistry focus;
    private final PushGateway gateway;
    private final ObjectMapper json;
    private final String publicKey;
    private final String subject;
    // null = chưa cấu hình
    private final VAPIDKeyPair keyPair;
    // Hàng đợi đầy thì bỏ push, không bao giờ làm chậm hay hỏng việc gửi tin
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1000), Thread.ofPlatform().daemon().name("push-", 0).factory(),
            (task, pool) -> log.warn("Push queue is full; dropping a notification"));

    public PushService(UserService userService, UserRepository users, ConversationRepository conversations,
                       MessageRepository messages, PushSubscriptionRepository subscriptions, MongoTemplate mongo,
                       FocusRegistry focus, PushGateway gateway, ObjectMapper json,
                       @Value("${app.push.vapid-public-key:}") String publicKey,
                       @Value("${app.push.vapid-private-key:}") String privateKey,
                       @Value("${app.push.vapid-subject:}") String subject) {
        this.userService = userService;
        this.users = users;
        this.conversations = conversations;
        this.messages = messages;
        this.subscriptions = subscriptions;
        this.mongo = mongo;
        this.focus = focus;
        this.gateway = gateway;
        this.json = json;
        this.publicKey = publicKey;
        this.subject = subject;
        this.keyPair = publicKey.isBlank() || privateKey.isBlank() || subject.isBlank()
                ? null : keyPair(publicKey, privateKey);
        executor.allowCoreThreadTimeOut(true);
    }

    // Định dạng chuẩn của VAPID: base64url của điểm công khai 65 byte và số riêng 32 byte
    private static VAPIDKeyPair keyPair(String publicKey, String privateKey) {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            ECPrivateKey key = (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(
                    new BigInteger(1, Base64.getUrlDecoder().decode(privateKey)),
                    parameters.getParameterSpec(ECParameterSpec.class)));
            return VAPIDKeyPairs.of(PrivateKeySources.ofECPrivateKey(key),
                    PublicKeySources.ofUncompressedBytes(Base64.getUrlDecoder().decode(publicKey)));
        } catch (GeneralSecurityException | RuntimeException e) {
            // Không kèm cause: thông báo lỗi có thể chứa một phần khóa
            throw new IllegalStateException("VAPID_PUBLIC_KEY / VAPID_PRIVATE_KEY are not valid base64url P-256 keys");
        }
    }

    public String publicKey() {
        requireConfigured();
        return publicKey;
    }

    public void subscribe(String username, PushSubscriptionBody body) {
        requireConfigured();
        User me = userService.requireCurrent(username);
        if (!PushEndpoints.isAllowed(body.endpoint())) {
            throw UserService.invalid("endpoint", "endpoint is not a supported push service");
        }
        checkKeys(body.keys());
        mongo.upsert(Query.query(Criteria.where("endpoint").is(body.endpoint())),
                new Update().set("userId", me.getId()).set("p256dh", body.keys().p256dh())
                        .set("auth", body.keys().auth()).set("createdAt", Instant.now()),
                PushSubscriptionDoc.class);
        List<PushSubscriptionDoc> mine = subscriptions.findByUserIdOrderByCreatedAtDesc(me.getId());
        if (mine.size() > SUBSCRIPTIONS_PER_USER) {
            subscriptions.deleteAll(mine.subList(SUBSCRIPTIONS_PER_USER, mine.size()));
        }
    }

    public void unsubscribe(String username, String endpoint) {
        requireConfigured();
        User me = userService.requireCurrent(username);
        if (endpoint == null) {
            throw UserService.invalid("endpoint", "endpoint is required");
        }
        subscriptions.deleteByUserIdAndEndpoint(me.getId(), endpoint);
    }

    private static void checkKeys(PushSubscriptionBody.Keys keys) {
        try {
            if (keys != null && Base64.getUrlDecoder().decode(keys.auth()).length == 16) {
                PublicKeySources.ofUncompressedBytes(Base64.getUrlDecoder().decode(keys.p256dh())).extract();
                return;
            }
        } catch (RuntimeException e) {
            // rơi xuống lỗi chung bên dưới
        }
        throw UserService.invalid("keys", "keys are invalid");
    }

    private void requireConfigured() {
        if (keyPair == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.INTERNAL_ERROR,
                    "Web push is not configured");
        }
    }

    // Gọi sau khi một tin của người dùng đã được lưu
    void messageSent(String messageId) {
        if (keyPair != null) {
            executor.execute(() -> {
                try {
                    fanOut(messageId);
                } catch (RuntimeException e) {
                    log.warn("Could not prepare push for message {}: {}", messageId, e.getClass().getSimpleName());
                }
            });
        }
    }

    // Đọc lại tin và thành viên ở đây: vừa bị thu hồi hay vừa rời nhóm thì không nhận
    private void fanOut(String messageId) {
        Message m = messages.findById(messageId).orElse(null);
        if (m == null || m.isRecalled() || m.isSystem()) {
            return;
        }
        Conversation c = conversations.findById(m.getConversationId()).orElse(null);
        if (c == null) {
            return;
        }
        List<String> recipients = c.getParticipants().stream()
                .filter(p -> !p.userId().equals(m.getSenderId()) && p.visibleAfter() < m.getSeq())
                .map(Conversation.Participant::userId).toList();
        List<PushSubscriptionDoc> targets = subscriptions.findByUserIdIn(recipients);
        if (targets.isEmpty()) {
            return;
        }
        Set<String> needed = new HashSet<>(recipients);
        needed.add(m.getSenderId());
        c.getParticipants().stream().limit(3).forEach(p -> needed.add(p.userId()));
        Map<String, User> byId = new HashMap<>();
        users.findAllById(needed).forEach(u -> byId.put(u.getId(), u));

        User sender = byId.get(m.getSenderId());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "message.new");
        payload.put("conversationId", c.getId());
        payload.put("title", c.isGroup() ? ChatService.groupName(c, byId) : sender == null ? "" : sender.getFullName());
        payload.put("body", m.getContent() == null ? null : cut(m.getContent()));
        payload.put("messageType", m.getType() == null ? "text" : m.getType());
        payload.put("seq", m.getSeq());
        String text = json.writeValueAsString(payload);

        for (PushSubscriptionDoc target : targets) {
            User user = byId.get(target.userId());
            if (user != null && !focus.isFocused(user.getUsername(), c.getId())) {
                executor.execute(() -> deliver(target, text));
            }
        }
    }

    // Không log endpoint hay khóa: endpoint là một URL bí mật
    private void deliver(PushSubscriptionDoc target, String text) {
        // Kiểm tra lại: danh sách cho phép có thể đã đổi sau khi đăng ký
        if (!PushEndpoints.isAllowed(target.endpoint())) {
            return;
        }
        try {
            PushSubscription subscription = new PushSubscription();
            subscription.setEndpoint(target.endpoint());
            PushSubscription.Keys keys = new PushSubscription.Keys();
            keys.setP256dh(target.p256dh());
            keys.setAuth(target.auth());
            subscription.setKeys(keys);
            int status = gateway.post(StandardHttpClientRequestPreparer.getBuilder()
                    .pushSubscription(subscription)
                    .vapidJWTSubject(subject)
                    .pushMessage(text)
                    .ttl(1, TimeUnit.DAYS)
                    .build(keyPair)
                    .toRequestBuilder().timeout(Duration.ofSeconds(10)).build());
            if (status == 404 || status == 410) {
                subscriptions.deleteById(target.id());
            } else if (status >= 300) {
                log.warn("Push service {} answered {}", URI.create(target.endpoint()).getHost(), status);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Could not push to subscription {}: {}", target.id(), e.getClass().getSimpleName());
        }
    }

    // 50 ký tự đầu, không cắt đôi một emoji
    private static String cut(String content) {
        if (content.length() <= BODY_MAX) {
            return content;
        }
        return content.substring(0, Character.isHighSurrogate(content.charAt(BODY_MAX - 1)) ? BODY_MAX - 1 : BODY_MAX);
    }

    @PreDestroy
    void close() {
        executor.shutdownNow();
    }
}
