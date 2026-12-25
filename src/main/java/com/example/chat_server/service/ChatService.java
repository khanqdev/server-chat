package com.example.chat_server.service;

import com.example.chat_server.dto.*;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.Conversation;
import com.example.chat_server.model.Message;
import com.example.chat_server.model.StoredFile;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.ConversationRepository;
import com.example.chat_server.repository.FriendshipRepository;
import com.example.chat_server.repository.MessageRepository;
import com.example.chat_server.repository.UserRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationUpdate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// Chat 1-1 và nhóm (M3, M4-01..03), trả lời, reaction, thu hồi (M3-05..07). Người gọi luôn là username trong token.
@Service
public class ChatService {

    static final int CONTENT_MAX = 5000;
    private static final int PREVIEW_MAX = 100;
    private static final int GROUP_MAX = 100;
    private static final int NAME_MAX = 100;
    private static final int IMAGES_MAX = 20;
    private static final String DISSOLVED = "dissolved";
    // senderId giả của tin hệ thống, để không đụng index unique (senderId, clientMsgId)
    private static final String SYSTEM_SENDER = "system";
    private static final Duration RECALL_WINDOW = Duration.ofHours(24);
    private static final Set<String> REACTIONS = Set.of("like", "love", "haha", "wow", "sad", "angry");
    private static final int SEND_LIMIT = 20;
    private static final long SEND_WINDOW_MS = 10_000;
    private static final long SEND_BLOCK_MS = 30_000;
    private static final Pattern UUID_FORMAT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    // created = false: clientMsgId đã tồn tại, trả lại tin cũ
    public record SendResult(MessageDto message, boolean created) {}

    public record DirectResult(ConversationDto conversation, boolean created) {}

    private final UserService userService;
    private final BlockService blockService;
    private final UserRepository userRepository;
    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final FriendshipRepository friendships;
    private final MongoTemplate mongo;
    private final RealtimeEventPublisher publisher;
    private final UploadService uploads;
    private final PushService push;
    private final boolean rateLimitEnabled;
    // Trong bộ nhớ của một instance; hết 1 phút không gửi thì quên (dài hơn thời gian chặn 30 giây)
    private final Cache<String, SendWindow> sendWindows = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterAccess(Duration.ofMinutes(1)).build();

    public ChatService(UserService userService, BlockService blockService, UserRepository userRepository,
                       ConversationRepository conversations, MessageRepository messages, MongoTemplate mongo,
                       FriendshipRepository friendships, RealtimeEventPublisher publisher, UploadService uploads, PushService push,
                       @Value("${app.rate-limit.enabled:true}") boolean rateLimitEnabled) {
        this.userService = userService;
        this.blockService = blockService;
        this.userRepository = userRepository;
        this.conversations = conversations;
        this.messages = messages;
        this.friendships = friendships;
        this.mongo = mongo;
        this.publisher = publisher;
        this.uploads = uploads;
        this.push = push;
        this.rateLimitEnabled = rateLimitEnabled;
    }

    public DirectResult openDirect(String username, String peerId) {
        User me = userService.requireCurrent(username);
        if (peerId == null || !ObjectId.isValid(peerId) || peerId.equals(me.getId())) {
            throw UserService.invalid("userId", "userId must be another user's id");
        }
        User peer = userRepository.findById(peerId).orElseThrow(() -> notFound("User not found"));
        String pairKey = PairKey.of(me.getId(), peer.getId());
        Conversation existing = conversations.findByPairKey(pairKey).orElse(null);
        if (existing != null) {
            return new DirectResult(toDto(existing, me), false);
        }
        checkMayMessage(me.getId(), peer.getId());
        Conversation c = new Conversation();
        c.setPairKey(pairKey);
        c.setCreatedAt(now());
        c.setParticipants(List.of(new Conversation.Participant(me.getId(), 0, 0, 0L, c.getCreatedAt()),
                new Conversation.Participant(peer.getId(), 0, 0, 0L, c.getCreatedAt())));
        c.setUpdatedAt(c.getCreatedAt());
        try {
            conversations.insert(c);
        } catch (DuplicateKeyException e) {
            // Người kia vừa tạo cùng lúc
            return new DirectResult(toDto(conversations.findByPairKey(pairKey).orElseThrow(), me), false);
        }
        return new DirectResult(toDto(c, me), true);
    }

    public ConversationDto get(String username, String conversationId) {
        User me = userService.requireCurrent(username);
        return toDto(requireMember(conversationId, me), me);
    }

