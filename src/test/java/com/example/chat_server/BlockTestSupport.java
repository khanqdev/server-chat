package com.example.chat_server;

import com.example.chat_server.model.User;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

// Hàm dùng chung cho các test chặn người dùng
abstract class BlockTestSupport extends FriendTestSupport {

    protected ResultActions block(User who, String targetId) throws Exception {
        return mvc.perform(put("/api/v1/blocks/" + targetId).header("Authorization", bearer(who)));
    }

    protected ResultActions unblock(User who, String targetId) throws Exception {
        return mvc.perform(delete("/api/v1/blocks/" + targetId).header("Authorization", bearer(who)));
    }

    protected ResultActions blocks(User who, String query) throws Exception {
        return mvc.perform(get("/api/v1/blocks" + query).header("Authorization", bearer(who)));
    }

    protected ResultActions friends(User who) throws Exception {
        return mvc.perform(get("/api/v1/friends").header("Authorization", bearer(who)));
    }

    protected ResultActions profile(User viewer, String userId) throws Exception {
        return mvc.perform(get("/api/v1/users/" + userId).header("Authorization", bearer(viewer)));
    }

    protected ResultActions search(User viewer, String email) throws Exception {
        return mvc.perform(get("/api/v1/users/search").param("email", email).header("Authorization", bearer(viewer)));
    }
}
