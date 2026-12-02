package com.example.chat_server.service;

import com.example.chat_server.dto.MeResponse;
import com.example.chat_server.dto.UserLookupResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.exception.Errors;
import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import com.example.chat_server.repository.UserRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class UserService {

    public static final int NAME_MIN = 2;
    public static final int NAME_MAX = 50;
    public static final int BIO_MAX = 160;
    private static final int SEARCHES_PER_MINUTE = 20;
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    public record Relation(String relation, String requestId) {}

    private final UserRepository userRepository;
    private final FriendshipRepository friendshipRepository;
    private final FriendRequestRepository friendRequestRepository;
    private final boolean rateLimitEnabled;
    // Chống dò email: 20 lần tìm / phút / người (chỉ trong bộ nhớ của một instance)
    private final Cache<String, Bucket> searchBuckets = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterAccess(Duration.ofMinutes(5)).build();

    public UserService(UserRepository userRepository,
                       FriendshipRepository friendshipRepository,
                       FriendRequestRepository friendRequestRepository,
                       @Value("${app.rate-limit.enabled:true}") boolean rateLimitEnabled) {
        this.userRepository = userRepository;
        this.friendshipRepository = friendshipRepository;
        this.friendRequestRepository = friendRequestRepository;
        this.rateLimitEnabled = rateLimitEnabled;
    }

    public User require(String userId) {
        // Token còn hạn nhưng tài khoản không còn: coi như chưa đăng nhập
        return userRepository.findById(userId).orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "User no longer exists"));
    }

    public MeResponse me(String userId) {
        return MeResponse.from(require(userId));
    }

    // Body partial: trường vắng mặt giữ nguyên, trường lạ bỏ qua; bio rỗng/null lưu null
    public MeResponse updateMe(String userId, Map<String, Object> body) {
        User user = require(userId);
        List<String> invalid = new ArrayList<>();
        String displayName = null;
        String bio = null;

        if (body.containsKey("displayName")) {
            if (body.get("displayName") instanceof String s && s.trim().length() >= NAME_MIN && s.trim().length() <= NAME_MAX) {
                displayName = s.trim();
            } else {
                invalid.add("displayName");
            }
        }
        if (body.containsKey("bio")) {
            Object raw = body.get("bio");
            if (raw == null) {
                bio = "";
            } else if (raw instanceof String s && s.trim().length() <= BIO_MAX) {
                bio = s.trim();
            } else {
                invalid.add("bio");
            }
        }
        if (!invalid.isEmpty()) {
            throw Errors.invalid(invalid.toArray(String[]::new));
        }

        if (displayName != null) {
            user.setFullName(displayName);
        }
        if (bio != null) {
            user.setBio(bio.isEmpty() ? null : bio);
        }
        return MeResponse.from(userRepository.save(user));
    }

    public UserLookupResponse searchByEmail(String meId, String rawEmail) {
        checkSearchLimit(meId);
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (!EMAIL.matcher(email).matches()) {
            throw Errors.invalid("email");
        }
        // Không có hoặc bị ẩn khỏi tìm kiếm (chưa có cài đặt này) đều trả cùng một 404
        User found = userRepository.findByEmail(email).orElseThrow(Errors::notFound);
        return lookup(meId, found);
    }

    public UserLookupResponse getById(String meId, String userId) {
        if (!ObjectId.isValid(userId)) {
            throw Errors.notFound();
        }
        return lookup(meId, userRepository.findById(userId).orElseThrow(Errors::notFound));
    }

    public Relation relation(String meId, String otherId) {
        if (meId.equals(otherId)) {
            return new Relation("self", null);
        }
        String pair = Friendship.pairKey(meId, otherId);
        if (friendshipRepository.existsByPairKey(pair)) {
            return new Relation("friend", null);
        }
        return friendRequestRepository.findByPairKeyAndStatus(pair, FriendRequest.PENDING)
                .map(r -> new Relation(r.getFromId().equals(meId) ? "outgoing_request" : "incoming_request", r.getId()))
                .orElse(new Relation("none", null));
    }

    private UserLookupResponse lookup(String meId, User user) {
        Relation relation = relation(meId, user.getId());
        return new UserLookupResponse(UserSummary.from(user), relation.relation(), relation.requestId());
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
}
