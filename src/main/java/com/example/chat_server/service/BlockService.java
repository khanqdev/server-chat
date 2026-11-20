package com.example.chat_server.service;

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
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;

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

    public boolean isBlocked(String blockerId, String blockedId) {
        return blockRepository.existsByBlockerIdAndBlockedId(blockerId, blockedId);
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "User not found");
    }
}
