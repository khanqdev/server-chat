package com.example.chat_server;

import com.example.chat_server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-06: AC4, AC5, AC11, AC18
class BlockVisibilityIT extends BlockTestSupport {

    private String body(ResultActions r) throws Exception {
        var res = r.andReturn().getResponse();
        return res.getStatus() + "|" + res.getContentAsString();
    }

    @Test
    void blockerIsHiddenFromSearchLikeAnUnknownUser() throws Exception { // AC4
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        String hidden = body(search(b, a.getEmail()));
        String unknown = body(search(b, "nobody@example.com"));
        assertEquals(unknown, hidden);
        search(b, a.getEmail()).andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void blockerIsHiddenFromProfile() throws Exception { // AC5
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        assertEquals(body(profile(b, "000000000000000000000000")), body(profile(b, a.getId())));
        profile(b, a.getId()).andExpect(status().isNotFound());
    }

    @Test
    void blockerSeesBlockedRelationAndBlockedUserSeesNothingOdd() throws Exception { // AC18
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        search(a, b.getEmail()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("blocked"));
        profile(a, b.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("blocked"));

        User c = user("Chi");
        User d = user("Dung");
        block(d, c.getId());
        block(c, d.getId());
        // chặn hai chiều: mỗi bên đều thấy "blocked"
        search(c, d.getEmail()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("blocked"));
        search(d, c.getEmail()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("blocked"));
    }

    @Test
    void blockedUserStillFindsBlockerOnlyWhenNoBlockAgainstThem() throws Exception { // AC18
        User a = user("An");
        User b = user("Binh");
        block(b, a.getId()); // b chặn a: a không thấy b, nhưng b vẫn thấy a với relation blocked
        search(a, b.getEmail()).andExpect(status().isNotFound());
        search(b, a.getEmail()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("blocked"));
    }

    @Test
    void unblockMakesBothVisibleAgain() throws Exception { // AC11
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        unblock(a, b.getId());
        search(b, a.getEmail()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("none"));
        profile(a, b.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("none"));
    }
}
