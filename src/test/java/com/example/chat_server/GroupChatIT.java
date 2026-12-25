package com.example.chat_server;

import com.example.chat_server.dto.ConversationDto;
import com.example.chat_server.dto.MessageDto;
import com.example.chat_server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M4-01..03
class GroupChatIT extends GroupChatTestSupport {

    @Test
    void createListsUnnamedGroupAndSendsSystemMessage() throws Exception {
        User an = user("An");
        User binh = friendOf(an, "Binh");
        User chi = friendOf(an, "Chi");
        String id = read(createGroup(an, "  ", binh, chi, an, binh).andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("group"))
                .andExpect(jsonPath("$.name").value("An, Binh, Chi"))
                .andExpect(jsonPath("$.ownerId").value(an.getId()))
                .andExpect(jsonPath("$.memberCount").value(3))
                .andExpect(jsonPath("$.me.role").value("owner"))
                .andExpect(jsonPath("$.me.unreadCount").value(0)), "$.id");
        // Hai nhóm và tin hệ thống thứ hai không đụng index unique
        createGroup(an, "Hai", binh, chi).andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Hai"));

        fetch(binh, "/" + id).andExpect(jsonPath("$.me.role").value("member"))
                .andExpect(jsonPath("$.me.unreadCount").value(1))
                .andExpect(jsonPath("$.lastMessage.type").value("system"))
                .andExpect(jsonPath("$.lastMessage.text").isEmpty());
        fetch(binh, "/" + id + "/messages").andExpect(jsonPath("$.items[0].system.event").value("group.created"))
                .andExpect(jsonPath("$.items[0].system.actor.id").value(an.getId()))
                .andExpect(jsonPath("$.items[0].system.targets.length()").value(2))
                .andExpect(jsonPath("$.items[0].sender").isEmpty())
                .andExpect(jsonPath("$.items[0].clientMsgId").isEmpty());
        fetch(binh, "").andExpect(jsonPath("$.items.length()").value(2));
        fetch(binh, "/" + id + "/members").andExpect(jsonPath("$[0].role").value("owner"))
                .andExpect(jsonPath("$[1].role").value("member"));
        assertThat(events(binh, "conversation.created")).hasSize(2);
        assertThat(events(binh, "message.new")).hasSize(2);

