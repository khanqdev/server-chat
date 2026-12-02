package com.example.chat_server;

import com.example.chat_server.dto.FriendRequestDto;
import com.example.chat_server.dto.RealtimeEvent;
import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.FriendRequestStatus;
import com.example.chat_server.model.User;
import com.example.chat_server.repository.FriendRequestRepository;
import com.example.chat_server.repository.FriendshipRepository;
import com.example.chat_server.service.PairKey;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-03: AC1-13
class FriendRequestIT extends FriendTestSupport {

    @Autowired FriendRequestRepository requests;
    @Autowired FriendshipRepository friendships;

    @Test
    void sendCreatesPendingAndNotifiesRecipient() throws Exception { // AC1, AC13
        User a = user("An");
        User b = user("Binh");
        send(a, b.getId()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("pending"))
                .andExpect(jsonPath("$.from.id").value(a.getId()))
                .andExpect(jsonPath("$.to.id").value(b.getId()))
                .andExpect(jsonPath("$.from.email").doesNotExist());
        verifyEvent(b, "friend.requested", 1);
        verify(messaging).convertAndSendToUser(eq(b.getUsername()), eq("/queue/events"),
                ArgumentMatchers.argThat(o -> o instanceof RealtimeEvent e
                        && e.data() instanceof FriendRequestDto d && d.from().id().equals(a.getId())));
    }

    @Test
    void duplicateAndAlreadyFriends() throws Exception { // AC2, AC3
        User a = user("An");
        User b = user("Binh");
        User c = user("Chi");
        sendOk(a, b);
        send(a, b.getId()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("REQUEST_EXISTS"));
        becomeFriends(a, c);
        send(a, c.getId()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("ALREADY_FRIENDS"));
        send(c, a.getId()).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("ALREADY_FRIENDS"));
    }

    @Test
    void reverseRequestAutoAccepts() throws Exception { // AC4
        User a = user("An");
        User b = user("Binh");
        sendOk(a, b);
        // Contract v0.3 (B4): 201, trả lời mời mới của B tới A với status accepted
        send(b, a.getId()).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.from.id").value(b.getId())).andExpect(jsonPath("$.to.id").value(a.getId()));
        assertTrue(friendships.existsByPairKey(PairKey.of(a.getId(), b.getId())));
        assertTrue(requests.findByPairKeyAndStatus(PairKey.of(a.getId(), b.getId()), FriendRequestStatus.PENDING).isEmpty());
        verifyEvent(a, "friend.accepted", 1);
    }

    @Test
    void invalidTargets() throws Exception { // AC5, AC6
        User a = user("An");
        send(a, a.getId()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.details.fields[0]").value("toUserId"));
        send(a, "000000000000000000000000").andExpect(status().isNotFound());
        send(a, "not-an-id").andExpect(status().isBadRequest());
        verifyNoEvents();
    }

    @Test
    void dailyLimit() throws Exception { // AC7
        User a = user("An");
        for (int i = 0; i < 29; i++) {
            FriendRequest r = new FriendRequest();
            r.setFromUserId(a.getId());
            r.setToUserId(user("U" + i).getId());
            r.setPairKey("seed" + i);
            r.setStatus(FriendRequestStatus.CANCELLED);
            r.setCreatedAt(Instant.now());
            requests.save(r);
        }
        // Ngoài cửa sổ 24 giờ trượt: không tính (contract v0.3, B5)
        FriendRequest old = new FriendRequest();
        old.setFromUserId(a.getId());
        old.setToUserId(user("Old").getId());
        old.setPairKey("seed-old");
        old.setStatus(FriendRequestStatus.CANCELLED);
        old.setCreatedAt(Instant.now().minus(java.time.Duration.ofHours(25)));
        requests.save(old);

        send(a, user("B30").getId()).andExpect(status().isCreated());
        send(a, user("B31").getId()).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("FRIEND_REQUEST_LIMIT"))
                .andExpect(jsonPath("$.error.details.retryAfterSec").value(org.hamcrest.Matchers.greaterThan(86_000)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .exists("Retry-After"));
    }

    @Test
    void withdraw() throws Exception { // AC8, AC9, AC10
        User a = user("An");
        User b = user("Binh");
        User x = user("Xa");
        String id = sendOk(a, b);
        act("withdraw", x, id).andExpect(status().isNotFound());
        act("withdraw", b, id).andExpect(status().isNotFound());
        assertEquals(FriendRequestStatus.PENDING, requests.findById(id).orElseThrow().getStatus());
        act("withdraw", a, id).andExpect(status().isNoContent());
        assertEquals(FriendRequestStatus.CANCELLED, requests.findById(id).orElseThrow().getStatus());
        act("withdraw", a, id).andExpect(status().isNotFound());
        send(a, b.getId()).andExpect(status().isCreated()); // gửi lại sau khi rút được
    }

    @Test
    void concurrentSendCreatesOnePending() throws Exception { // AC11
        User a = user("An");
        User b = user("Binh");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<Integer>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> send(a, b.getId()).andReturn().getResponse().getStatus());
        }
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> f : pool.invokeAll(tasks)) {
            codes.add(f.get());
        }
        pool.shutdown();
        assertEquals(1, codes.stream().filter(c -> c == 201).count(), codes.toString());
        assertEquals(3, codes.stream().filter(c -> c == 409).count(), codes.toString());
        assertEquals(1, requests.count());
    }

    @Test
    void listByDirectionNewestFirstWithCursor() throws Exception { // AC12
        User me = user("Me");
        List<User> others = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            others.add(user("O" + i));
            sendOk(others.get(i), me);
            Thread.sleep(5);
        }
        User target = user("T");
        sendOk(me, target);

        MvcResult page1 = list(me, "direction=incoming&limit=2").andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].from.id").value(others.get(2).getId()))
                .andExpect(jsonPath("$.items[1].from.id").value(others.get(1).getId())).andReturn();
        String next = JsonPath.read(page1.getResponse().getContentAsString(), "$.nextCursor");
        list(me, "direction=incoming&limit=2&cursor=" + next).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].from.id").value(others.get(0).getId()))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
        list(me, "direction=outgoing").andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].to.id").value(target.getId()));
        list(me, "direction=sideways").andExpect(status().isBadRequest());
        list(me, "").andExpect(status().isBadRequest());
        list(me, "direction=incoming&limit=0").andExpect(status().isOk()); // về mặc định 20 (B3)
        list(me, "direction=incoming&cursor=***").andExpect(status().isBadRequest());
    }
}
