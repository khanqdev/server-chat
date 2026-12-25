package com.example.chat_server.service;

import com.example.chat_server.dto.FriendRequestDto;
import com.example.chat_server.dto.PageResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.BlockRepository;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import com.example.chat_server.repository.UserRepository;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.text.Collator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class FriendService {

    private final UserService userService;
    private final UserRepository userRepository;
    private final FriendRequestRepository requestRepository;
    private final FriendshipRepository friendshipRepository;
    private final BlockRepository blockRepository;
    private final MongoTemplate mongo;
    private final RealtimeEventPublisher publisher;
    private final int dailyLimit;
    private static final Duration LIMIT_WINDOW = Duration.ofHours(24);

    public FriendService(UserService userService, UserRepository userRepository,
                         FriendRequestRepository requestRepository, FriendshipRepository friendshipRepository,
                         BlockRepository blockRepository,
                         MongoTemplate mongo, RealtimeEventPublisher publisher,
                         @Value("${app.friend.request-daily-limit}") int dailyLimit) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.requestRepository = requestRepository;
        this.friendshipRepository = friendshipRepository;
        this.blockRepository = blockRepository;
        this.mongo = mongo;
        this.publisher = publisher;
        this.dailyLimit = dailyLimit;
    }

    // Luôn 201. Người kia đã mời mình thì tự chấp nhận và trả lời mời mới của mình với status accepted (contract v0.3, B4)
    public FriendRequestDto sendRequest(String username, String toUserId) {
        User me = userService.requireCurrent(username);
        if (toUserId == null || !ObjectId.isValid(toUserId) || toUserId.equals(me.getId())) {
            throw UserService.invalid("toUserId", "toUserId must be another user's id");
        }
        User to = userRepository.findById(toUserId).orElseThrow(this::notFound);
        // Chặn mình thắng nếu hai bên chặn nhau; kiểm tra trước mọi trạng thái khác để không dò được quan hệ
        if (blockRepository.existsByBlockerIdAndBlockedId(me.getId(), to.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.USER_BLOCKED, "You blocked this user; unblock first");
        }
        if (blockRepository.existsByBlockerIdAndBlockedId(to.getId(), me.getId())) {
            throw notFound(); // giống hệt user không tồn tại
        }
        String pairKey = PairKey.of(me.getId(), to.getId());

        // Chạy tối đa hai lượt: lượt hai chỉ xảy ra khi một request song song vừa chèn trước ta
        for (int attempt = 0; attempt < 2; attempt++) {
            if (friendshipRepository.existsByPairKey(pairKey)) {
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ALREADY_FRIENDS, "Already friends");
            }
            FriendRequest pending = requestRepository.findByPairKeyAndStatus(pairKey, FriendRequestStatus.PENDING)
                    .orElse(null);
            if (pending != null) {
                if (pending.getFromUserId().equals(me.getId())) {
                    throw requestExists();
                }
            }
            // Tự chấp nhận cũng tính vào hạn mức (B5)
            checkDailyLimit(me.getId());

            FriendRequest request = new FriendRequest();
            request.setFromUserId(me.getId());
            request.setToUserId(to.getId());
            request.setPairKey(pairKey);
            request.setCreatedAt(Instant.now());
            if (pending != null) {
                // Người kia đã mời mình: đồng ý lời mời đó (gửi friend.accepted cho họ), lưu lời mời của mình là accepted
                try {
                    accept(pending.getId(), me);
                } catch (ApiException e) {
                    continue; // lời mời kia vừa bị thu hồi: đánh giá lại
                }
                request.setStatus(FriendRequestStatus.ACCEPTED);
                request.setRespondedAt(request.getCreatedAt());
                requestRepository.save(request);
                return toDto(request, me, to);
            }
            request.setStatus(FriendRequestStatus.PENDING);
            try {
                requestRepository.save(request);
            } catch (DuplicateKeyException e) {
                // Không để lọt ra GlobalExceptionHandler (nó trả EMAIL_TAKEN); đánh giá lại ở lượt sau
                continue;
            }
            FriendRequestDto dto = toDto(request, me, to);
            publisher.publishToUser(to, "friend.requested", dto);
            return dto;
        }
        throw requestExists();
    }

    public FriendRequestDto accept(String username, String requestId) {
        return accept(requestId, userService.requireCurrent(username));
    }

    // Chỉ người nhận gọi được, và chỉ khi còn PENDING; findAndModify đảm bảo đúng một người thắng
    private FriendRequestDto accept(String requestId, User recipient) {
        FriendRequest request = transition(requestId, "toUserId", recipient.getId(), FriendRequestStatus.ACCEPTED);
        // shortcut: không dùng transaction, crash giữa hai ghi để lại request ACCEPTED mà chưa có friendship; nâng cấp khi cần
        mongo.upsert(Query.query(Criteria.where("pairKey").is(request.getPairKey())),
                new Update().setOnInsert("userIds", List.of(request.getFromUserId(), request.getToUserId()))
                        .setOnInsert("createdAt", Instant.now()),
                Friendship.class);
        User sender = userRepository.findById(request.getFromUserId()).orElseThrow(this::notFound);
        publisher.publishToUser(sender, "friend.accepted", Map.of("user", UserSummary.of(recipient)));
        return toDto(request, sender, recipient);
    }

    public void decline(String username, String requestId) {
        User me = userService.requireCurrent(username);
        transition(requestId, "toUserId", me.getId(), FriendRequestStatus.DECLINED);
    }

    // B5: 30 lời mời / 24 giờ trượt; Retry-After = lúc lời mời cũ nhất trong cửa sổ ra khỏi cửa sổ
    private void checkDailyLimit(String meId) {
        Instant now = Instant.now();
        Query window = Query.query(Criteria.where("fromUserId").is(meId).and("createdAt").gt(now.minus(LIMIT_WINDOW)));
        // shortcut: đếm rồi mới ghi nên hai request đúng lúc ở mức 29 có thể cùng lọt; chấp nhận với ~100 người dùng
        if (mongo.count(window, FriendRequest.class) < dailyLimit) {
            return;
        }
        FriendRequest oldest = mongo.findOne(window.with(Sort.by(Sort.Direction.ASC, "createdAt")), FriendRequest.class);
        long retryAfter = oldest == null ? 1
                : Math.max(1, (long) Math.ceil(Duration.between(now, oldest.getCreatedAt().plus(LIMIT_WINDOW)).toMillis() / 1000.0));
        throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.FRIEND_REQUEST_LIMIT,
                "Friend request limit reached", Map.of("retryAfterSec", retryAfter));
    }

    public void withdraw(String username, String requestId) {
        User me = userService.requireCurrent(username);
        transition(requestId, "fromUserId", me.getId(), FriendRequestStatus.CANCELLED);
    }

    // PENDING -> trạng thái mới, với điều kiện người gọi đúng vai; không khớp (không tồn tại/không phải của mình/đã xử lý) đều là 404
    private FriendRequest transition(String requestId, String roleField, String userId, FriendRequestStatus to) {
        FriendRequest r = mongo.findAndModify(
                Query.query(Criteria.where("id").is(requestId).and(roleField).is(userId)
                        .and("status").is(FriendRequestStatus.PENDING)),
                new Update().set("status", to).set("respondedAt", Instant.now()),
                FindAndModifyOptions.options().returnNew(true), FriendRequest.class);
        if (r == null) {
            throw notFound();
        }
        return r;
    }

    public PageResponse<FriendRequestDto> listRequests(String username, String direction, String cursor, Integer limit) {
        boolean incoming = "incoming".equals(direction);
        if (!incoming && !"outgoing".equals(direction)) {
            throw UserService.invalid("direction", "direction must be incoming or outgoing");
        }
        int size = checkLimit(limit);
        User me = userService.requireCurrent(username);

        Criteria c = Criteria.where(incoming ? "toUserId" : "fromUserId").is(me.getId())
                .and("status").is(FriendRequestStatus.PENDING);
        if (cursor != null) {
            PageCursor pc = PageCursor.decode(cursor);
            Instant ts;
            try {
                ts = Instant.ofEpochMilli(Long.parseLong(pc.key()));
            } catch (NumberFormatException e) {
                throw UserService.invalid("cursor", "cursor is invalid");
            }
            if (!ObjectId.isValid(pc.id())) {
                throw UserService.invalid("cursor", "cursor is invalid");
            }
            // Mới nhất trước: lấy các phần tử "sau" cursor, tức cũ hơn, hoặc cùng thời điểm nhưng id nhỏ hơn
            c = new Criteria().andOperator(c, new Criteria().orOperator(
                    Criteria.where("createdAt").lt(ts),
                    Criteria.where("createdAt").is(ts).and("_id").lt(new ObjectId(pc.id()))));
        }
        List<FriendRequest> rows = mongo.find(Query.query(c)
                .with(Sort.by(Sort.Direction.DESC, "createdAt", "id")).limit(size + 1), FriendRequest.class);

        boolean more = rows.size() > size;
        List<FriendRequest> page = more ? rows.subList(0, size) : rows;
        Map<String, User> users = loadUsers(page.stream()
                .flatMap(r -> List.of(r.getFromUserId(), r.getToUserId()).stream()).collect(Collectors.toSet()));
        List<FriendRequestDto> items = page.stream()
                .map(r -> toDto(r, users.get(r.getFromUserId()), users.get(r.getToUserId()))).toList();
        FriendRequest last = page.isEmpty() ? null : page.get(page.size() - 1);
        String next = more ? new PageCursor(String.valueOf(last.getCreatedAt().toEpochMilli()), last.getId()).encode() : null;
        return new PageResponse<>(items, next);
    }

    // shortcut: tải và sắp xếp toàn bộ danh sách bạn trong bộ nhớ, nâng cấp khi một người có hàng nghìn bạn
    public PageResponse<UserSummary> listFriends(String username, String cursor, Integer limit) {
        int size = checkLimit(limit);
        User me = userService.requireCurrent(username);
        Comparator<UserSummary> order = nameOrder();
        List<UserSummary> sorted = sortedFriends(me.getId(), order);

        if (cursor != null) {
            PageCursor pc = PageCursor.decode(cursor);
            UserSummary after = new UserSummary(pc.id(), pc.key(), null);
            sorted = sorted.stream().filter(u -> order.compare(u, after) > 0).toList();
        }
        boolean more = sorted.size() > size;
        List<UserSummary> page = more ? sorted.subList(0, size) : sorted;
        UserSummary last = page.isEmpty() ? null : page.get(page.size() - 1);
        return new PageResponse<>(page, more ? new PageCursor(last.displayName(), last.id()).encode() : null);
    }

    public List<UserSummary> searchFriends(String username, String q, int limit) {
        String needle = SearchText.query(q);
        User me = userService.requireCurrent(username);
        return sortedFriends(me.getId(), nameOrder()).stream()
                .filter(u -> SearchText.fold(u.displayName()).contains(needle)).limit(limit).toList();
    }

    // Không phân biệt hoa thường và dấu (B1)
    private static Comparator<UserSummary> nameOrder() {
        Collator collator = Collator.getInstance(Locale.forLanguageTag("vi"));
        collator.setStrength(Collator.PRIMARY);
        return Comparator.comparing(UserSummary::displayName, collator).thenComparing(UserSummary::id);
    }

    private List<UserSummary> sortedFriends(String meId, Comparator<UserSummary> order) {
        List<String> friendIds = mongo.find(Query.query(Criteria.where("userIds").is(meId)), Friendship.class)
                .stream().flatMap(f -> f.getUserIds().stream()).filter(id -> !id.equals(meId)).toList();
        return loadUsers(friendIds).values().stream().map(UserSummary::of).sorted(order).toList();
    }

    // B2: idempotent, không phải bạn vẫn 204; không gửi sự kiện
    public void unfriend(String username, String userId) {
        User me = userService.requireCurrent(username);
        mongo.remove(Query.query(Criteria.where("pairKey").is(PairKey.of(me.getId(), userId))), Friendship.class);
    }

    // Mặc định 20, tối đa 100; lớn hơn thì cắt về 100 (B1)
    static int checkLimit(Integer limit) {
        return limit == null || limit < 1 ? 20 : Math.min(limit, 100);
    }

    private Map<String, User> loadUsers(Collection<String> ids) {
        List<User> found = new ArrayList<>();
        userRepository.findAllById(ids).forEach(found::add);
        return found.stream().collect(Collectors.toMap(User::getId, Function.identity()));
    }

    // from/to null thì tải theo id trong request
    private FriendRequestDto toDto(FriendRequest r, User from, User to) {
        if (from == null) {
            from = userRepository.findById(r.getFromUserId()).orElseThrow(this::notFound);
        }
        if (to == null) {
            to = userRepository.findById(r.getToUserId()).orElseThrow(this::notFound);
        }
        return new FriendRequestDto(r.getId(), UserSummary.of(from), UserSummary.of(to),
                r.getStatus().name().toLowerCase(Locale.ROOT), r.getCreatedAt());
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "Not found");
    }

    private ApiException requestExists() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.REQUEST_EXISTS, "A pending request already exists");
    }
}
