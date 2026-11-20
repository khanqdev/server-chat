package com.example.chat_server;

import com.example.chat_server.model.User;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-06: AC6, AC11 và các ca biên của lời mời kết bạn khi có chặn
class BlockFriendRequestIT extends BlockTestSupport {

    @Autowired FriendRequestRepository requests;
    @Autowired FriendshipRepository friendships;

    @Test
    void blockedUserGets404AndNothingIsCreated() throws Exception { // AC6
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        Mockito.reset(messaging);
        send(b, a.getId()).andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
        assertEquals(0, requests.count());
        verifyNoEvents();
    }

    @Test
    void blockerGets409UserBlocked() throws Exception {
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        send(a, b.getId()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("USER_BLOCKED"));
        assertEquals(0, requests.count());
    }

    @Test
    void mutualBlockGives409() throws Exception {
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        block(b, a.getId());
        send(a, b.getId()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("USER_BLOCKED"));
        send(b, a.getId()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("USER_BLOCKED"));
    }

    @Test
    void afterUnblockRequestWorks() throws Exception { // AC11
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId());
        unblock(a, b.getId());
        send(b, a.getId()).andExpect(status().isCreated());
    }

    @Test
    void requestCancelledByBlockCannotBeAcceptedOrDeclined() throws Exception {
        User a = user("An");
        User b = user("Binh");
        String id = sendOk(a, b);
        block(a, b.getId());
        unblock(a, b.getId());
        act("accept", b, id).andExpect(status().isNotFound());
        act("decline", b, id).andExpect(status().isNotFound());
        assertEquals(0, friendships.count());
    }

    @Test
    void cancelledRequestStillCountsOnceTowardDailyLimit() throws Exception {
        User a = user("An");
        User b = user("Binh");
        sendOk(a, b);
        block(a, b.getId()); // chặn không tạo thêm lời mời nào
        assertEquals(1, requests.count());
    }
}
