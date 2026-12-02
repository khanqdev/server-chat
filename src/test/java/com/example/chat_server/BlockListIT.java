package com.example.chat_server;

import com.example.chat_server.model.Block;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.BlockRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-06: AC14
class BlockListIT extends BlockTestSupport {

    @Autowired BlockRepository blockRepo;

    private void blockAt(User blocker, User target, long millis) {
        Block b = new Block();
        b.setBlockerId(blocker.getId());
        b.setBlockedId(target.getId());
        b.setCreatedAt(Instant.ofEpochMilli(millis));
        blockRepo.save(b);
    }

    @Test
    void listsOnlyMyBlocksNewestFirstWithoutEmail() throws Exception {
        User a = user("An");
        User b = user("Binh");
        User c = user("Chi");
        blockAt(a, b, 1000);
        blockAt(a, c, 2000);
        blocks(a, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(c.getId()))
                .andExpect(jsonPath("$.items[1].id").value(b.getId()))
                .andExpect(jsonPath("$.items[0].displayName").value("Chi"))
                .andExpect(jsonPath("$.items[0].email").doesNotExist())
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
        // người bị chặn không thấy mình trong danh sách của họ
        blocks(b, "").andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void pagesThroughFortyFiveWithoutDuplicateOrGap() throws Exception {
        User a = user("An");
        Set<String> expected = new HashSet<>();
        for (int i = 0; i < 45; i++) {
            User t = user("T" + i);
            expected.add(t.getId());
            blockAt(a, t, 1000 + (i / 3)); // cố ý trùng thời điểm để thử khóa phụ id
        }
        Set<String> seen = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            String body = blocks(a, "?limit=20" + (cursor == null ? "" : "&cursor=" + cursor))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            List<String> ids = JsonPath.read(body, "$.items[*].id");
            for (String id : ids) {
                assertEquals(true, seen.add(id), "duplicate " + id);
            }
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null);
        assertEquals(3, pages);
        assertEquals(expected, seen);
    }

    @Test
    void badLimitOrCursorIs400() throws Exception {
        User a = user("An");
        // Contract v0.3: limit sai được đưa về mặc định 20 / cắt về 100, không báo lỗi
        blocks(a, "?limit=0").andExpect(status().isOk());
        blocks(a, "?limit=500").andExpect(status().isOk());
        blocks(a, "?cursor=!!!").andExpect(status().isBadRequest());
        blocks(a, "?cursor=" + new com.example.chat_server.service.PageCursor("abc", "x").encode())
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletedUserIsSkipped() throws Exception {
        User a = user("An");
        User b = user("Binh");
        User c = user("Chi");
        blockAt(a, b, 1000);
        blockAt(a, c, 2000);
        userRepository.deleteById(c.getId());
        blocks(a, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(b.getId()));
    }
}
