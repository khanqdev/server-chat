package com.example.chat_server;

import com.example.chat_server.model.User;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M3-05, 06, 07
class MessageActionsIT extends GroupChatTestSupport {

    private String direct(User a, User b) throws Exception {
        return read(call(a, post(API + "/direct"), "{\"userId\":\"" + b.getId() + "\"}"), "$.id");
    }

    private ResultActions recall(User who, String messageId) throws Exception {
        return call(who, post("/api/v1/messages/" + messageId + "/recall"), null);
    }

    private ResultActions react(User who, String messageId, String type) throws Exception {
        String url = "/api/v1/messages/" + messageId + "/reaction";
        return type == null ? call(who, delete(url), null)
                : call(who, put(url), "{\"type\":\"" + type + "\"}");
    }

    @Test
    void reactionsAreOnePerUserAndPerViewer() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String id = direct(an, binh);
        String m = sayOk(an, id, "chao");

        react(binh, m, "like").andExpect(status().isOk()).andExpect(jsonPath("$.reactions.like").value(1));
        react(binh, m, "love").andExpect(jsonPath("$.reactions.love").value(1))
                .andExpect(jsonPath("$.reactions.like").doesNotExist())
                .andExpect(jsonPath("$.myReaction").value("love"));
        react(binh, m, "love").andExpect(status().isOk());
        assertThat(events(an, "reaction.updated")).hasSize(2);
        react(an, m, "love").andExpect(jsonPath("$.reactions.love").value(2));
        fetch(an, "/" + id + "/messages").andExpect(jsonPath("$.items[0].myReaction").value("love"));
        react(binh, m, null).andExpect(jsonPath("$.reactions.love").value(1))
                .andExpect(jsonPath("$.myReaction").isEmpty());
        @SuppressWarnings("unchecked")
        Map<String, Object> last = (Map<String, Object>) events(an, "reaction.updated").get(3);
        assertThat(last).containsEntry("userId", binh.getId()).containsEntry("type", null);

        react(binh, m, "clap").andExpect(status().isBadRequest());
        call(binh, put("/api/v1/messages/" + m + "/reaction"), "{}").andExpect(status().isBadRequest());
        react(user("Eve"), m, "like").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        react(an, new ObjectId().toHexString(), "like").andExpect(status().isNotFound());

        block(an, binh.getId());
        react(binh, m, "wow").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("MESSAGING_RESTRICTED"));
    }

    @Test
    void recallHidesContentEverywhere() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String id = direct(an, binh);
        String m = sayOk(an, id, "goc");
        String reply = read(say(binh, id, "tra loi", m).andExpect(jsonPath("$.replyTo.preview").value("goc"))
                .andExpect(jsonPath("$.replyTo.sender.id").value(an.getId()))
                .andExpect(jsonPath("$.replyTo.seq").value(1)), "$.id");
        react(binh, m, "like");

        recall(binh, m).andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("NOT_SENDER"));
        recall(user("Eve"), m).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        recall(an, m).andExpect(status().isOk()).andExpect(jsonPath("$.recalled").value(true))
                .andExpect(jsonPath("$.content").isEmpty()).andExpect(jsonPath("$.reactions").isEmpty());
        recall(an, m).andExpect(status().isOk());
        assertThat(events(binh, "message.recalled"))
                .containsExactly(Map.of("conversationId", id, "messageId", m, "seq", 1L));

        fetch(binh, "/" + id + "/messages").andExpect(jsonPath("$.items[0].content").isEmpty())
                .andExpect(jsonPath("$.items[1].replyTo.preview").isEmpty());
        react(binh, m, "like").andExpect(status().isBadRequest());
        say(binh, id, "x", m).andExpect(status().isBadRequest());

        recall(binh, reply).andExpect(status().isOk());
        fetch(an, "/" + id).andExpect(jsonPath("$.lastMessage.recalled").value(true))
                .andExpect(jsonPath("$.lastMessage.text").isEmpty());
        assertThat(mongo.getCollection("messages").countDocuments(new Document("content", "goc"))).isZero();
    }

    @Test
    void recallWindowIsTwentyFourHoursAndReplyMustBeInTheSameConversation() throws Exception {
        User an = user("An");
        String id = direct(an, user("Binh"));
        String m = sayOk(an, id, "cu");
        mongo.getCollection("messages").updateOne(new Document("_id", new ObjectId(m)), new Document("$set",
                new Document("createdAt", Date.from(Instant.now().minus(Duration.ofHours(25))))));
        recall(an, m).andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("RECALL_WINDOW_EXPIRED"));

        say(an, direct(an, user("Chi")), "x", m).andExpect(status().isBadRequest());
        say(an, id, "x", "khong-phai-id").andExpect(status().isBadRequest());
    }

    // Tài liệu S5 không có type, joinedSeq, joinedAt, reactions, recalled
    @Test
    void documentsWrittenByS5KeepWorking() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        ObjectId conversation = new ObjectId();
        ObjectId message = new ObjectId();
        Date at = new Date();
        List<Document> participants = List.of(an, binh).stream().map(u -> new Document("userId", u.getId())
                .append("lastReadSeq", 0L).append("lastDeliveredSeq", 0L)).toList();
        mongo.getCollection("conversations").insertOne(new Document("_id", conversation)
                .append("pairKey", com.example.chat_server.service.PairKey.of(an.getId(), binh.getId()))
                .append("participants", participants).append("lastSeq", 1L)
                .append("lastMessage", new Document("messageId", message.toHexString()).append("seq", 1L)
                        .append("senderId", an.getId()).append("text", "cu").append("createdAt", at))
                .append("createdAt", at).append("updatedAt", at));
        mongo.getCollection("messages").insertOne(new Document("_id", message)
                .append("conversationId", conversation.toHexString()).append("seq", 1L).append("senderId", an.getId())
                .append("clientMsgId", "old").append("content", "cu").append("createdAt", at));

        fetch(binh, "").andExpect(jsonPath("$.items[0].type").value("direct"))
                .andExpect(jsonPath("$.items[0].lastMessage.type").value("text"))
                .andExpect(jsonPath("$.items[0].lastMessage.text").value("cu"));
        fetch(binh, "/" + conversation + "/members").andExpect(jsonPath("$[0].joinedAt").isNotEmpty());
        fetch(binh, "/" + conversation + "/messages").andExpect(jsonPath("$.items[0].type").value("text"))
                .andExpect(jsonPath("$.items[0].recalled").value(false));
        react(binh, message.toHexString(), "haha").andExpect(jsonPath("$.reactions.haha").value(1));
        say(binh, conversation.toHexString(), "moi", message.toHexString()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.seq").value(2)).andExpect(jsonPath("$.replyTo.preview").value("cu"));
        recall(an, message.toHexString()).andExpect(status().isOk());
    }
}
