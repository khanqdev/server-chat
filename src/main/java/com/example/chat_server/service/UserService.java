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

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class UserService {

    private static final Set<String> EDITABLE = Set.of("displayName", "bio", "avatarFileId");

    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final FriendshipRepository friendshipRepository;
    private final FriendRequestRepository friendRequestRepository;
    private final BlockRepository blockRepository;

    public UserService(UserRepository userRepository, MongoTemplate mongoTemplate,
                       FriendshipRepository friendshipRepository, FriendRequestRepository friendRequestRepository,
                       BlockRepository blockRepository) {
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
        // Có key lạ (email, id, settings...) thì từ chối cả request, không áp dụng gì
        for (String key : body.keySet()) {
            if (!EDITABLE.contains(key)) {
                throw invalid(key, "Field is not editable");
            }
        }

        Update update = new Update();
        if (body.containsKey("displayName")) {
            String name = body.get("displayName") instanceof String s ? s.trim() : "";
            if (name.length() < 2 || name.length() > 50) {
                throw invalid("displayName", "displayName must be 2..50 characters");
            }
            update.set("fullName", name);
        }
        if (body.containsKey("bio")) {
            Object raw = body.get("bio");
            if (raw != null && !(raw instanceof String)) {
                throw invalid("bio", "bio must be a string or null");
            }
            String bio = raw == null ? "" : ((String) raw).trim();
            if (bio.length() > 200) {
                throw invalid("bio", "bio must be at most 200 characters");
            }
            update.set("bio", bio.isEmpty() ? null : bio);
        }
        if (body.containsKey("avatarFileId")) {
            if (body.get("avatarFileId") != null) {
                // Chưa có module upload (M5), nên chưa file nào tồn tại để gắn làm avatar
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, ErrorCode.UPLOAD_NOT_FOUND,
                        "Uploaded file does not exist");
            }
            update.set("avatarFileId", null);
        }

        // Chỉ $set các trường profile, không save() cả user để khỏi đè bộ đếm khóa đăng nhập
        if (!update.getUpdateObject().isEmpty()) {
            mongoTemplate.updateFirst(Query.query(Criteria.where("id").is(me.getId())), update, User.class);
        }
        return MeResponse.from(userRepository.findById(me.getId()).orElse(me));
    }

    // Tìm chính xác theo email (không liệt kê, không tìm một phần)
    public UserRelationResponse searchByEmail(String callerUsername, String email) {
        if (email == null || email.isBlank() || email.length() > 254) {
            throw invalid("email", "email is required (max 254 characters)");
        }
        User me = requireCurrent(callerUsername);
        User found = userRepository.findByEmail(email.trim().toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "User not found"));
        requireVisible(me, found);
        return new UserRelationResponse(UserSummary.of(found), null, relationOf(me.getId(), found.getId()));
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
        return new UserRelationResponse(UserSummary.of(found), found.getBio(), relationOf(me.getId(), found.getId()));
    }

    String relationOf(String meId, String otherId) {
        if (meId.equals(otherId)) {
            return "self";
        }
        if (blockRepository.existsByBlockerIdAndBlockedId(meId, otherId)) {
            return "blocked";
        }
        String pairKey = PairKey.of(meId, otherId);
        if (friendshipRepository.existsByPairKey(pairKey)) {
            return "friend";
        }
        return friendRequestRepository.findByPairKeyAndStatus(pairKey, FriendRequestStatus.PENDING)
                .map(r -> r.getFromUserId().equals(meId) ? "outgoing_request" : "incoming_request")
                .orElse("none");
    }

    static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message,
                Map.of("fields", List.of(field)));
    }
}
