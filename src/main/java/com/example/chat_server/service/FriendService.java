package com.example.chat_server.service;

import com.example.chat_server.dto.FriendRequestResponse;
import com.example.chat_server.dto.PageResponse;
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
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class FriendService {

    public static final int DAILY_REQUEST_LIMIT = 30;
    private static final Duration LIMIT_WINDOW = Duration.ofHours(24);
    private static final int DEFAULT_PAGE = 20;
    private static final int MAX_PAGE = 100;
    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi");

    private final FriendRequestRepository requestRepository;
    private final FriendshipRepository friendshipRepository;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final EventPublisher events;

    public FriendService(FriendRequestRepository requestRepository,
                         FriendshipRepository friendshipRepository,
                         UserRepository userRepository,
                         MongoTemplate mongoTemplate,
                         EventPublisher events) {
        this.requestRepository = requestRepository;
        this.friendshipRepository = friendshipRepository;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.events = events;
    }

    // ---- Danh sách bạn bè (B1) ----

    // shortcut: sắp xếp cả danh sách trong bộ nhớ, ổn với ~100 người; khi danh sách lên vài nghìn thì chuyển sang query Mongo có collation
    public PageResponse<UserSummary> friends(String meId, String cursor, Integer limit) {
        int size = clamp(limit);
        Comparator<UserSummary> order = friendOrder();
        UserSummary after = cursor == null || cursor.isEmpty() ? null : decodeFriendCursor(cursor);

        List<String> ids = friendshipRepository.findByUserIds(meId).stream().map(f -> f.otherThan(meId)).toList();
        List<UserSummary> sorted = userRepository.findAllById(ids).stream()
                .map(UserSummary::from)
                .filter(u -> after == null || order.compare(u, after) > 0)
                .sorted(order)
                .toList();

        List<UserSummary> page = sorted.subList(0, Math.min(size, sorted.size()));
        String next = sorted.size() > size ? encode(nameOf(page.getLast()) + "\u0000" + page.getLast().id()) : null;
        return new PageResponse<>(page, next);
    }

    // B2: idempotent, không gửi sự kiện
    public void unfriend(String meId, String userId) {
        friendshipRepository.deleteByPairKey(Friendship.pairKey(meId, userId));
    }

    // ---- Lời mời (B3–B9) ----

    public PageResponse<FriendRequestResponse> requests(String meId, String direction, String cursor, Integer limit) {
        String side = switch (direction == null ? "" : direction) {
            case "incoming" -> "toId";
            case "outgoing" -> "fromId";
            default -> throw Errors.invalid("direction");
        };
        int size = clamp(limit);

        Criteria criteria = Criteria.where(side).is(meId).and("status").is(FriendRequest.PENDING);
        if (cursor != null && !cursor.isEmpty()) {
            // Mới nhất trước: trang sau là các lời mời cũ hơn mục cuối của trang trước
            String[] parts = decode(cursor).split(":", 2);
            if (parts.length != 2 || !ObjectId.isValid(parts[1]) || !parts[0].matches("\\d{1,19}")) {
                throw Errors.invalid("cursor");
            }
            Instant at = Instant.ofEpochMilli(Long.parseLong(parts[0]));
            criteria = criteria.orOperator(
                    Criteria.where("createdAt").lt(at),
                    Criteria.where("createdAt").is(at).and("_id").lt(new ObjectId(parts[1])));
        }
        Query query = Query.query(criteria)
                .with(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id")))
                .limit(size + 1);
        List<FriendRequest> found = mongoTemplate.find(query, FriendRequest.class);

        List<FriendRequest> page = found.subList(0, Math.min(size, found.size()));
        String next = found.size() > size
                ? encode(page.getLast().getCreatedAt().toEpochMilli() + ":" + page.getLast().getId())
                : null;
        return new PageResponse<>(toResponses(page), next);
    }

    public FriendRequestResponse send(String meId, String toUserId) {
        if (toUserId == null || !ObjectId.isValid(toUserId) || toUserId.equals(meId)) {
            throw Errors.invalid("toUserId");
        }
        User me = userRepository.findById(meId).orElseThrow(Errors::notFound);
        User target = userRepository.findById(toUserId).orElseThrow(Errors::notFound);
        String pair = Friendship.pairKey(meId, toUserId);

        // Vòng lặp chỉ chạy lại khi thua cuộc đua với người kia (index pending_pair là khoá theo cặp)
        for (int attempt = 0; attempt < 3; attempt++) {
            if (friendshipRepository.existsByPairKey(pair)) {
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ALREADY_FRIENDS, "Already friends");
            }
            Optional<FriendRequest> pending = requestRepository.findByPairKeyAndStatus(pair, FriendRequest.PENDING);
            if (pending.isPresent() && pending.get().getFromId().equals(meId)) {
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REQUEST_EXISTS, "A pending request already exists");
            }
            checkDailyLimit(meId);
            Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

            if (pending.isPresent()) {
                // Người kia đã mời mình: tự chấp nhận (B4)
                if (close(pending.get().getId(), "toId", meId, FriendRequest.ACCEPTED) == null) {
                    continue; // lời mời vừa bị thu hồi
                }
                makeFriends(pair, meId, toUserId, now);
                FriendRequest mine = requestRepository.insert(new FriendRequest(meId, toUserId, FriendRequest.ACCEPTED, now));
                events.publish(toUserId, "friend.accepted", Map.of("user", UserSummary.from(me)));
                return toResponse(mine, me, target);
            }

            FriendRequest created;
            try {
                created = requestRepository.insert(new FriendRequest(meId, toUserId, FriendRequest.PENDING, now));
            } catch (DuplicateKeyException e) {
                continue;
            }
            FriendRequestResponse response = toResponse(created, me, target);
            events.publish(toUserId, "friend.requested", response);
            return response;
        }
        throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REQUEST_EXISTS, "A pending request already exists");
    }

    public FriendRequestResponse accept(String meId, String requestId) {
        FriendRequest request = close(requestId, "toId", meId, FriendRequest.ACCEPTED);
        if (request == null) {
            throw Errors.notFound();
        }
        makeFriends(request.getPairKey(), request.getFromId(), request.getToId(), request.getRespondedAt());
        FriendRequestResponse response = toResponses(List.of(request)).getFirst();
        events.publish(request.getFromId(), "friend.accepted", Map.of("user", response.to()));
        return response;
    }

    public void decline(String meId, String requestId) {
        if (close(requestId, "toId", meId, FriendRequest.DECLINED) == null) {
            throw Errors.notFound();
        }
    }

    public void withdraw(String meId, String requestId) {
        if (close(requestId, "fromId", meId, FriendRequest.CANCELLED) == null) {
            throw Errors.notFound();
        }
    }

    // Đóng nguyên tử một lời mời còn pending của đúng người; null nếu không có (B9)
    private FriendRequest close(String requestId, String ownerField, String meId, String status) {
        if (requestId == null || !ObjectId.isValid(requestId)) {
            return null;
        }
        return mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(new ObjectId(requestId))
                        .and(ownerField).is(meId)
                        .and("status").is(FriendRequest.PENDING)),
                new Update().set("status", status).set("respondedAt", Instant.now().truncatedTo(ChronoUnit.MILLIS)),
                FindAndModifyOptions.options().returnNew(true),
                FriendRequest.class);
    }

    private void makeFriends(String pair, String a, String b, Instant now) {
        try {
            mongoTemplate.upsert(Query.query(Criteria.where("pairKey").is(pair)),
                    new Update().setOnInsert("userIds", List.of(a, b)).setOnInsert("createdAt", now),
                    Friendship.class);
        } catch (DuplicateKeyException e) {
            // Upsert song song: quan hệ đã được tạo bởi request kia
        }
    }

    // B5: 30 lời mời / 24 giờ trượt; Retry-After = lúc lời mời cũ nhất trong cửa sổ hết hạn
    private void checkDailyLimit(String meId) {
        Instant now = Instant.now();
        Instant windowStart = now.minus(LIMIT_WINDOW);
        // shortcut: đếm rồi mới ghi nên hai request đúng lúc ở mức 29 có thể cùng lọt; chấp nhận với ~100 người dùng
        if (requestRepository.countByFromIdAndCreatedAtAfter(meId, windowStart) < DAILY_REQUEST_LIMIT) {
            return;
        }
        long retryAfter = requestRepository.findFirstByFromIdAndCreatedAtAfterOrderByCreatedAtAsc(meId, windowStart)
                .map(oldest -> (long) Math.ceil(Duration.between(now, oldest.getCreatedAt().plus(LIMIT_WINDOW)).toMillis() / 1000.0))
                .orElse(1L);
        retryAfter = Math.max(1, retryAfter);
        throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.FRIEND_REQUEST_LIMIT,
                "Friend request limit reached", Map.of("retryAfterSec", retryAfter));
    }

    // ---- Tiện ích ----

    private List<FriendRequestResponse> toResponses(List<FriendRequest> requests) {
        Set<String> ids = new HashSet<>();
        requests.forEach(r -> { ids.add(r.getFromId()); ids.add(r.getToId()); });
        Map<String, User> users = userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return requests.stream()
                .filter(r -> users.containsKey(r.getFromId()) && users.containsKey(r.getToId()))
                .map(r -> toResponse(r, users.get(r.getFromId()), users.get(r.getToId())))
                .toList();
    }

    private static FriendRequestResponse toResponse(FriendRequest r, User from, User to) {
        return new FriendRequestResponse(r.getId(), UserSummary.from(from), UserSummary.from(to), r.getStatus(), r.getCreatedAt());
    }

    // Theo tên, không phân biệt hoa thường và dấu (collation tiếng Việt), đồng hạng thì theo id
    private static Comparator<UserSummary> friendOrder() {
        Collator collator = Collator.getInstance(VIETNAMESE);
        collator.setStrength(Collator.PRIMARY);
        return Comparator.<UserSummary, String>comparing(FriendService::nameOf, collator).thenComparing(UserSummary::id);
    }

    private static String nameOf(UserSummary user) {
        return user.displayName() == null ? "" : user.displayName();
    }

    private static UserSummary decodeFriendCursor(String cursor) {
        String[] parts = decode(cursor).split("\u0000", 2);
        if (parts.length != 2 || !ObjectId.isValid(parts[1])) {
            throw Errors.invalid("cursor");
        }
        return new UserSummary(parts[1], parts[0], null);
    }

    private static int clamp(Integer limit) {
        return limit == null || limit < 1 ? DEFAULT_PAGE : Math.min(limit, MAX_PAGE);
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String cursor) {
        try {
            return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw Errors.invalid("cursor");
        }
    }
}
