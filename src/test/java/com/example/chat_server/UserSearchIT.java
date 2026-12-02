package com.example.chat_server;

import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import com.example.chat_server.service.PairKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-02: AC1-8, AC10 (AC9 không áp dụng: không có cờ ẩn khỏi tìm kiếm)
class UserSearchIT extends IntegrationTestBase {

    @Autowired FriendshipRepository friendships;
    @Autowired FriendRequestRepository requests;

    private ResultActions search(User caller, String email) throws Exception {
        return mvc.perform(get("/api/v1/users/search").param("email", email).header("Authorization", bearer(caller)));
    }

    @Test
    void foundByExactEmailCaseAndSpacesInsensitive() throws Exception { // AC1, AC2, AC7
        User me = user("An");
        User b = user("Binh Tran");
        search(me, "  " + b.getEmail().toUpperCase() + " ").andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(b.getId()))
                .andExpect(jsonPath("$.user.displayName").value("Binh Tran"))
                .andExpect(jsonPath("$.relation").value("none"))
                .andExpect(jsonPath("$.user.email").doesNotExist())
                .andExpect(jsonPath("$.user.username").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.googleId").doesNotExist());
    }

    @Test
    void partialOrUnknownEmailIs404() throws Exception { // AC3, AC4
        User me = user("An");
        User b = user("Binh");
        for (String q : new String[]{b.getEmail().substring(1), "nobody@example.com"}) {
            search(me, q).andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        }
        // Contract v0.3 (A3): email sai định dạng là 400 VALIDATION_FAILED { fields: ["email"] }
        for (String q : new String[]{"b", "b@x", "@example.com"}) {
            search(me, q).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.details.fields[0]").value("email"));
        }
    }

    @Test
    void relations() throws Exception { // AC5, AC6
        User me = user("An");
        User friend = user("F");
        User out = user("O");
        User in = user("I");
        Friendship f = new Friendship();
        f.setPairKey(PairKey.of(me.getId(), friend.getId()));
        f.setUserIds(List.of(me.getId(), friend.getId()));
        f.setCreatedAt(Instant.now());
        friendships.save(f);
        pending(me, out);
        pending(in, me);

        // requestId chỉ có khi đang có lời mời chờ (contract v0.3, A3)
        search(me, friend.getEmail()).andExpect(jsonPath("$.relation").value("friend"))
                .andExpect(jsonPath("$.requestId").value(org.hamcrest.Matchers.nullValue()));
        search(me, out.getEmail()).andExpect(jsonPath("$.relation").value("outgoing_request"))
                .andExpect(jsonPath("$.requestId").isString());
        search(me, in.getEmail()).andExpect(jsonPath("$.relation").value("incoming_request"))
                .andExpect(jsonPath("$.requestId").isString());
        search(me, me.getEmail()).andExpect(jsonPath("$.relation").value("self"));
    }

    @Test
    void missingOrBlankEmailIs400() throws Exception { // AC8
        User me = user("An");
        mvc.perform(get("/api/v1/users/search").header("Authorization", bearer(me)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.details.fields[0]").value("email"));
        search(me, "   ").andExpect(status().isBadRequest());
        search(me, "a".repeat(255)).andExpect(status().isBadRequest());
    }

    @Test
    void publicProfile() throws Exception { // AC10
        User me = user("An");
        User b = user("Binh");
        b.setBio("xin chao");
        userRepository.save(b);
        mvc.perform(get("/api/v1/users/" + b.getId()).header("Authorization", bearer(me)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.displayName").value("Binh"))
                .andExpect(jsonPath("$.bio").value("xin chao"))
                .andExpect(jsonPath("$.relation").value("none"))
                .andExpect(jsonPath("$.user.email").doesNotExist());
        mvc.perform(get("/api/v1/users/000000000000000000000000").header("Authorization", bearer(me)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/users/not-an-id").header("Authorization", bearer(me)))
                .andExpect(status().isNotFound());
    }

    private void pending(User from, User to) {
        FriendRequest r = new FriendRequest();
        r.setFromUserId(from.getId());
        r.setToUserId(to.getId());
        r.setPairKey(PairKey.of(from.getId(), to.getId()));
        r.setStatus(FriendRequestStatus.PENDING);
        r.setCreatedAt(Instant.now());
        requests.save(r);
    }
}
