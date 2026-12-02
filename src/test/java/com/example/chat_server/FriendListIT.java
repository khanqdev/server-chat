package com.example.chat_server;

import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.FriendshipRepository;
import com.example.chat_server.service.PairKey;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-05: AC1-10
class FriendListIT extends FriendTestSupport {

    @Autowired FriendshipRepository friendships;

    private void befriend(User a, User b) {
        Friendship f = new Friendship();
        f.setPairKey(PairKey.of(a.getId(), b.getId()));
        f.setUserIds(List.of(a.getId(), b.getId()));
        f.setCreatedAt(Instant.now());
        friendships.save(f);
    }

    private ResultActions friends(User who, String query) throws Exception {
        return mvc.perform(get("/api/v1/friends" + query).header("Authorization", bearer(who)));
    }

    private ResultActions unfriend(User who, String userId) throws Exception {
        return mvc.perform(delete("/api/v1/friends/" + userId).header("Authorization", bearer(who)));
    }

    @Test
    void sortedByVietnameseNameThenId() throws Exception { // AC1, AC2
        User me = user("Me");
        for (String name : new String[]{"Bình", "Ân", "Ba", "An"}) {
            befriend(me, user(name));
        }
        User stranger = user("Xa Lạ"); // không phải bạn thì không xuất hiện
        friends(me, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].displayName").value("An"))
                .andExpect(jsonPath("$.items[1].displayName").value("Ân"))
                .andExpect(jsonPath("$.items[2].displayName").value("Ba"))
                .andExpect(jsonPath("$.items[3].displayName").value("Bình"))
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.nextCursor").doesNotExist())
                .andExpect(jsonPath("$.items[0].email").doesNotExist());

        // cùng tên thì xếp theo id
        User me2 = user("Me2");
        User c1 = user("Chi");
        User c2 = user("Chi");
        befriend(me2, c2);
        befriend(me2, c1);
        String first = c1.getId().compareTo(c2.getId()) < 0 ? c1.getId() : c2.getId();
        friends(me2, "").andExpect(jsonPath("$.items[0].id").value(first));
        friends(stranger, "").andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void pagingHasNoDuplicatesOrGaps() throws Exception { // AC3, AC4
        User me = user("Me");
        for (int i = 0; i < 45; i++) {
            befriend(me, user("Ban " + String.format("%02d", i)));
        }
        Set<String> seen = new HashSet<>();
        List<String> order = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            String body = friends(me, "?limit=20" + (cursor == null ? "" : "&cursor=" + cursor))
                    .andReturn().getResponse().getContentAsString();
            List<String> ids = JsonPath.read(body, "$.items[*].id");
            for (String id : ids) {
                assertTrue(seen.add(id), "duplicate " + id);
                order.add(id);
            }
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null);
        assertEquals(45, seen.size());
        assertEquals(3, pages);

        friends(me, "").andExpect(jsonPath("$.items.length()").value(20)); // mặc định 20
        // Contract v0.3 (B1): limit < 1 về mặc định 20, lớn hơn 100 cắt về 100
        friends(me, "?limit=0").andExpect(jsonPath("$.items.length()").value(20));
        friends(me, "?limit=500").andExpect(jsonPath("$.items.length()").value(45));
        friends(me, "?cursor=***").andExpect(status().isBadRequest());
    }

    @Test
    void unfriendIsSymmetricAndSilent() throws Exception { // AC5, AC6, AC7, AC8, AC10
        User a = user("An");
        User b = user("Binh");
        becomeFriends(a, b);
        Mockito.reset(messaging);
        unfriend(a, b.getId()).andExpect(status().isNoContent());
        friends(a, "").andExpect(jsonPath("$.items.length()").value(0));
        friends(b, "").andExpect(jsonPath("$.items.length()").value(0));
        verifyNoEvents();

        // Contract v0.3 (B2): idempotent, luôn 204
        unfriend(a, b.getId()).andExpect(status().isNoContent()); // không còn là bạn
        unfriend(a, "000000000000000000000000").andExpect(status().isNoContent());
        unfriend(a, "not-an-id").andExpect(status().isNoContent());
        unfriend(a, a.getId()).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/users/" + b.getId()).header("Authorization", bearer(a)))
                .andExpect(jsonPath("$.relation").value("none"));
        send(a, b.getId()).andExpect(status().isCreated()); // kết bạn lại được
    }

    @Test
    void renamedFriendShowsNewName() throws Exception { // AC9
        User a = user("An");
        User b = user("Binh");
        becomeFriends(a, b);
        mvc.perform(patch("/api/v1/users/me").header("Authorization", bearer(b))
                .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Binh Moi\"}"))
                .andExpect(status().isOk());
        friends(a, "").andExpect(jsonPath("$.items[0].displayName").value("Binh Moi"));
    }
}
