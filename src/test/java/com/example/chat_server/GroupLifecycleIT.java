package com.example.chat_server;

import com.example.chat_server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M4-05, M4-06, M4-10: rời nhóm, giải tán, đổi tên
class GroupLifecycleIT extends GroupChatTestSupport {

    private ResultActions leave(User who, String id, String newOwnerId) throws Exception {
        return call(who, post(API + "/" + id + "/leave"),
                newOwnerId == null ? null : "{\"newOwnerId\":\"" + newOwnerId + "\"}");
    }

    @Test
    void ownerMustTransferThenLeaves() throws Exception {
        User owner = user("Chu");
        User b = friendOf(owner, "B");
        User c = friendOf(owner, "C");
        String id = groupOk(owner, b, c);

        leave(owner, id, null).andExpect(status().is(422))
                .andExpect(jsonPath("$.error.code").value("OWNER_MUST_TRANSFER"));
        leave(owner, id, owner.getId()).andExpect(status().isBadRequest());
        leave(owner, id, b.getId()).andExpect(status().isNoContent());

        fetch(b, "/" + id).andExpect(jsonPath("$.me.role").value("owner")).andExpect(jsonPath("$.memberCount").value(2));
        fetch(c, "/" + id + "/messages").andExpect(jsonPath("$.items[1].system.event").value("member.left"))
                .andExpect(jsonPath("$.items[2].system.event").value("owner.transferred"))
                .andExpect(jsonPath("$.items[2].system.targets[0].id").value(b.getId()));
        fetch(owner, "/" + id).andExpect(status().isForbidden());
        assertThat(events(owner, "conversation.removed")).hasSize(1);
        assertThat(events(owner, "message.new")).hasSize(1); // chỉ tin tạo nhóm

        leave(c, id, null).andExpect(status().isNoContent());
        fetch(b, "/" + id).andExpect(jsonPath("$.memberCount").value(1));
    }

    @Test
    void dissolvedGroupIsReadOnly() throws Exception {
        User owner = user("Chu");
        User b = friendOf(owner, "B");
        User c = friendOf(owner, "C");
        String id = groupOk(owner, b, c);
        String message = sayOk(b, id, "xin chao");

        call(b, delete(API + "/" + id), null).andExpect(status().isForbidden());
        call(owner, delete(API + "/" + id), null).andExpect(status().isNoContent());

        for (ResultActions write : List.of(
                say(b, id, "nua", null),
                add(owner, id, friendOf(owner, "D")),
                remove(owner, id, c),
                leave(c, id, null),
                call(owner, delete(API + "/" + id), null),
                call(owner, patch(API + "/" + id), "{\"name\":\"moi\"}"),
                call(c, put("/api/v1/messages/" + message + "/reaction"), "{\"type\":\"love\"}"),
                call(b, post("/api/v1/messages/" + message + "/recall"), null))) {
            write.andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("CONVERSATION_DISSOLVED"));
        }
        fetch(c, "/" + id).andExpect(jsonPath("$.status").value("dissolved"));
        fetch(c, "/" + id + "/messages").andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[2].system.event").value("group.dissolved"));
    }

    @Test
    void onlyOwnerRenames() throws Exception {
        User owner = user("Chu");
        User b = friendOf(owner, "B");
        User c = friendOf(owner, "C");
        String id = groupOk(owner, b, c);

        call(b, patch(API + "/" + id), "{\"name\":\"x\"}").andExpect(status().isForbidden());
        call(owner, patch(API + "/" + id), "{\"name\":\" Du an \"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Du an"));
        fetch(b, "/" + id + "/messages").andExpect(jsonPath("$.items[1].system.event").value("group.renamed"))
                .andExpect(jsonPath("$.items[1].system.data.newName").value("Du an"));
        // Tên rỗng: quay về tên tự ghép
        call(owner, patch(API + "/" + id), "{\"name\":\"  \"}").andExpect(jsonPath("$.name").value("Chu, B, C"));
        fetch(b, "/" + id).andExpect(jsonPath("$.lastSeq").value(3));
    }
}
