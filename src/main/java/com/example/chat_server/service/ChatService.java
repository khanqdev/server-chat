package com.example.chat_server.service;

import com.example.chat_server.dto.*;
import com.example.chat_server.exception.ApiException;
import com.example.chat_server.exception.ErrorCode;
import com.example.chat_server.model.Conversation;
import com.example.chat_server.model.Message;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.ConversationRepository;
import com.example.chat_server.repository.MessageRepository;
import com.example.chat_server.repository.UserRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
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

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

// Chat 1-1 (M3-01, 02, 03, 11, 12). Người gọi luôn là username trong token.
@Service
public class ChatService {

    static final int CONTENT_MAX = 5000;
    private static final int PREVIEW_MAX = 100;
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
    private final MongoTemplate mongo;
    private final RealtimeEventPublisher publisher;
    private final boolean rateLimitEnabled;
    // Trong bộ nhớ của một instance; hết 1 phút không gửi thì quên (dài hơn thời gian chặn 30 giây)
    private final Cache<String, SendWindow> sendWindows = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterAccess(Duration.ofMinutes(1)).build();

    public ChatService(UserService userService, BlockService blockService, UserRepository userRepository,
                       ConversationRepository conversations, MessageRepository messages, MongoTemplate mongo,
                       RealtimeEventPublisher publisher,
                       @Value("${app.rate-limit.enabled:true}") boolean rateLimitEnabled) {
        this.userService = userService;
        this.blockService = blockService;
        this.userRepository = userRepository;
        this.conversations = conversations;
        this.messages = messages;
        this.mongo = mongo;
        this.publisher = publisher;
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
            return new DirectResult(toDto(existing, me, peer), false);
        }
        checkMayMessage(me.getId(), peer.getId());
        Conversation c = new Conversation();
        c.setPairKey(pairKey);
        c.setParticipants(List.of(new Conversation.Participant(me.getId(), 0, 0),
                new Conversation.Participant(peer.getId(), 0, 0)));
        c.setCreatedAt(now());
        c.setUpdatedAt(c.getCreatedAt());
        try {
            conversations.insert(c);
        } catch (DuplicateKeyException e) {
            // Người kia vừa tạo cùng lúc
            return new DirectResult(toDto(conversations.findByPairKey(pairKey).orElseThrow(), me, peer), false);
        }
        return new DirectResult(toDto(c, me, peer), true);
    }

    public ConversationDto get(String username, String conversationId) {
        User me = userService.requireCurrent(username);
        Conversation c = requireMember(conversationId, me);
        return toDto(c, me, userRepository.findById(peerId(c, me.getId())).orElse(null));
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
        Map<String, User> peers = new HashMap<>();
        userRepository.findAllById(page.stream().map(c -> peerId(c, me.getId())).toList())
                .forEach(u -> peers.put(u.getId(), u));
        List<ConversationDto> items = page.stream()
                .map(c -> toDto(c, me, peers.get(peerId(c, me.getId())))).toList();
        Conversation last = page.isEmpty() ? null : page.get(page.size() - 1);
        String next = more ? new PageCursor(String.valueOf(last.getUpdatedAt().toEpochMilli()), last.getId()).encode() : null;
        return new PageResponse<>(items, next);
    }

    public List<MemberDto> members(String username, String conversationId) {
        Conversation c = requireMember(conversationId, userService.requireCurrent(username));
        return c.getParticipants().stream().map(p -> new MemberDto(
                userRepository.findById(p.userId()).map(UserSummary::of).orElse(null),
                "member", c.getCreatedAt(), p.lastReadSeq(), p.lastDeliveredSeq())).toList();
    }

    // afterSeq: bù tin bị lỡ; ngược lại lấy các tin mới nhất (trước beforeSeq nếu có)
    public MessageHistory history(String username, String conversationId, Long beforeSeq, Long afterSeq, Integer limit) {
        if (beforeSeq != null && afterSeq != null) {
            throw UserService.invalid("afterSeq", "use either beforeSeq or afterSeq");
        }
        Conversation c = requireMember(conversationId, userService.requireCurrent(username));
        boolean forward = afterSeq != null;
        int size = limit == null || limit < 1 ? (forward ? 100 : 30) : Math.min(limit, 100);
        Criteria criteria = Criteria.where("conversationId").is(c.getId());
        if (forward) {
            criteria.and("seq").gt(afterSeq);
        } else if (beforeSeq != null) {
            criteria.and("seq").lt(beforeSeq);
        }
        List<Message> rows = new ArrayList<>(mongo.find(Query.query(criteria)
                .with(Sort.by(forward ? Sort.Direction.ASC : Sort.Direction.DESC, "seq"))
                .limit(size + 1), Message.class));
        boolean more = rows.size() > size;
        if (more) {
            rows.remove(size);
        }
        if (!forward) {
            Collections.reverse(rows);
        }
        Map<String, UserSummary> senders = new HashMap<>();
        userRepository.findAllById(c.getParticipants().stream().map(Conversation.Participant::userId).toList())
                .forEach(u -> senders.put(u.getId(), UserSummary.of(u)));
        return new MessageHistory(rows.stream().map(m -> MessageDto.of(m, senders.get(m.getSenderId()))).toList(), more);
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
        if (body.type() != null && !"text".equals(body.type())) {
            throw UserService.invalid("type", "only text messages are supported");
        }
        if (body.attachmentFileIds() != null && !body.attachmentFileIds().isEmpty()) {
            throw UserService.invalid("attachmentFileIds", "attachments are not supported yet");
        }
        if (body.replyToId() != null) {
            throw UserService.invalid("replyToId", "replies are not supported yet");
        }
        String content = body.content() == null ? "" : body.content().strip();
        if (content.isEmpty() || content.length() > CONTENT_MAX) {
            throw UserService.invalid("content", "content must be 1 to " + CONTENT_MAX + " characters");
        }
        User peer = userRepository.findById(peerId(c, me.getId())).orElseThrow(() -> notFound("User not found"));
        checkMayMessage(me.getId(), peer.getId());
        checkSendLimit(me.getId());

        Query byId = Query.query(Criteria.where("id").is(c.getId()));
        Message m = new Message();
        m.setConversationId(c.getId());
        m.setSenderId(me.getId());
        m.setClientMsgId(clientMsgId);
        m.setContent(content);
        m.setCreatedAt(now());
        m.setSeq(mongo.findAndModify(byId, new Update().inc("lastSeq", 1),
                FindAndModifyOptions.options().returnNew(true), Conversation.class).getLastSeq());
        try {
            messages.insert(m);
        } catch (DuplicateKeyException e) {
            // Hai lần gửi cùng clientMsgId chạy song song: seq vừa cấp bị bỏ trống
            return duplicate(messages.findBySenderIdAndClientMsgId(me.getId(), clientMsgId).orElseThrow(() -> e), c, me);
        }

        // shortcut: không dùng transaction, crash giữa chừng để lại tin chưa có trong lastMessage cho tới tin kế
        Update preview = new Update()
                .set("lastMessage", new Conversation.LastMessage(m.getId(), m.getSeq(), me.getId(),
                        preview(content), m.getCreatedAt()))
                .max("updatedAt", m.getCreatedAt());
        // Đúng một tin thắng điều kiện lastMessage == null, kể cả khi hai người cùng gửi tin đầu
        boolean first = mongo.updateFirst(Query.query(Criteria.where("id").is(c.getId()).and("lastMessage").is(null)),
                preview, Conversation.class).getModifiedCount() > 0;
        if (!first) {
            mongo.updateFirst(Query.query(Criteria.where("id").is(c.getId()).and("lastMessage.seq").lt(m.getSeq())),
                    preview, Conversation.class);
        }
        advance(c.getId(), me.getId(), "lastReadSeq", m.getSeq());
        advance(c.getId(), me.getId(), "lastDeliveredSeq", m.getSeq());

        MessageDto dto = MessageDto.of(m, UserSummary.of(me));
        if (first) {
            Conversation fresh = conversations.findById(c.getId()).orElseThrow();
            publisher.publishToUser(me, "conversation.created", toDto(fresh, me, peer));
            publisher.publishToUser(peer, "conversation.created", toDto(fresh, peer, me));
        }
        publisher.publishToUser(me, "message.new", dto);
        publisher.publishToUser(peer, "message.new", dto);
        return new SendResult(dto, true);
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
        List<User> both = new ArrayList<>();
        userRepository.findAllById(c.getParticipants().stream().map(Conversation.Participant::userId).toList())
                .forEach(both::add);
        Map<String, Object> data = Map.of("conversationId", c.getId(), "userId", me.getId(), "seq", capped);
        if (advance(c.getId(), me.getId(), "lastDeliveredSeq", capped)) {
            both.forEach(u -> publisher.publishToUser(u, "delivery.updated", data));
        }
        if (read && advance(c.getId(), me.getId(), "lastReadSeq", capped)) {
            both.forEach(u -> publisher.publishToUser(u, "read.updated", data));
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
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
        return c;
    }

    private SendResult duplicate(Message old, Conversation c, User me) {
        if (!old.getConversationId().equals(c.getId())) {
            throw UserService.invalid("clientMsgId", "clientMsgId was used in another conversation");
        }
        return new SendResult(MessageDto.of(old, UserSummary.of(me)), false);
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

    private ConversationDto toDto(Conversation c, User me, User peer) {
        Conversation.Participant mine = c.getParticipants().stream()
                .filter(p -> p.userId().equals(me.getId())).findFirst().orElseThrow();
        UserSummary peerSummary = peer == null ? null : UserSummary.of(peer);
        Conversation.LastMessage last = c.getLastMessage();
        ConversationDto.MessagePreview preview = last == null ? null : new ConversationDto.MessagePreview(
                last.messageId(), last.seq(),
                last.senderId().equals(me.getId()) ? UserSummary.of(me) : peerSummary,
                "text", false, last.createdAt(), last.text());
        return new ConversationDto(c.getId(), "direct", null, null, peerSummary, null, 2, preview, c.getLastSeq(),
                new ConversationDto.Me(null, mine.lastReadSeq(), Math.max(0, c.getLastSeq() - mine.lastReadSeq()), null),
                "active", c.getUpdatedAt());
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

    private static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, message);
    }
}