        // Quy tắc chặn chỉ áp dụng cho chat 1-1
        block(binh, an.getId());
        say(an, id, "chao", null).andExpect(status().isCreated());
        assertThat(events(chi, "message.new")).hasSize(3);
    }

    @Test
    void createRejectsBadInput() throws Exception {
        User an = user("An");
        User binh = friendOf(an, "Binh");
        createGroup(an, "x", binh, an).andExpect(status().is(422))
                .andExpect(jsonPath("$.error.code").value("GROUP_TOO_SMALL"));
        createGroup(an, "x", binh, user("La")).andExpect(status().is(422))
                .andExpect(jsonPath("$.error.code").value("NOT_FRIENDS"));
        createGroup(an, "x".repeat(101), binh, friendOf(an, "Chi")).andExpect(status().isBadRequest());
        User[] many = IntStream.range(0, 100).mapToObj(i -> user("m" + i)).toArray(User[]::new);
        createGroup(an, "x", many).andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("GROUP_FULL"));
        verifyNoEvents();
    }

    @Test
    void newMemberSeesNothingSentBeforeJoining() throws Exception {
        User an = user("An");
        User binh = friendOf(an, "Binh");
        User chi = friendOf(an, "Chi");
        User dung = friendOf(an, "Dung");
        String id = groupOk(an, binh, chi);
        String secret = sayOk(binh, id, "bi mat");

        add(an, id, dung, binh).andExpect(status().isOk()).andExpect(jsonPath("$.memberCount").value(4));
        assertThat(events(dung, "conversation.created")).hasSize(1);
        assertThat(events(dung, "message.new")).hasSize(1);
        assertThat(events(binh, "conversation.updated")).hasSize(1);
        ConversationDto created = (ConversationDto) events(dung, "conversation.created").get(0);
        assertThat(created.lastMessage().type()).isEqualTo("system");
        assertThat(created.me().lastReadSeq()).isEqualTo(2);
        assertThat(created.me().unreadCount()).isEqualTo(1);

        fetch(dung, "/" + id + "/messages").andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].system.event").value("member.added"))
                .andExpect(jsonPath("$.hasMore").value(false));
        fetch(dung, "/" + id + "/messages?afterSeq=0").andExpect(jsonPath("$.items.length()").value(1));
        fetch(dung, "/" + id + "/messages?beforeSeq=3").andExpect(jsonPath("$.items").isEmpty());

        // Trả lời tin cũ: người mới không thấy người gửi lẫn nội dung, người cũ thấy
        say(chi, id, "tra loi", secret).andExpect(status().isCreated())
                .andExpect(jsonPath("$.replyTo.preview").value("bi mat"));
        fetch(dung, "/" + id + "/messages?afterSeq=3").andExpect(jsonPath("$.items[0].replyTo.preview").isEmpty())
                .andExpect(jsonPath("$.items[0].replyTo.sender").isEmpty());
        MessageDto pushed = (MessageDto) events(dung, "message.new").get(1);
        assertThat(pushed.replyTo().preview()).isNull();
        assertThat(pushed.replyTo().sender()).isNull();

        // Tin không thấy được thì như không tồn tại
        for (ResultActions r : List.of(call(dung, post("/api/v1/messages/" + secret + "/recall"), null), react(dung, secret))) {
            r.andExpect(status().isNotFound());
        }
        say(dung, id, "x", secret).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields[0]").value("replyToId"));
        react(binh, secret).andExpect(status().isOk());
        assertThat(events(chi, "reaction.updated")).hasSize(1);
        assertThat(events(dung, "reaction.updated")).isEmpty();
    }

    private ResultActions react(User who, String messageId) throws Exception {
        return call(who, org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/messages/" + messageId + "/reaction"), "{\"type\":\"like\"}");
    }

    @Test
    void lastMessageFromBeforeJoiningIsHidden() throws Exception {
        User an = user("An");
        User binh = friendOf(an, "Binh");
        User chi = friendOf(an, "Chi");
        String id = groupOk(an, binh, chi);
        // Giả lập lúc người mới đã vào nhưng tin hệ thống chưa kịp ghi
        mongo.getCollection("conversations").updateOne(new org.bson.Document(),
                new org.bson.Document("$set", new org.bson.Document("participants.2.joinedSeq", 1L)));
        fetch(chi, "/" + id).andExpect(jsonPath("$.lastMessage").isEmpty());
    }

    @Test
    void ownerRemovesMemberWhoThenReadsAndReceivesNothing() throws Exception {
        User an = user("An");
        User binh = friendOf(an, "Binh");
        User chi = friendOf(an, "Chi");
        String id = groupOk(an, binh, chi);

        remove(binh, id, chi).andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        add(binh, id, chi).andExpect(status().isForbidden());
        remove(an, id, an).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields[0]").value("userId"));
        add(an, id, user("La")).andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("NOT_FRIENDS"));
        remove(an, id, chi).andExpect(status().isNoContent());
        remove(an, id, chi).andExpect(status().isNoContent());

        assertThat(events(chi, "conversation.removed"))
                .containsExactly(java.util.Map.of("conversationId", id, "reason", "removed"));
        assertThat(events(binh, "conversation.updated")).hasSize(1);
        int before = events(chi, "message.new").size();
        sayOk(binh, id, "sau khi xoa");
        assertThat(events(chi, "message.new")).hasSize(before);
        for (ResultActions r : List.of(fetch(chi, "/" + id), fetch(chi, "/" + id + "/messages"),
                fetch(chi, "/" + id + "/members"), say(chi, id, "x", null))) {
            r.andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        }
        fetch(chi, "").andExpect(jsonPath("$.items").isEmpty());
        fetch(binh, "/" + id + "/messages").andExpect(jsonPath("$.items[1].system.event").value("member.removed"))
                .andExpect(jsonPath("$.items[1].system.targets[0].id").value(chi.getId()));
    }

    @Test
    void memberEndpointsRejectDirectChats() throws Exception {
        User an = user("An");
        User binh = friendOf(an, "Binh");
        String id = read(call(an, post(API + "/direct"), "{\"userId\":\"" + binh.getId() + "\"}"), "$.id");
        add(an, id, binh).andExpect(status().isBadRequest());
        remove(an, id, binh).andExpect(status().isBadRequest());
        fetch(an, "/" + id + "/members").andExpect(status().isOk());
    }

    @Test
    void concurrentAddsNeverExceedTheCap() throws Exception {
        User an = user("An");
        User[] first = IntStream.range(0, 97).mapToObj(i -> friendOf(an, "m" + i)).toArray(User[]::new);
        String id = groupOk(an, first); // 98 người
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            User extra = friendOf(an, "e" + i);
            tasks.add(() -> add(an, id, extra).andReturn().getResponse().getStatus());
        }
        try (var pool = Executors.newFixedThreadPool(6)) {
            assertThat(pool.invokeAll(tasks).stream().map(f -> f.resultNow()))
                    .containsExactlyInAnyOrder(200, 200, 422, 422, 422, 422);
        }
        fetch(an, "/" + id).andExpect(jsonPath("$.memberCount").value(100)).andExpect(jsonPath("$.lastSeq").value(3));
    }
}