    // Mới cập nhật trước; hội thoại chưa có tin nào không được liệt kê
    public PageResponse<ConversationDto> list(String username, String cursor, Integer limit, String updatedAfter) {
        User me = userService.requireCurrent(username);
        int size = FriendService.checkLimit(limit);
        List<Criteria> all = new ArrayList<>();
        all.add(Criteria.where("participants.userId").is(me.getId()).and("lastMessage").ne(null));
        if (updatedAfter != null) {
            try {
                all.add(Criteria.where("updatedAt").gt(Instant.parse(updatedAfter)));
            } catch (DateTimeParseException e) {
                throw UserService.invalid("updatedAfter", "updatedAfter must be ISO-8601");
            }
        }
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
            all.add(new Criteria().orOperator(
                    Criteria.where("updatedAt").lt(ts),
                    Criteria.where("updatedAt").is(ts).and("_id").lt(new ObjectId(pc.id()))));
        }
        List<Conversation> rows = mongo.find(Query.query(new Criteria().andOperator(all))
                .with(Sort.by(Sort.Direction.DESC, "updatedAt", "id")).limit(size + 1), Conversation.class);
        boolean more = rows.size() > size;
        List<Conversation> page = more ? rows.subList(0, size) : rows;
        Map<String, User> users = usersById(page.stream().flatMap(c -> shownUserIds(c, me.getId())).toList());
        List<ConversationDto> items = page.stream().map(c -> toDto(c, me.getId(), users)).toList();
        Conversation last = page.isEmpty() ? null : page.get(page.size() - 1);
        String next = more ? new PageCursor(String.valueOf(last.getUpdatedAt().toEpochMilli()), last.getId()).encode() : null;
        return new PageResponse<>(items, next);
    }

    // shortcut: lọc tên trong bộ nhớ trên mọi nhóm của người gọi; đủ cho ~100 người dùng
    public List<ConversationDto> searchGroups(String username, String q, int limit) {
        String needle = SearchText.query(q);
        User me = userService.requireCurrent(username);
        List<Conversation> groups = mongo.find(Query.query(Criteria.where("participants.userId").is(me.getId())
                        .and("type").is("group"))
                .with(Sort.by(Sort.Direction.DESC, "updatedAt", "id")), Conversation.class);
        Map<String, User> users = usersById(groups.stream().flatMap(c -> shownUserIds(c, me.getId())).toList());
        return groups.stream().filter(c -> SearchText.fold(groupName(c, users)).contains(needle)).limit(limit)
                .map(c -> toDto(c, me.getId(), users)).toList();
    }

    public ConversationDto createGroup(String username, CreateGroupBody body) {
        User me = userService.requireCurrent(username);
        String name = checkName(body.name() == null ? "" : body.name());
        Set<String> memberIds = idSet(body.memberIds(), "memberIds");
        memberIds.remove(me.getId());
        if (memberIds.size() < 2) {
            throw unprocessable(ErrorCode.GROUP_TOO_SMALL, "A group needs at least 3 people");
        }
        if (memberIds.size() > GROUP_MAX - 1) {
            throw groupFull();
        }
        requireFriends(me.getId(), memberIds);

        Conversation c = new Conversation();
        c.setId(new ObjectId().toHexString());
        if (body.avatarFileId() != null) {
            c.setAvatar(claimAvatar(me.getId(), c.getId(), body.avatarFileId()));
        }
        c.setType("group");
        c.setPairKey("group:" + new ObjectId());
        c.setName(name.isEmpty() ? null : name);
        c.setOwnerId(me.getId());
        c.setCreatedAt(now());
        c.setUpdatedAt(c.getCreatedAt());
        c.setLastSeq(1);
        List<String> all = new ArrayList<>(List.of(me.getId()));
        all.addAll(memberIds);
        c.setParticipants(all.stream()
                .map(id -> new Conversation.Participant(id, 0, 0, 0L, c.getCreatedAt())).toList());
        conversations.insert(c);
        Message system = insertSystem(c, c.getLastSeq(), "group.created", me.getId(), List.copyOf(memberIds), null);

        Conversation fresh = conversations.findById(c.getId()).orElseThrow();
        Map<String, User> users = usersById(all);
        publishConversation(fresh, users, all, "conversation.created");
        publishMessage(fresh, system, users);
        return toDto(fresh, me);
    }

    public ConversationDto addMembers(String username, String conversationId, List<String> userIds) {
        User me = userService.requireCurrent(username);
        Set<String> requested = idSet(userIds, "userIds");
        if (requested.isEmpty()) {
            throw UserService.invalid("userIds", "userIds must not be empty");
        }
        while (true) {
            Conversation c = requireOwnedGroup(conversationId, me);
            List<String> added = requested.stream()
                    .filter(id -> c.getParticipants().stream().noneMatch(p -> p.userId().equals(id))).toList();
            if (added.isEmpty()) {
                return toDto(c, me);
            }
            if (c.getParticipants().size() + added.size() > GROUP_MAX) {
                throw groupFull();
            }
            requireFriends(me.getId(), added);
            // Một thao tác: kiểm tra trần 100, thêm người với joinedSeq = lastSeq hiện tại, cấp seq cho tin hệ thống
            Date joinedAt = Date.from(now());
            List<Document> participants = added.stream().map(id -> new Document("userId", id)
                    .append("lastReadSeq", "$lastSeq").append("lastDeliveredSeq", "$lastSeq")
                    .append("joinedSeq", "$lastSeq").append("joinedAt", joinedAt)).toList();
            Document set = new Document("participants",
                    new Document("$concatArrays", List.of("$participants", participants)))
                    .append("lastSeq", new Document("$add", List.of("$lastSeq", 1L)));
            Conversation updated = mongo.findAndModify(Query.query(Criteria.where("id").is(c.getId())
                            .and("status").ne(DISSOLVED)
                            .and("participants.userId").nin(added)
                            .and("participants." + (GROUP_MAX - added.size())).exists(false)),
                    AggregationUpdate.from(List.of(Aggregation.stage(new Document("$set", set)))),
                    FindAndModifyOptions.options().returnNew(true), Conversation.class);
            if (updated == null) {
                continue; // có người thêm cùng lúc: đọc lại rồi xét tiếp
            }
            Message system = insertSystem(updated, updated.getLastSeq(), "member.added", me.getId(), added, null);
            Conversation fresh = conversations.findById(c.getId()).orElseThrow();
            Map<String, User> users = usersById(memberIds(fresh));
            publishConversation(fresh, users, added, "conversation.created");
            publishConversation(fresh, users, memberIds(updated).stream().filter(id -> !added.contains(id)).toList(),
                    "conversation.updated");
            publishMessage(updated, system, users);
            return toDto(fresh, me);
        }
    }

    public void removeMember(String username, String conversationId, String userId) {
        User me = userService.requireCurrent(username);
        Conversation c = requireOwnedGroup(conversationId, me);
        if (me.getId().equals(userId)) {
            throw UserService.invalid("userId", "the owner cannot be removed");
        }
        Conversation updated = mongo.findAndModify(
                Query.query(Criteria.where("id").is(c.getId()).and("status").ne(DISSOLVED)
                        .and("participants.userId").is(userId)),
                new Update().pull("participants", new Document("userId", userId)).inc("lastSeq", 1),
                FindAndModifyOptions.options().returnNew(true), Conversation.class);
        if (updated == null) {
            return; // không phải thành viên
        }
        Message system = insertSystem(updated, updated.getLastSeq(), "member.removed", me.getId(), List.of(userId), null);
        Conversation fresh = conversations.findById(c.getId()).orElseThrow();
        Map<String, User> users = usersById(memberIds(fresh));
        userRepository.findById(userId).ifPresent(removed -> publisher.publishToUser(removed, "conversation.removed",
                Map.of("conversationId", c.getId(), "reason", "removed")));
        publishConversation(fresh, users, memberIds(updated), "conversation.updated");
        publishMessage(updated, system, users);
    }

    public void leave(String username, String conversationId, String newOwnerId) {
        User me = userService.requireCurrent(username);
        while (true) {
            Conversation c = requireMember(conversationId, me);
            requireGroup(c);
            requireActive(c);
            boolean owner = me.getId().equals(c.getOwnerId());
            Criteria filter = Criteria.where("id").is(c.getId()).and("status").ne(DISSOLVED);
            // Trưởng nhóm: chuyển quyền và rời trong một thao tác
            Update update = new Update().pull("participants", new Document("userId", me.getId()))
                    .inc("lastSeq", owner ? 2 : 1);
            if (owner) {
                if (newOwnerId == null) {
                    throw unprocessable(ErrorCode.OWNER_MUST_TRANSFER, "Choose a new owner before leaving");
                }
                if (newOwnerId.equals(me.getId()) || !memberIds(c).contains(newOwnerId)) {
                    throw UserService.invalid("newOwnerId", "newOwnerId must be another member");
                }
                filter.and("ownerId").is(me.getId()).and("participants.userId").all(me.getId(), newOwnerId);
                update.set("ownerId", newOwnerId);
            } else {
                filter.and("ownerId").ne(me.getId()).and("participants.userId").is(me.getId());
            }
            Conversation updated = mongo.findAndModify(Query.query(filter), update,
                    FindAndModifyOptions.options().returnNew(true), Conversation.class);
            if (updated == null) {
                continue; // nhóm vừa đổi: đọc lại rồi xét tiếp
            }
            List<Message> system = new ArrayList<>();
            system.add(insertSystem(updated, updated.getLastSeq() - (owner ? 1 : 0), "member.left", me.getId(),
                    List.of(), null));
            if (owner) {
                system.add(insertSystem(updated, updated.getLastSeq(), "owner.transferred", me.getId(),
                        List.of(newOwnerId), null));
            }
            publisher.publishToUser(me, "conversation.removed",
                    Map.of("conversationId", c.getId(), "reason", "left"));
            publishChange(updated, system);
            return;
        }
    }

    public void dissolve(String username, String conversationId) {
        User me = userService.requireCurrent(username);
        Conversation c = requireOwnedGroup(conversationId, me);
        Conversation updated = mongo.findAndModify(
                Query.query(Criteria.where("id").is(c.getId()).and("status").ne(DISSOLVED).and("ownerId").is(me.getId())),
                new Update().set("status", DISSOLVED).inc("lastSeq", 1),
                FindAndModifyOptions.options().returnNew(true), Conversation.class);
        if (updated == null) {
            throw dissolved();
        }
        publishChange(updated, List.of(insertSystem(updated, updated.getLastSeq(), "group.dissolved", me.getId(),
                List.of(), null)));
    }

    public ConversationDto updateGroup(String username, String conversationId, UpdateGroupBody body) {
        User me = userService.requireCurrent(username);
        Conversation c = requireOwnedGroup(conversationId, me);
        String name = body.name() == null ? null : checkName(body.name());
        boolean rename = name != null && !name.equals(Objects.requireNonNullElse(c.getName(), ""));
        boolean newAvatar = body.avatarFileId() != null
                && (c.getAvatar() == null || !body.avatarFileId().equals(c.getAvatar().fileId()));
        if (!rename && !newAvatar) {
            return toDto(c, me);
        }
        Update update = new Update().inc("lastSeq", (rename ? 1 : 0) + (newAvatar ? 1 : 0));
        if (rename) {
            update.set("name", name.isEmpty() ? null : name);
        }
        StoredFile avatar = newAvatar ? claimAvatar(me.getId(), c.getId(), body.avatarFileId()) : null;
        if (newAvatar) {
            update.set("avatar", avatar);
        }
        // Lấy bản cũ: biết seq vừa cấp và ảnh cần xóa
        Conversation old = mongo.findAndModify(
                Query.query(Criteria.where("id").is(c.getId()).and("status").ne(DISSOLVED).and("ownerId").is(me.getId())),
                update, Conversation.class);
        if (old == null) {
            if (newAvatar) {
                uploads.release(List.of(avatar.fileId()), "conv:" + c.getId());
            }
            requireOwnedGroup(conversationId, me);
            throw notFound("Conversation not found");
        }
        Conversation updated = conversations.findById(c.getId()).orElseThrow();
        long seq = old.getLastSeq();
        List<Message> system = new ArrayList<>();
        if (rename) {
            system.add(insertSystem(updated, ++seq, "group.renamed", me.getId(), List.of(), Map.of("newName", name)));
        }
        if (newAvatar) {
            system.add(insertSystem(updated, ++seq, "group.avatarChanged", me.getId(), List.of(), null));
            if (old.getAvatar() != null && !old.getAvatar().fileId().equals(avatar.fileId())) {
                uploads.discard(List.of(old.getAvatar()));
            }
        }
        publishChange(updated, system);
        return toDto(conversations.findById(c.getId()).orElseThrow(), me);
    }

    private StoredFile claimAvatar(String ownerId, String conversationId, String fileId) {
        return uploads.claim(ownerId, List.of(fileId), UploadService.GROUP_AVATAR, "conv:" + conversationId).get(0);
    }

    // conversation.updated và các tin hệ thống cho thành viên hiện tại
    private void publishChange(Conversation c, List<Message> system) {
        Conversation fresh = conversations.findById(c.getId()).orElseThrow();
        Map<String, User> users = usersById(memberIds(fresh));
        publishConversation(fresh, users, memberIds(c), "conversation.updated");
        system.forEach(m -> publishMessage(c, m, users));
    }

    public List<MemberDto> members(String username, String conversationId) {
        Conversation c = requireMember(conversationId, userService.requireCurrent(username));
        Map<String, User> users = usersById(memberIds(c));
        return c.getParticipants().stream().map(p -> new MemberDto(summary(users, p.userId()),
                p.userId().equals(c.getOwnerId()) ? "owner" : "member",
                p.joinedAt() == null ? c.getCreatedAt() : p.joinedAt(),
                p.lastReadSeq(), p.lastDeliveredSeq())).toList();
    }

    // afterSeq: bù tin bị lỡ; ngược lại lấy các tin mới nhất (trước beforeSeq nếu có)
    public MessageHistory history(String username, String conversationId, Long beforeSeq, Long afterSeq, Integer limit) {
        if (beforeSeq != null && afterSeq != null) {
            throw UserService.invalid("afterSeq", "use either beforeSeq or afterSeq");
        }
        User me = userService.requireCurrent(username);
        Conversation c = requireMember(conversationId, me);
        boolean forward = afterSeq != null;
        int size = limit == null || limit < 1 ? (forward ? 100 : 30) : Math.min(limit, 100);
        long joined = participant(c, me.getId()).visibleAfter();
        Criteria seq = Criteria.where("conversationId").is(c.getId())
                .and("seq").gt(forward ? Math.max(joined, afterSeq) : joined);
        if (beforeSeq != null) {
            seq.lt(beforeSeq);
        }
        List<Message> rows = new ArrayList<>(mongo.find(Query.query(seq)
                .with(Sort.by(forward ? Sort.Direction.ASC : Sort.Direction.DESC, "seq"))
                .limit(size + 1), Message.class));
        boolean more = rows.size() > size;
        if (more) {
            rows.remove(size);
        }
        if (!forward) {
            Collections.reverse(rows);
        }
        return new MessageHistory(toDtos(rows, c, me.getId()), more);
    }

    public SendResult send(String username, String conversationId, SendMessageBody body) {
        User me = userService.requireCurrent(username);
        String clientMsgId = body.clientMsgId();
        if (clientMsgId == null || !UUID_FORMAT.matcher(clientMsgId).matches()) {
            throw UserService.invalid("clientMsgId", "clientMsgId must be a UUID");
        }
        Conversation c = requireMember(conversationId, me);
        // Gửi lại: trả tin cũ trước khi xét giới hạn tốc độ hay chính sách chặn
        Message old = messages.findBySenderIdAndClientMsgId(me.getId(), clientMsgId).orElse(null);
        if (old != null) {
            return duplicate(old, c, me);
        }
        requireActive(c);
        String type = body.type() == null ? "text" : body.type();
        List<String> fileIds = body.attachmentFileIds() == null ? List.of() : body.attachmentFileIds();
        checkAttachmentCount(type, fileIds);
        String content = body.content() == null ? "" : body.content().strip();
        if ((content.isEmpty() && "text".equals(type)) || content.length() > CONTENT_MAX) {
            throw UserService.invalid("content", "content must be 1 to " + CONTENT_MAX + " characters");
        }
        if (body.replyToId() != null) {
            checkReplyTarget(body.replyToId(), c, me.getId());
        }
        User peer = null;
        if (!c.isGroup()) {
            peer = userRepository.findById(peerId(c, me.getId())).orElseThrow(() -> notFound("User not found"));
            checkMayMessage(me.getId(), peer.getId());
        }
        checkSendLimit(me.getId());

        Message m = new Message();
        m.setConversationId(c.getId());
        m.setSenderId(me.getId());
        m.setClientMsgId(clientMsgId);
        m.setContent(content.isEmpty() ? null : content);
        m.setType("text".equals(type) ? null : type);
        // Gắn sau cùng, khi mọi kiểm tra khác đã qua; ref theo clientMsgId nên gửi lại không tự chặn mình
        String ref = "msg:" + me.getId() + ":" + clientMsgId;
        if (!fileIds.isEmpty()) {
            List<StoredFile> files = uploads.claim(me.getId(), fileIds, UploadService.ATTACHMENT, ref);
            if ("image".equals(type)
                    && !files.stream().allMatch(f -> StorageService.INLINE_TYPES.contains(f.mimeType()))) {
                uploads.release(fileIds, ref);
                throw UserService.invalid("attachmentFileIds", "only images can be sent as an image message");
            }
            m.setAttachments(files);
        }
        m.setReplyToId(body.replyToId());
        m.setCreatedAt(now());
        // Lọc theo thành viên: vừa bị xóa thì không gửi được. Danh sách người nhận lấy đúng lúc cấp seq.
        Conversation at = mongo.findAndModify(
                Query.query(Criteria.where("id").is(c.getId()).and("status").ne(DISSOLVED)
                        .and("participants.userId").is(me.getId())),
                new Update().inc("lastSeq", 1), FindAndModifyOptions.options().returnNew(true), Conversation.class);
        if (at == null) {
            uploads.release(fileIds, ref);
            requireActive(requireMember(conversationId, me));
            throw notMember();
        }
        m.setSeq(at.getLastSeq());
        try {
            messages.insert(m);
        } catch (DuplicateKeyException e) {
            // Hai lần gửi cùng clientMsgId chạy song song: seq vừa cấp bị bỏ trống
            Message winner = messages.findBySenderIdAndClientMsgId(me.getId(), clientMsgId).orElseThrow(() -> e);
            Set<String> unused = new HashSet<>(fileIds);
            winner.getAttachments().forEach(f -> unused.remove(f.fileId()));
            uploads.release(unused, ref);
            return duplicate(winner, c, me);
        }

        // Đúng một tin thắng điều kiện lastMessage == null, kể cả khi hai người cùng gửi tin đầu
        boolean first = updateLastMessage(c.getId(), new Conversation.LastMessage(m.getId(), m.getSeq(), me.getId(),
                preview(previewSource(m)), m.getCreatedAt(), type, false));
        advance(c.getId(), me.getId(), "lastReadSeq", m.getSeq());
        advance(c.getId(), me.getId(), "lastDeliveredSeq", m.getSeq());

        Map<String, User> users = usersById(memberIds(at));
        if (first && peer != null) {
            publishConversation(conversations.findById(c.getId()).orElseThrow(), users, memberIds(at),
                    "conversation.created");
        }
        publishMessage(at, m, users);
        push.messageSent(m.getId());
        return new SendResult(toDtos(List.of(m), at, me.getId()).get(0), true);
    }

    // true nếu đây là tin đầu tiên của hội thoại
    private boolean updateLastMessage(String conversationId, Conversation.LastMessage last) {
        // shortcut: không dùng transaction, crash giữa chừng để lại tin chưa có trong lastMessage cho tới tin kế
        Update update = new Update().set("lastMessage", last).max("updatedAt", last.createdAt());
        boolean first = mongo.updateFirst(Query.query(Criteria.where("id").is(conversationId).and("lastMessage").is(null)),
                update, Conversation.class).getModifiedCount() > 0;
        if (!first) {
            mongo.updateFirst(Query.query(Criteria.where("id").is(conversationId).and("lastMessage.seq").lt(last.seq())),
                    update, Conversation.class);
        }
        return first;
    }

    // seq đã được cấp cho tin hệ thống này
    private Message insertSystem(Conversation c, long seq, String event, String actorId, List<String> targetIds,
                                 Map<String, String> data) {
        Message m = new Message();
        m.setConversationId(c.getId());
        m.setSeq(seq);
        m.setSenderId(SYSTEM_SENDER);
        m.setClientMsgId(new ObjectId().toHexString());
        m.setType("system");
        m.setSystem(new Message.SystemInfo(event, actorId, targetIds, data));
        m.setCreatedAt(now());
        messages.insert(m);
        updateLastMessage(c.getId(), new Conversation.LastMessage(m.getId(), m.getSeq(), null, null,
                m.getCreatedAt(), "system", false));
        advance(c.getId(), actorId, "lastReadSeq", m.getSeq());
        advance(c.getId(), actorId, "lastDeliveredSeq", m.getSeq());
        return m;
    }

    private void publishConversation(Conversation c, Map<String, User> users, Collection<String> recipients, String type) {
        Map<String, User> shown = new HashMap<>(users);
        shown.putAll(usersById(c.getLastMessage() == null || c.getLastMessage().senderId() == null
                ? List.of() : List.of(c.getLastMessage().senderId())));
        for (String id : recipients) {
            User u = users.get(id);
            if (u != null && c.getParticipants().stream().anyMatch(p -> p.userId().equals(id))) {
                publisher.publishToUser(u, type, toDto(c, id, shown));
            }
        }
    }

    // Chỉ tới thành viên thấy được tin; dựng DTO riêng cho từng người xem
    private void publishMessage(Conversation c, Message m, Map<String, User> members) {
        Message original = m.getReplyToId() == null ? null : messages.findById(m.getReplyToId()).orElse(null);
        Map<String, User> users = new HashMap<>(members);
        users.putAll(usersById(Stream.of(m, original).filter(Objects::nonNull).flatMap(ChatService::userIdsOf)
                .filter(id -> !members.containsKey(id)).toList()));
        for (Conversation.Participant p : c.getParticipants()) {
            User u = members.get(p.userId());
            if (u != null && p.visibleAfter() < m.getSeq()) {
                publisher.publishToUser(u, "message.new", toDto(m, original, p, users));
            }
        }
    }

    private void checkReplyTarget(String replyToId, Conversation c, String meId) {
        Message target = ObjectId.isValid(replyToId) ? messages.findById(replyToId).orElse(null) : null;
        if (target == null || !target.getConversationId().equals(c.getId())
                || target.getSeq() <= participant(c, meId).visibleAfter()
                || target.isSystem() || target.isRecalled()) {
            throw UserService.invalid("replyToId", "cannot reply to this message");
        }
    }

    private record Visible(Message message, Conversation conversation) {}

    // Tin mà người gọi được thấy: không phải thành viên 403, tin trước khi vào nhóm 404
    private Visible requireVisible(String messageId, User me) {
        Message m = ObjectId.isValid(messageId) ? messages.findById(messageId).orElse(null) : null;
        if (m == null) {
            throw notFound("Message not found");
        }
        Conversation c = requireMember(m.getConversationId(), me);
        if (m.getSeq() <= participant(c, me.getId()).visibleAfter()) {
            throw notFound("Message not found");
        }
        return new Visible(m, c);
    }

    public MessageDto recall(String username, String messageId) {
        User me = userService.requireCurrent(username);
        Visible v = requireVisible(messageId, me);
        Message m = v.message();
        requireActive(v.conversation());
        if (!me.getId().equals(m.getSenderId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.NOT_SENDER, "Only the sender can recall a message");
        }
        if (!m.isRecalled()) {
            if (m.getCreatedAt().isBefore(Instant.now().minus(RECALL_WINDOW))) {
                throw unprocessable(ErrorCode.RECALL_WINDOW_EXPIRED, "Recall is only allowed within 24 hours");
            }
            boolean changed = mongo.updateFirst(Query.query(Criteria.where("id").is(m.getId()).and("recalled").ne(true)),
                    new Update().set("recalled", true).unset("content").unset("reactions").unset("attachments"),
                    Message.class)
                    .getModifiedCount() > 0;
            mongo.updateFirst(Query.query(Criteria.where("id").is(m.getConversationId())
                            .and("lastMessage.messageId").is(m.getId())),
                    new Update().set("lastMessage.recalled", true).unset("lastMessage.text"), Conversation.class);
            if (changed) {
                uploads.discard(m.getAttachments());
            }
            m = messages.findById(m.getId()).orElseThrow();
            if (changed) {
                publishToViewers(v.conversation(), m.getSeq(), "message.recalled",
                        Map.of("conversationId", m.getConversationId(), "messageId", m.getId(), "seq", m.getSeq()));
            }
        }
        return toDtos(List.of(m), v.conversation(), me.getId()).get(0);
    }

    // type null = gỡ reaction
    public MessageDto react(String username, String messageId, String type) {
        User me = userService.requireCurrent(username);
        Visible v = requireVisible(messageId, me);
        Message m = v.message();
        requireActive(v.conversation());
        if (type != null && !REACTIONS.contains(type)) {
            throw UserService.invalid("type", "unknown reaction type");
        }
        if (m.isSystem() || m.isRecalled()) {
            throw UserService.invalid("messageId", "cannot react to this message");
        }
        // Chặn chỉ áp dụng cho chat 1-1; gỡ reaction thì luôn được
        if (type != null && !v.conversation().isGroup()) {
            checkMayMessage(me.getId(), peerId(v.conversation(), me.getId()));
        }
        String field = "reactions." + me.getId();
        boolean changed = mongo.updateFirst(Query.query(Criteria.where("id").is(m.getId()).and("recalled").ne(true)),
                type == null ? new Update().unset(field) : new Update().set(field, type), Message.class)
                .getModifiedCount() > 0;
        m = messages.findById(m.getId()).orElseThrow();
        if (changed) {
            Map<String, Object> data = new HashMap<>(Map.of("conversationId", m.getConversationId(),
                    "messageId", m.getId(), "reactions", reactionCounts(m), "userId", me.getId()));
            data.put("type", type);
            publishToViewers(v.conversation(), m.getSeq(), "reaction.updated", data);
        }
        return toDtos(List.of(m), v.conversation(), me.getId()).get(0);
    }

    private void publishToViewers(Conversation c, long seq, String type, Object data) {
        usersById(c.getParticipants().stream().filter(p -> p.visibleAfter() < seq)
                .map(Conversation.Participant::userId).toList())
                .values().forEach(u -> publisher.publishToUser(u, type, data));
    }

    public void delivered(String username, String conversationId, Long seq) {
        mark(username, conversationId, seq, false);
    }

    // Đã xem thì cũng là đã nhận
    public void read(String username, String conversationId, Long seq) {
        mark(username, conversationId, seq, true);
    }

    private void mark(String username, String conversationId, Long seq, boolean read) {
        if (seq == null || seq < 1) {
            throw UserService.invalid("seq", "seq must be a positive number");
        }
        User me = userService.requireCurrent(username);
        Conversation c = requireMember(conversationId, me);
        long capped = Math.min(seq, c.getLastSeq());
        Collection<User> members = usersById(memberIds(c)).values();
        Map<String, Object> data = Map.of("conversationId", c.getId(), "userId", me.getId(), "seq", capped);
        if (advance(c.getId(), me.getId(), "lastDeliveredSeq", capped)) {
            members.forEach(u -> publisher.publishToUser(u, "delivery.updated", data));
        }
        if (read && advance(c.getId(), me.getId(), "lastReadSeq", capped)) {
            members.forEach(u -> publisher.publishToUser(u, "read.updated", data));
        }
    }

    // Chỉ tiến, không lùi; true nếu giá trị thật sự đổi
    private boolean advance(String conversationId, String userId, String field, long seq) {
        return mongo.updateFirst(Query.query(Criteria.where("id").is(conversationId)
                        .and("participants").elemMatch(Criteria.where("userId").is(userId).and(field).lt(seq))),
                new Update().set("participants.$." + field, seq), Conversation.class).getModifiedCount() > 0;
    }

    // ADR 0004 (chưa có thư mục tin chờ). whoCanMessage chưa được lưu (M16-03) nên coi là "everyone".
    private void checkMayMessage(String meId, String peerId) {
        if (blockService.isBlocked(peerId, meId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.MESSAGING_RESTRICTED, "You cannot message this user");
        }
        if (blockService.isBlocked(meId, peerId)) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.USER_BLOCKED, "You blocked this user; unblock first");
        }
    }

    private Conversation requireMember(String conversationId, User me) {
        Conversation c = conversationId != null && ObjectId.isValid(conversationId)
                ? conversations.findById(conversationId).orElse(null) : null;
        if (c == null) {
            throw notFound("Conversation not found");
        }
        if (c.getParticipants().stream().noneMatch(p -> p.userId().equals(me.getId()))) {
            throw notMember();
        }
        return c;
    }

    private Conversation requireOwnedGroup(String conversationId, User me) {
        Conversation c = requireMember(conversationId, me);
        requireGroup(c);
        if (!me.getId().equals(c.getOwnerId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, "Only the group owner can do this");
        }
        requireActive(c);
        return c;
    }

    private static void requireGroup(Conversation c) {
        if (!c.isGroup()) {
            throw UserService.invalid("conversationId", "only groups have managed members");
        }
    }

    private static void requireActive(Conversation c) {
        if (c.isDissolved()) {
            throw dissolved();
        }
    }

    private static ApiException dissolved() {
        return unprocessable(ErrorCode.CONVERSATION_DISSOLVED, "This group was dissolved");
    }

    private static String checkName(String raw) {
        String name = raw.strip();
        if (name.length() > NAME_MAX) {
            throw UserService.invalid("name", "name must be at most " + NAME_MAX + " characters");
        }
        return name;
    }

    private static void checkAttachmentCount(String type, List<String> fileIds) {
        int max = switch (type) {
            case "text" -> 0;
            case "file" -> 1;
            case "image" -> IMAGES_MAX;
            default -> throw UserService.invalid("type", "type must be text, image or file");
        };
        if (fileIds.size() > max || (max > 0 && fileIds.isEmpty())
                || new HashSet<>(fileIds).size() != fileIds.size()) {
            throw UserService.invalid("attachmentFileIds", "wrong number of attachments for this type");
        }
    }

    // Chú thích, không có thì tên file đầu tiên
    private static String previewSource(Message m) {
        return m.getContent() != null || m.getAttachments().isEmpty()
                ? m.getContent() : m.getAttachments().get(0).name();
    }

    private void requireFriends(String meId, Collection<String> ids) {
        if (!ids.stream().allMatch(id -> friendships.existsByPairKey(PairKey.of(meId, id)))) {
            throw unprocessable(ErrorCode.NOT_FRIENDS, "Only friends can be added to a group");
        }
    }

    private static Set<String> idSet(List<String> ids, String field) {
        if (ids == null || ids.stream().anyMatch(Objects::isNull)) {
            throw UserService.invalid(field, field + " must be a list of user ids");
        }
        return new LinkedHashSet<>(ids);
    }

    private SendResult duplicate(Message old, Conversation c, User me) {
        if (!old.getConversationId().equals(c.getId())) {
            throw UserService.invalid("clientMsgId", "clientMsgId was used in another conversation");
        }
        return new SendResult(toDtos(List.of(old), c, me.getId()).get(0), false);
    }

    private void checkSendLimit(String meId) {
        if (!rateLimitEnabled) {
            return;
        }
        long retryAfter = sendWindows.get(meId, k -> new SendWindow()).tryAcquire(System.currentTimeMillis());
        if (retryAfter > 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.RATE_LIMITED,
                    "Sending too fast", Map.of("retryAfterSec", retryAfter));
        }
    }

    // 20 tin trong 10 giây trượt; vượt thì chặn 30 giây
    static final class SendWindow {
        private final Deque<Long> sent = new ArrayDeque<>();
        private long blockedUntil;

        // 0 = được gửi; ngược lại là số giây phải chờ
        synchronized long tryAcquire(long now) {
            if (now >= blockedUntil) {
                while (!sent.isEmpty() && sent.peekFirst() <= now - SEND_WINDOW_MS) {
                    sent.removeFirst();
                }
                if (sent.size() < SEND_LIMIT) {
                    sent.addLast(now);
                    return 0;
                }
                sent.clear();
                blockedUntil = now + SEND_BLOCK_MS;
            }
            return (blockedUntil - now + 999) / 1000;
        }
    }

    private Map<String, User> usersById(Collection<String> ids) {
        Map<String, User> users = new HashMap<>();
        if (!ids.isEmpty()) {
            userRepository.findAllById(new HashSet<>(ids)).forEach(u -> users.put(u.getId(), u));
        }
        return users;
    }

    private static UserSummary summary(Map<String, User> users, String id) {
        User u = id == null ? null : users.get(id);
        return u == null ? null : UserSummary.of(u);
    }

    private static List<String> memberIds(Conversation c) {
        return c.getParticipants().stream().map(Conversation.Participant::userId).toList();
    }

    private static Conversation.Participant participant(Conversation c, String userId) {
        return c.getParticipants().stream().filter(p -> p.userId().equals(userId)).findFirst().orElseThrow();
    }

    // Những người cần tải để dựng một Conversation cho viewer
    private static Stream<String> shownUserIds(Conversation c, String viewerId) {
        Stream<String> ids = !c.isGroup() ? Stream.of(peerId(c, viewerId))
                : c.getName() == null ? memberIds(c).stream().limit(3) : Stream.empty();
        String lastSender = c.getLastMessage() == null ? null : c.getLastMessage().senderId();
        return Stream.concat(ids, Stream.of(viewerId, lastSender).filter(Objects::nonNull));
    }

    private ConversationDto toDto(Conversation c, User viewer) {
        return toDto(c, viewer.getId(), usersById(shownUserIds(c, viewer.getId()).toList()));
    }

    private ConversationDto toDto(Conversation c, String viewerId, Map<String, User> users) {
        Conversation.Participant mine = participant(c, viewerId);
        Conversation.LastMessage last = c.getLastMessage();
        // Tin trước khi vào nhóm không được lộ, kể cả qua bản xem trước
        ConversationDto.MessagePreview preview = last == null || last.seq() <= mine.visibleAfter() ? null
                : new ConversationDto.MessagePreview(last.messageId(), last.seq(), summary(users, last.senderId()),
                last.type() == null ? "text" : last.type(), Boolean.TRUE.equals(last.recalled()), last.createdAt(),
                last.text());
        String name = !c.isGroup() ? null : groupName(c, users);
        String role = !c.isGroup() ? null : viewerId.equals(c.getOwnerId()) ? "owner" : "member";
        return new ConversationDto(c.getId(), c.isGroup() ? "group" : "direct", name,
                uploads.avatarUrl(c.getAvatar()),
                c.isGroup() ? null : summary(users, peerId(c, viewerId)), c.getOwnerId(), c.getParticipants().size(),
                preview, c.getLastSeq(),
                new ConversationDto.Me(role, mine.lastReadSeq(), Math.max(0, c.getLastSeq() - mine.lastReadSeq()), null),
                c.isDissolved() ? DISSOLVED : "active", c.getUpdatedAt());
    }

    // Tên đặt, hoặc ghép tên ba thành viên đầu
    static String groupName(Conversation c, Map<String, User> users) {
        return c.getName() != null ? c.getName()
                : memberIds(c).stream().limit(3).map(id -> summary(users, id)).filter(Objects::nonNull)
                .map(UserSummary::displayName).collect(Collectors.joining(", "));
    }

    // Những người cần tải để dựng một Message
    private static Stream<String> userIdsOf(Message m) {
        if (m.isSystem()) {
            return Stream.concat(Stream.of(m.getSystem().actorId()), m.getSystem().targetIds().stream());
        }
        return Stream.of(m.getSenderId());
    }

    private List<MessageDto> toDtos(List<Message> rows, Conversation c, String viewerId) {
        List<String> replyIds = rows.stream().map(Message::getReplyToId).filter(Objects::nonNull).distinct().toList();
        Map<String, Message> originals = new HashMap<>();
        if (!replyIds.isEmpty()) {
            messages.findAllById(replyIds).forEach(o -> originals.put(o.getId(), o));
        }
        Map<String, User> users = usersById(Stream.concat(rows.stream(), originals.values().stream())
                .flatMap(ChatService::userIdsOf).toList());
        Conversation.Participant viewer = participant(c, viewerId);
        return rows.stream().map(m -> toDto(m, originals.get(m.getReplyToId()), viewer, users)).toList();
    }

    private static Map<String, Integer> reactionCounts(Message m) {
        Map<String, Integer> counts = new HashMap<>();
        m.getReactions().values().forEach(type -> counts.merge(type, 1, Integer::sum));
        return counts;
    }

    private MessageDto toDto(Message m, Message original, Conversation.Participant viewer,
                                    Map<String, User> users) {
        MessageDto.SystemEvent system = !m.isSystem() ? null : new MessageDto.SystemEvent(m.getSystem().event(),
                summary(users, m.getSystem().actorId()),
                m.getSystem().targetIds().stream().map(id -> summary(users, id)).filter(Objects::nonNull).toList(),
                Objects.requireNonNullElse(m.getSystem().data(), Map.of()));
        MessageDto.ReplyTo replyTo = null;
        if (original != null) {
            // Tin gốc gửi trước khi người xem vào nhóm: không lộ người gửi lẫn nội dung
            boolean hidden = original.getSeq() <= viewer.visibleAfter();
            replyTo = new MessageDto.ReplyTo(original.getId(), original.getSeq(),
                    hidden ? null : summary(users, original.getSenderId()),
                    hidden || original.isRecalled() ? null : preview(previewSource(original)),
                    Objects.requireNonNullElse(original.getType(), "text"));
        }
        // URL file chỉ tới người thấy được tin
        List<AttachmentDto> attachments = m.getSeq() <= viewer.visibleAfter() ? List.of()
                : m.getAttachments().stream().map(uploads::dto).toList();
        return new MessageDto(m.getId(), m.getConversationId(), m.getSeq(), m.isSystem() ? null : m.getClientMsgId(),
                m.isSystem() ? null : summary(users, m.getSenderId()),
                Objects.requireNonNullElse(m.getType(), "text"), m.getContent(), attachments, system, replyTo, reactionCounts(m),
                m.getReactions().get(viewer.userId()), m.isRecalled(), m.getCreatedAt());
    }

    private static String peerId(Conversation c, String meId) {
        return c.getParticipants().stream().map(Conversation.Participant::userId)
                .filter(id -> !id.equals(meId)).findFirst().orElseThrow();
    }

    // 100 ký tự đầu, không cắt đôi một emoji (surrogate pair)
    private static String preview(String content) {
        if (content.length() <= PREVIEW_MAX) {
            return content;
        }
        return content.substring(0, Character.isHighSurrogate(content.charAt(PREVIEW_MAX - 1))
                ? PREVIEW_MAX - 1 : PREVIEW_MAX);
    }

    // Mongo chỉ lưu tới mili giây: cắt sẵn để response và dữ liệu đọc lại giống nhau
    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    private static ApiException notMember() {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.NOT_MEMBER, "Not a member of this conversation");
    }

    private static ApiException unprocessable(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }

    private static ApiException groupFull() {
        return unprocessable(ErrorCode.GROUP_FULL, "A group holds at most " + GROUP_MAX + " people");
    }

    private static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, message);
    }
}
