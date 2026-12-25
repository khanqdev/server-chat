package com.example.chat_server.service;

import com.example.chat_server.PushTestKeys;
import com.example.chat_server.model.Conversation;
import com.example.chat_server.model.Message;
import com.example.chat_server.model.PushSubscriptionDoc;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.ConversationRepository;
import com.example.chat_server.repository.MessageRepository;
import com.example.chat_server.repository.PushSubscriptionRepository;
import com.example.chat_server.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PushServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final MessageRepository messages = mock(MessageRepository.class);
    private final PushSubscriptionRepository subscriptions = mock(PushSubscriptionRepository.class);
    private final FocusRegistry focus = mock(FocusRegistry.class);
    private final PushGateway gateway = mock(PushGateway.class);
    private PushService service;

    @BeforeEach
    void setUp() {
        PushTestKeys.Keys vapid = PushTestKeys.generate();
        service = new PushService(mock(UserService.class), users, conversations, messages, subscriptions,
                mock(MongoTemplate.class), focus, gateway, new ObjectMapper(),
                vapid.publicKey(), vapid.privateKey(), "mailto:test@example.com");
    }

    @AfterEach
    void tearDown() {
        service.close();
    }

    private static User user(String id) {
        User u = new User();
        u.setId(id);
        u.setUsername("u-" + id);
        u.setFullName("Name " + id);
        return u;
    }

    // Nhóm: a gửi tin seq 5; b là thành viên từ đầu, c vào sau tin này
    private Message stored() {
        Message m = new Message();
        m.setId("m");
        m.setConversationId("c1");
        m.setSenderId("a");
        m.setSeq(5);
        m.setContent("chào");
        Conversation c = new Conversation();
        c.setId("c1");
        c.setType("group");
        c.setName("Nhom");
        c.setParticipants(List.of(new Conversation.Participant("a", 0, 0, 0L, Instant.now()),
                new Conversation.Participant("b", 0, 0, 0L, Instant.now()),
                new Conversation.Participant("c", 0, 0, 5L, Instant.now())));
        when(messages.findById("m")).thenReturn(Optional.of(m));
        when(conversations.findById("c1")).thenReturn(Optional.of(c));
        when(users.findAllById(any())).thenReturn(List.of(user("a"), user("b"), user("c")));
        String keys = PushTestKeys.generate().publicKey();
        when(subscriptions.findByUserIdIn(List.of("b"))).thenReturn(List.of(new PushSubscriptionDoc(
                "s1", "b", "https://fcm.googleapis.com/fcm/send/b", keys, PushTestKeys.auth(), Instant.now())));
        return m;
    }

    @Test
    void sendsAnEncryptedVapidRequestOnlyToMembersWhoCanSeeTheMessage() throws Exception {
        stored();
        when(gateway.post(any())).thenReturn(201);
        service.messageSent("m");

        var request = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(gateway, timeout(5000)).post(request.capture());
        assertThat(request.getValue().uri().getHost()).isEqualTo("fcm.googleapis.com");
        assertThat(request.getValue().headers().firstValue("Authorization").orElseThrow()).startsWith("vapid t=");
        assertThat(request.getValue().headers().firstValue("Content-Encoding")).contains("aes128gcm");
        // Người gửi và người vào sau không nằm trong danh sách nhận
        verify(subscriptions).findByUserIdIn(List.of("b"));
    }

    @Test
    void goneSubscriptionsAreDeleted() throws Exception {
        stored();
        when(gateway.post(any())).thenReturn(410);
        service.messageSent("m");
        verify(subscriptions, timeout(5000)).deleteById("s1");
    }

    @Test
    void focusedRecipientsGetNothing() throws Exception {
        stored();
        when(focus.isFocused("u-b", "c1")).thenReturn(true);
        service.messageSent("m");
        verify(focus, timeout(5000)).isFocused("u-b", "c1");
        verify(gateway, after(300).never()).post(any());
    }

    @Test
    void recalledAndSystemMessagesAreNotPushed() throws Exception {
        Message m = stored();
        m.setType("system");
        service.messageSent("m");
        Message recalled = mock(Message.class);
        when(recalled.isRecalled()).thenReturn(true);
        when(messages.findById("r")).thenReturn(Optional.of(recalled));
        service.messageSent("r");
        verify(gateway, after(500).never()).post(any());
        verify(subscriptions, never()).findByUserIdIn(any());
    }
}
