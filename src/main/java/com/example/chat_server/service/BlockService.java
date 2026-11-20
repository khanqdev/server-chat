package com.example.chat_server.service;

import com.example.chat_server.dto.PageResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.Block;
import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.BlockRepository;
import com.example.chat_server.repository.UserRepository;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

// Không phụ thuộc FriendService (tránh vòng lặp): tự xóa friendship và hủy lời mời bằng MongoTemplate
@Service
public class BlockService {

    private final UserService userService;
    private final UserRepository userRepository;
    private final BlockRepository blockRepository;
    private final MongoTemplate mongo;

    public BlockService(UserService userService, UserRepository userRepository,
                        BlockRepository blockRepository, MongoTemplate mongo) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.blockRepository = blockRepository;
        this.mongo = mongo;
    }

    // Idempotent: chặn lại người đã chặn vẫn thành công
    public void block(String username, String targetId) {
        User me = userService.requireCurrent(username);
        if (!ObjectId.isValid(targetId)) {
            throw notFound();
        }
        if (targetId.equals(me.getId())) {
            throw UserService.invalid("userId", "You cannot block yourself");
        }
        if (!userRepository.existsById(targetId)) {
            throw notFound();
        }
        try {
            mongo.upsert(Query.query(Criteria.where("blockerId").is(me.getId()).and("blockedId").is(targetId)),
                    new Update().setOnInsert("createdAt", Instant.now()), Block.class);
        } catch (DuplicateKeyException e) {
            // Request song song đã chèn trước: coi như thành công (không để lọt ra handler trả EMAIL_TAKEN)
        }
        // shortcut: không dùng transaction, lời mời chèn đúng lúc này có thể sống sót đến lần chặn kế; mọi đường gửi đều kiểm tra lại block
        String pairKey = PairKey.of(me.getId(), targetId);
        mongo.remove(Query.query(Criteria.where("pairKey").is(pairKey)), Friendship.class);
        mongo.updateMulti(Query.query(Criteria.where("pairKey").is(pairKey)
                        .and("status").is(FriendRequestStatus.PENDING)),
                new Update().set("status", FriendRequestStatus.CANCELLED).set("respondedAt", Instant.now()),
                FriendRequest.class);
    }

    // Idempotent: không chặn / id lạ / chính mình đều 204; chỉ id sai định dạng là 404
    public void unblock(String username, String targetId) {
        User me = userService.requireCurrent(username);
        if (!ObjectId.isValid(targetId)) {
            throw notFound();
        }
        mongo.remove(Query.query(Criteria.where("blockerId").is(me.getId()).and("blockedId").is(targetId)),
                Block.class);
    }

    // Chỉ liệt kê người MÌNH chặn, mới nhất trước; người đã bị xóa khỏi hệ thống thì bỏ qua
    public PageResponse<UserSummary> list(String username, String cursor, Integer limit) {
        int size = FriendService.checkLimit(limit);
        User me = userService.requireCurrent(username);
        Criteria c = Criteria.where("blockerId").is(me.getId());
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
            c = new Criteria().andOperator(c, new Criteria().orOperator(
                    Criteria.where("createdAt").lt(ts),
                    Criteria.where("createdAt").is(ts).and("_id").lt(new ObjectId(pc.id()))));
        }
        List<Block> rows = mongo.find(Query.query(c)
                .with(Sort.by(Sort.Direction.DESC, "createdAt", "id")).limit(size + 1), Block.class);
        boolean more = rows.size() > size;
        List<Block> page = more ? rows.subList(0, size) : rows;
        Map<String, User> users = new HashMap<>();
        userRepository.findAllById(page.stream().map(Block::getBlockedId).toList())
                .forEach(u -> users.put(u.getId(), u));
        List<UserSummary> items = page.stream().map(b -> users.get(b.getBlockedId()))
                .filter(Objects::nonNull).map(UserSummary::of).toList();
        Block last = page.isEmpty() ? null : page.get(page.size() - 1);
        String next = more ? new PageCursor(String.valueOf(last.getCreatedAt().toEpochMilli()), last.getId()).encode() : null;
        return new PageResponse<>(items, next);
    }

    public boolean isBlocked(String blockerId, String blockedId) {
        return blockRepository.existsByBlockerIdAndBlockedId(blockerId, blockedId);
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "User not found");
    }
}
