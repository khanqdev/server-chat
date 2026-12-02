package com.example.chat_server.service;

import com.example.chat_server.dto.MeResponse;
import com.example.chat_server.dto.UserRelationResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.User;
import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.repository.BlockRepository;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import org.bson.types.ObjectId;
import com.example.chat_server.repository.UserRepository;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.springframework.beans.factory.annotation.Value;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class UserService {

    public static final int BIO_MAX = 160;
    private static final int SEARCHES_PER_MINUTE = 20;
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    // Quan hệ giữa tôi và một người; requestId chỉ có khi đang có lời mời chờ
    public record Relation(String relation, String requestId) {}

    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final FriendshipRepository friendshipRepository;
    private final FriendRequestRepository friendRequestRepository;
    private final BlockRepository blockRepository;
    private final boolean rateLimitEnabled;
    // Chống dò email: 20 lần tìm / phút / người (trong bộ nhớ của một instance)
    private final Cache<String, Bucket> searchBuckets = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterAccess(Duration.ofMinutes(5)).build();

    public UserService(UserRepository userRepository, MongoTemplate mongoTemplate,
                       FriendshipRepository friendshipRepository, FriendRequestRepository friendRequestRepository,
                       BlockRepository blockRepository,
                       @Value("${app.rate-limit.enabled:true}") boolean rateLimitEnabled) {
        this.rateLimitEnabled = rateLimitEnabled;
        this.blockRepository = blockRepository;
        this.friendshipRepository = friendshipRepository;
        this.friendRequestRepository = friendRequestRepository;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
    }

    // Người gọi luôn lấy từ token; user đã bị xóa thì coi như chưa đăng nhập
    public User requireCurrent(String username) {
        return userRepository.findByUsername(username).orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "Authentication is required"));
    }

    public MeResponse updateProfile(String username, Map<String, Object> body) {
        User me = requireCurrent(username);
        // Contract v0.3 (A1): trường lạ bị bỏ qua (kể cả avatarFileId cho tới M5); mọi trường sai được báo cùng lúc
        Update update = new Update();
        List<String> invalid = new ArrayList<>();
        if (body.containsKey("displayName")) {
            String name = body.get("displayName") instanceof String s ? s.trim() : "";
            if (name.length() < 2 || name.length() > 50) {
                invalid.add("displayName");
            } else {
                update.set("fullName", name);
            }
        }
        if (body.containsKey("bio")) {
            Object raw = body.get("bio");
            String bio = raw == null ? "" : raw instanceof String s ? s.trim() : null;
            if (bio == null || bio.length() > BIO_MAX) {
                invalid.add("bio");
            } else {
                update.set("bio", bio.isEmpty() ? null : bio);
            }
        }
        if (!invalid.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    "Invalid fields: " + String.join(", ", invalid), Map.of("fields", invalid));
        }

        // Chỉ $set các trường profile, không save() cả user để khỏi đè bộ đếm khóa đăng nhập
        if (!update.getUpdateObject().isEmpty()) {
            mongoTemplate.updateFirst(Query.query(Criteria.where("id").is(me.getId())), update, User.class);
        }
        return MeResponse.from(userRepository.findById(me.getId()).orElse(me));
    }

    // Tìm chính xác theo email (không liệt kê, không tìm một phần)
    public UserRelationResponse searchByEmail(String callerUsername, String email) {
        User me = requireCurrent(callerUsername);
        checkSearchLimit(me.getId());
        String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > 254 || !EMAIL.matcher(normalized).matches()) {
            throw invalid("email", "email is invalid");
        }
        User found = userRepository.findByEmail(normalized)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "User not found"));
        requireVisible(me, found);
        Relation relation = relationOf(me.getId(), found.getId());
        return new UserRelationResponse(UserSummary.of(found), null, relation.relation(), relation.requestId());
    }

    // Người đã chặn mình bị giấu: trả đúng 404 như user không tồn tại. Mình chặn họ thì vẫn thấy (relation = blocked).
    private void requireVisible(User viewer, User target) {
        if (blockRepository.existsByBlockerIdAndBlockedId(target.getId(), viewer.getId())
                && !blockRepository.existsByBlockerIdAndBlockedId(viewer.getId(), target.getId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "User not found");
        }
    }

    public UserRelationResponse publicProfile(String callerUsername, String userId) {
        User me = requireCurrent(callerUsername);
        User found = (ObjectId.isValid(userId) ? userRepository.findById(userId) : java.util.Optional.<User>empty())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "User not found"));
        requireVisible(me, found);
        Relation relation = relationOf(me.getId(), found.getId());
        return new UserRelationResponse(UserSummary.of(found), found.getBio(), relation.relation(), relation.requestId());
    }

    Relation relationOf(String meId, String otherId) {
        if (meId.equals(otherId)) {
            return new Relation("self", null);
        }
        if (blockRepository.existsByBlockerIdAndBlockedId(meId, otherId)) {
            return new Relation("blocked", null);
        }
        String pairKey = PairKey.of(meId, otherId);
        if (friendshipRepository.existsByPairKey(pairKey)) {
            return new Relation("friend", null);
        }
        return friendRequestRepository.findByPairKeyAndStatus(pairKey, FriendRequestStatus.PENDING)
                .map(r -> new Relation(r.getFromUserId().equals(meId) ? "outgoing_request" : "incoming_request", r.getId()))
                .orElse(new Relation("none", null));
    }

    private void checkSearchLimit(String meId) {
        if (!rateLimitEnabled) {
            return;
        }
        ConsumptionProbe probe = searchBuckets.get(meId, key -> Bucket.builder()
                        .addLimit(Bandwidth.builder().capacity(SEARCHES_PER_MINUTE)
                                .refillGreedy(SEARCHES_PER_MINUTE, Duration.ofMinutes(1)).build())
                        .build())
                .tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfter = Math.max(1, Duration.ofNanos(probe.getNanosToWaitForRefill()).toSeconds());
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.RATE_LIMITED,
                    "Too many searches", Map.of("retryAfterSec", retryAfter));
        }
    }

    static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message,
                Map.of("fields", List.of(field)));
    }
}
