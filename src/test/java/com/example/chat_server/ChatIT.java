package com.example.chat_server;

import com.example.chat_server.model.User;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// REST của chat 1-1 (contract 2.4, 2.5)
class ChatIT extends BlockTestSupport {

    private static final String API = "/api/v1/conversations";

    private ResultActions open(User who, String userId) throws Exception {
        return mvc.perform(post(API + "/direct").header("Authorization", bearer(who))
                .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + userId + "\"}"));
    }

    private String openOk(User who, User peer) throws Exception {
        return JsonPath.read(open(who, peer.getId()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private ResultActions say(User who, String conversationId, String clientMsgId, String content) throws Exception {
        return mvc.perform(post(API + "/" + conversationId + "/messages").header("Authorization", bearer(who))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientMsgId\":\"" + clientMsgId + "\",\"type\":\"text\",\"content\":\"" + content + "\"}"));
    }

    private ResultActions say(User who, String conversationId, String content) throws Exception {
        return say(who, conversationId, UUID.randomUUID().toString(), content);
    }

    private ResultActions fetch(User who, String path) throws Exception {
        return mvc.perform(get(API + path).header("Authorization", bearer(who)));
    }

    private ResultActions read(User who, String conversationId, long seq) throws Exception {
        return mvc.perform(post(API + "/" + conversationId + "/read").header("Authorization", bearer(who))
                .contentType(MediaType.APPLICATION_JSON).content("{\"seq\":" + seq + "}"));
    }

    @Test
    void openIsIdempotentAndEmptyConversationIsNotListed() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        open(an, binh.getId()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("direct"))
                .andExpect(jsonPath("$.peer.id").value(binh.getId()))
                .andExpect(jsonPath("$.lastSeq").value(0))
                .andExpect(jsonPath("$.memberCount").value(2));
        String id = openOk(binh, an);
        open(an, binh.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        fetch(an, "").andExpect(jsonPath("$.items").isEmpty());
        fetch(an, "/" + id).andExpect(status().isOk());
        open(an, an.getId()).andExpect(status().isBadRequest());
        open(an, "000000000000000000000000").andExpect(status().isNotFound());
        verifyNoEvents();
    }

    @Test
    void sendUpdatesUnreadAndPublishesEventsAndResendReturnsTheOldMessage() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String id = openOk(an, binh);
        String clientMsgId = UUID.randomUUID().toString();

        say(an, id, clientMsgId, "  xin chao  ").andExpect(status().isCreated())
                .andExpect(jsonPath("$.seq").value(1))
                .andExpect(jsonPath("$.content").value("xin chao"))
                .andExpect(jsonPath("$.sender.id").value(an.getId()));
        say(an, id, clientMsgId, "khac").andExpect(status().isOk()).andExpect(jsonPath("$.content").value("xin chao"));
        say(an, id, "hai").andExpect(jsonPath("$.seq").value(2));

        for (User u : List.of(an, binh)) {
            verifyEvent(u, "conversation.created", 1);
            verifyEvent(u, "message.new", 2);
        }
        fetch(binh, "").andExpect(jsonPath("$.items[0].me.unreadCount").value(2))
                .andExpect(jsonPath("$.items[0].lastMessage.text").value("hai"))
                .andExpect(jsonPath("$.items[0].peer.id").value(an.getId()));
        fetch(an, "").andExpect(jsonPath("$.items[0].me.unreadCount").value(0));
        fetch(an, "?updatedAfter=2000-01-01T00:00:00Z").andExpect(jsonPath("$.items.length()").value(1));
        fetch(an, "?updatedAfter=2999-01-01T00:00:00Z").andExpect(jsonPath("$.items").isEmpty());
        fetch(an, "?updatedAfter=hom-qua").andExpect(status().isBadRequest());
    }

    @Test
    void readOnlyMovesForwardAndImpliesDelivered() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String id = openOk(an, binh);
        say(an, id, "mot");
        say(an, id, "hai");

        read(binh, id, 99).andExpect(status().isNoContent());
        read(binh, id, 1).andExpect(status().isNoContent());

        verifyEvent(an, "read.updated", 1);
        verifyEvent(an, "delivery.updated", 1);
        fetch(an, "/" + id + "/members")
                .andExpect(jsonPath("$[?(@.user.id=='" + binh.getId() + "')].lastReadSeq").value(2))
                .andExpect(jsonPath("$[?(@.user.id=='" + binh.getId() + "')].lastDeliveredSeq").value(2));
        fetch(binh, "/" + id).andExpect(jsonPath("$.me.unreadCount").value(0));
    }

    @Test
    void historyPagesBothWaysAndConversationsPage() throws Exception {
        User an = user("An");
        String id = openOk(an, user("Binh"));
        for (int i = 1; i <= 5; i++) {
            say(an, id, "tin " + i);
        }
        fetch(an, "/" + id + "/messages?limit=2").andExpect(jsonPath("$.items[0].seq").value(4))
                .andExpect(jsonPath("$.items[1].seq").value(5)).andExpect(jsonPath("$.hasMore").value(true));
        fetch(an, "/" + id + "/messages?beforeSeq=3").andExpect(jsonPath("$.items[0].seq").value(1))
                .andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.hasMore").value(false));
        fetch(an, "/" + id + "/messages?afterSeq=3").andExpect(jsonPath("$.items[0].seq").value(4))
                .andExpect(jsonPath("$.items.length()").value(2));

        String second = openOk(an, user("Chi"));
        Thread.sleep(5);
        say(an, second, "moi nhat");
        String page = fetch(an, "?limit=1").andExpect(jsonPath("$.items[0].id").value(second))
                .andReturn().getResponse().getContentAsString();
        fetch(an, "?limit=1&cursor=" + JsonPath.<String>read(page, "$.nextCursor"))
                .andExpect(jsonPath("$.items[0].id").value(id)).andExpect(jsonPath("$.nextCursor").isEmpty());
    }

    @Test
    void outsidersAreRejected() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        User eve = user("Eve");
        String id = openOk(an, binh);
        for (ResultActions r : List.of(fetch(eve, "/" + id), fetch(eve, "/" + id + "/members"),
                fetch(eve, "/" + id + "/messages"), say(eve, id, "chen"), read(eve, id, 1))) {
            r.andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        }
        fetch(an, "/000000000000000000000000").andExpect(status().isNotFound());
    }

    @Test
    void blockStopsSendingButKeepsHistory() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String id = openOk(an, binh);
        say(an, id, "truoc khi chan");
        block(binh, an.getId());

        say(an, id, "sau khi chan").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("MESSAGING_RESTRICTED"));
        say(binh, id, "toi chan ban").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("USER_BLOCKED"));
        fetch(an, "/" + id + "/messages").andExpect(jsonPath("$.items.length()").value(1));
        open(an, binh.getId()).andExpect(status().isOk());

        User chi = user("Chi");
        block(chi, an.getId());
        open(an, chi.getId()).andExpect(status().isForbidden());
    }

    @Test
    void invalidContentIsRejected() throws Exception {
        User an = user("An");
        String id = openOk(an, user("Binh"));
        say(an, id, "   ").andExpect(status().isBadRequest());
        say(an, id, "a".repeat(5001)).andExpect(status().isBadRequest());
        say(an, id, "khong-phai-uuid", "x").andExpect(status().isBadRequest());
        say(an, id, "a".repeat(5000)).andExpect(status().isCreated());
    }

    @Test
    void concurrentSendsGetDistinctSeqAndDuplicatesStoreOneMessage() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String id = openOk(an, binh);
        String same = UUID.randomUUID().toString();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var tasks = IntStream.range(0, 24).<java.util.concurrent.Callable<String>>mapToObj(i -> () ->
                    say(i % 2 == 0 ? an : binh, id, "c" + i).andReturn().getResponse().getContentAsString()).toList();
            List<Integer> seqs = pool.invokeAll(tasks).stream()
                    .map(f -> JsonPath.<Integer>read(f.resultNow(), "$.seq")).sorted().toList();
            assertThat(seqs).isEqualTo(IntStream.rangeClosed(1, 24).boxed().toList());

            var resends = IntStream.range(0, 8).<java.util.concurrent.Callable<String>>mapToObj(i -> () ->
                    say(an, id, same, "mot lan").andReturn().getResponse().getContentAsString()).toList();
            assertThat(pool.invokeAll(resends).stream()
                    .map(f -> JsonPath.<String>read(f.resultNow(), "$.id")).distinct()).hasSize(1);
        }
        verifyEvent(an, "conversation.created", 1);
        fetch(an, "/" + id + "/messages?limit=100").andExpect(jsonPath("$.items.length()").value(25));
    }
}
