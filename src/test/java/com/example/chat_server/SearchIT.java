package com.example.chat_server;

import com.example.chat_server.model.User;
import org.junit.jupiter.api.Test;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SearchIT extends GroupChatTestSupport {

    private org.springframework.test.web.servlet.ResultActions query(User who, String q) throws Exception {
        return call(who, get("/api/v1/search").param("q", q), null);
    }

    @Test
    void findsOwnFriendsAndGroupsIgnoringDiacritics() throws Exception {
        User an = user("An");
        User duc = friendOf(an, "Nguyễn Đức");
        User binh = friendOf(an, "Bình");
        user("Đức người lạ");
        createGroup(an, "Đội Đá Bóng", duc, binh).andExpect(status().isCreated());
        createGroup(an, "", duc, binh).andExpect(status().isCreated());

        query(an, "duc").andExpect(jsonPath("$.friends[*].displayName", contains("Nguyễn Đức")))
                // Nhóm không tên khớp theo tên ghép từ thành viên
                .andExpect(jsonPath("$.groups[*].name", contains(containsString("Nguyễn Đức"))));
        query(an, "DA BONG").andExpect(jsonPath("$.friends", empty()))
                .andExpect(jsonPath("$.groups[*].name", contains("Đội Đá Bóng")));
        query(an, "đội").andExpect(jsonPath("$.groups", hasSize(1)));
        // Người ngoài không thấy nhóm
        query(user("X"), "bong").andExpect(jsonPath("$.groups", empty()));

        query(an, " ").andExpect(status().isBadRequest());
        query(an, "a".repeat(51)).andExpect(status().isBadRequest());
        call(an, get("/api/v1/search"), null).andExpect(status().isBadRequest());
        // Chưa cấu hình VAPID
        call(an, get("/api/v1/push/vapid-public-key"), null).andExpect(status().isServiceUnavailable());
    }
}
