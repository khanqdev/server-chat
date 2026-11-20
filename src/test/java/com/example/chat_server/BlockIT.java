package com.example.chat_server;

import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.BlockRepository;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-06: AC1, AC2, AC3, AC8, AC10, AC12, AC13, AC16, AC17 (AC15 chưa áp dụng: chưa có chat 1-1)
class BlockIT extends BlockTestSupport {

    @Autowired BlockRepository blocks;
    @Autowired FriendshipRepository friendships;
    @Autowired FriendRequestRepository requests;

    @Test
    void blockStrangerStoresOneWayBlock() throws Exception { // AC1
        User a = user("An");
        User b = user("Binh");
        block(a, b.getId()).andExpect(status().isNoContent());
        assertTrue(blocks.existsByBlockerIdAndBlockedId(a.getId(), b.getId()));
        assertEquals(1, blocks.count());
    }

    @Test
    void blockRemovesFriendship() throws Exception { // AC2
        User a = user("An");
        User b = user("Binh");
        becomeFriends(a, b);
        block(a, b.getId()).andExpect(status().isNoContent());
        assertEquals(0, friendships.count());
        friends(a).andExpect(jsonPath("$.items").isEmpty());
        friends(b).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void blockCancelsPendingRequestsInBothDirections() throws Exception { // AC3
        User a = user("An");
        User b = user("Binh");
        User c = user("Chi");
        sendOk(a, b); // a -> b
        sendOk(c, a); // c -> a
        block(a, b.getId()).andExpect(status().isNoContent());
        block(a, c.getId()).andExpect(status().isNoContent());
        assertEquals(2, requests.findAll().stream().filter(r -> r.getStatus() == FriendRequestStatus.CANCELLED).count());
        for (User u : List.of(a, b, c)) {
            list(u, "direction=incoming").andExpect(jsonPath("$.items").isEmpty());
            list(u, "direction=outgoing").andExpect(jsonPath("$.items").isEmpty());
        }
    }

    @Test
    void blockSendsNoRealtimeEvent() throws Exception { // AC8
        User a = user("An");
        User b = user("Binh");
        becomeFriends(a, b);
        Mockito.reset(messaging);
        block(a, b.getId()).andExpect(status().isNoContent());
        unblock(a, b.getId()).andExpect(status().isNoContent());
        verifyNoEvents();
    }

    @Test
    void unblockDoesNotRestoreFriendship() throws Exception { // AC10
        User a = user("An");
        User b = user("Binh");
        becomeFriends(a, b);
        block(a, b.getId());
        unblock(a, b.getId()).andExpect(status().isNoContent());
        assertEquals(0, blocks.count());
        assertEquals(0, friendships.count());
        profile(a, b.getId()).andExpect(status().isOk()).andExpect(jsonPath("$.relation").value("none"));
    }

    @Test
    void blockAndUnblockAreIdempotent() throws Exception { // AC12
        User a = user("An");
        User b = user("Binh");
        unblock(a, b.getId()).andExpect(status().isNoContent());
        block(a, b.getId()).andExpect(status().isNoContent());
        block(a, b.getId()).andExpect(status().isNoContent());
        assertEquals(1, blocks.count());
        unblock(a, b.getId()).andExpect(status().isNoContent());
        unblock(a, b.getId()).andExpect(status().isNoContent());
        assertEquals(0, blocks.count());
    }

    @Test
    void invalidTargets() throws Exception { // AC13
        User a = user("An");
        block(a, a.getId()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        block(a, "000000000000000000000000").andExpect(status().isNotFound());
        block(a, "not-an-id").andExpect(status().isNotFound());
        unblock(a, "not-an-id").andExpect(status().isNotFound());
        unblock(a, a.getId()).andExpect(status().isNoContent());
        assertEquals(0, blocks.count());
    }

    @Test
    void concurrentBlocksCreateOneDocument() throws Exception { // AC16
        User a = user("An");
        User b = user("Binh");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            tasks.add(() -> block(a, b.getId()).andReturn().getResponse().getStatus());
        }
        for (Future<Integer> f : pool.invokeAll(tasks)) {
            assertEquals(204, f.get());
        }
        pool.shutdown();
        assertEquals(1, blocks.count());
    }

    @Test
    void requiresToken() throws Exception { // AC17
        User b = user("Binh");
        mvc.perform(put("/api/v1/blocks/" + b.getId())).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/v1/blocks/" + b.getId())).andExpect(status().isUnauthorized());
    }
}
