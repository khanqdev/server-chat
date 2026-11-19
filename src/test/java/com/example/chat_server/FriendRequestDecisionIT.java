package com.example.chat_server;

import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.model.User;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-04: AC1-9 (AC7 "thấy trong danh sách bạn" được kiểm tra ở FriendListIT)
class FriendRequestDecisionIT extends FriendTestSupport {

    @Autowired FriendRequestRepository requests;
    @Autowired FriendshipRepository friendships;

    @Test
    void acceptCreatesFriendshipAndNotifiesSender() throws Exception { // AC1, AC2
        User a = user("An");
        User b = user("Binh");
        String id = sendOk(a, b);
        act("accept", b, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("accepted"));
        assertEquals(1, friendships.count());
        verifyEvent(a, "friend.accepted", 1);
        verifyEvent(b, "friend.accepted", 0);
    }

    @Test
    void declineHasNoFriendshipAndNoEvent() throws Exception { // AC3, AC4, AC9
        User a = user("An");
        User b = user("Binh");
        String id = sendOk(a, b);
        Mockito.reset(messaging);
        act("decline", b, id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("declined"));
        assertEquals(0, friendships.count());
        verifyNoEvents();
        send(a, b.getId()).andExpect(status().isCreated()); // gửi lại được
    }

    @Test
    void wrongPartyOrProcessedGets404() throws Exception { // AC5, AC6
        User a = user("An");
        User b = user("Binh");
        User x = user("Xa");
        String id = sendOk(a, b);
        act("accept", a, id).andExpect(status().isNotFound());
        act("accept", x, id).andExpect(status().isNotFound());
        act("decline", a, id).andExpect(status().isNotFound());
        assertEquals(FriendRequestStatus.PENDING, requests.findById(id).orElseThrow().getStatus());
        act("accept", b, "000000000000000000000000").andExpect(status().isNotFound());

        act("withdraw", a, id).andExpect(status().isNoContent());
        act("accept", b, id).andExpect(status().isNotFound());
        assertEquals(0, friendships.count());
        String id2 = sendOk(a, b);
        act("accept", b, id2).andExpect(status().isOk());
        act("accept", b, id2).andExpect(status().isNotFound());
        act("decline", b, id2).andExpect(status().isNotFound());
    }

    @Test
    void concurrentDoubleAcceptWinsOnce() throws Exception { // AC8
        User a = user("An");
        User b = user("Binh");
        String id = sendOk(a, b);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> act("accept", b, id).andReturn().getResponse().getStatus());
        }
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : pool.invokeAll(tasks)) {
            codes.add(f.get());
        }
        pool.shutdown();
        assertEquals(1, codes.stream().filter(c -> c == 200).count(), codes.toString());
        assertEquals(1, friendships.count());
        verifyEvent(a, "friend.accepted", 1);
    }
}
