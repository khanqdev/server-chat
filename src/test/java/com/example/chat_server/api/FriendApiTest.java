package com.example.chat_server.api;

import com.example.chat_server.model.FriendRequest;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FriendApiTest extends ApiTestBase {

    private MvcResult send(User from, User to) throws Exception {
        return mvc.perform(as(from, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"toUserId\":\"" + to.getId() + "\"}")).andReturn();
    }

    private String sendOk(User from, User to) throws Exception {
        MvcResult result = send(from, to);
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    @Test
    void sendThenAccept() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");

        mvc.perform(as(an, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toUserId\":\"" + binh.getId() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("pending"))
                .andExpect(jsonPath("$.from.id").value(an.getId()))
                .andExpect(jsonPath("$.to.displayName").value("Bình"))
                .andExpect(jsonPath("$.createdAt").isString());
        String id = mvc.perform(as(binh, get(API + "/friend-requests").param("direction", "incoming")))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()))
                .andReturn().getResponse().getContentAsString();
        String requestId = JsonPath.read(id, "$.items[0].id");

        mvc.perform(as(an, get(API + "/friend-requests").param("direction", "outgoing")))
                .andExpect(jsonPath("$.items[0].id").value(requestId));
        mvc.perform(as(binh, get(API + "/users/search").param("email", "an@test.vn")))
                .andExpect(jsonPath("$.relation").value("incoming_request"))
                .andExpect(jsonPath("$.requestId").value(requestId));
        mvc.perform(as(an, get(API + "/users/search").param("email", "binh@test.vn")))
                .andExpect(jsonPath("$.relation").value("outgoing_request"));

        // Chỉ người nhận được đồng ý (B9)
        mvc.perform(as(an, post(API + "/friend-requests/" + requestId + "/accept"))).andExpect(status().isNotFound());
        mvc.perform(as(binh, post(API + "/friend-requests/" + requestId + "/accept")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"));
        mvc.perform(as(binh, post(API + "/friend-requests/" + requestId + "/accept"))).andExpect(status().isNotFound());

        mvc.perform(as(an, get(API + "/friends"))).andExpect(jsonPath("$.items[0].id").value(binh.getId()));
        mvc.perform(as(binh, get(API + "/friends"))).andExpect(jsonPath("$.items[0].id").value(an.getId()));
        mvc.perform(as(an, get(API + "/users/" + binh.getId()))).andExpect(jsonPath("$.relation").value("friend"));
        mvc.perform(as(binh, get(API + "/friend-requests").param("direction", "incoming")))
                .andExpect(jsonPath("$.items", hasSize(0)));

        assertThat(send(an, binh).getResponse().getContentAsString()).contains("ALREADY_FRIENDS");
        assertThat(send(an, binh).getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void sendErrors() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");
        sendOk(an, binh);

        MvcResult again = send(an, binh);
        assertThat(again.getResponse().getStatus()).isEqualTo(409);
        assertThat(again.getResponse().getContentAsString()).contains("REQUEST_EXISTS");

        mvc.perform(as(an, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toUserId\":\"" + an.getId() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("toUserId")));
        mvc.perform(as(an, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("toUserId")));
        mvc.perform(as(an, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toUserId\":\"000000000000000000000000\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(an, get(API + "/friend-requests")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("direction")));
        mvc.perform(as(an, get(API + "/friend-requests").param("direction", "incoming").param("cursor", "!!")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("cursor")));
        mvc.perform(as(an, get(API + "/friends").param("cursor", "abc")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("cursor")));
    }

    @Test
    void sendingBackAutoAccepts() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");
        sendOk(an, binh);

        // Trả về lời mời mới của Bình tới An, status accepted (khớp useSendRequest phía FE)
        mvc.perform(as(binh, post(API + "/friend-requests")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toUserId\":\"" + an.getId() + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("accepted"))
                .andExpect(jsonPath("$.from.id").value(binh.getId()))
                .andExpect(jsonPath("$.to.id").value(an.getId()));

        mvc.perform(as(an, get(API + "/friends"))).andExpect(jsonPath("$.items[0].id").value(binh.getId()));
        mvc.perform(as(an, get(API + "/friend-requests").param("direction", "outgoing")))
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void declineAndWithdrawLetTheSenderTryAgain() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");

        String first = sendOk(an, binh);
        mvc.perform(as(an, post(API + "/friend-requests/" + first + "/decline"))).andExpect(status().isNotFound());
        mvc.perform(as(binh, post(API + "/friend-requests/" + first + "/decline"))).andExpect(status().isNoContent());
        mvc.perform(as(binh, post(API + "/friend-requests/" + first + "/decline"))).andExpect(status().isNotFound());

        String second = sendOk(an, binh);
        mvc.perform(as(binh, delete(API + "/friend-requests/" + second))).andExpect(status().isNotFound());
        mvc.perform(as(an, delete(API + "/friend-requests/" + second))).andExpect(status().isNoContent());
        mvc.perform(as(an, delete(API + "/friend-requests/" + second))).andExpect(status().isNotFound());
        mvc.perform(as(an, delete(API + "/friend-requests/not-an-id"))).andExpect(status().isNotFound());

        mvc.perform(as(binh, get(API + "/friend-requests").param("direction", "incoming")))
                .andExpect(jsonPath("$.items", hasSize(0)));
        sendOk(an, binh);
    }

    @Test
    void unfriendIsIdempotent() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");
        sendOk(an, binh);
        sendOk(binh, an);

        mvc.perform(as(an, delete(API + "/friends/" + binh.getId()))).andExpect(status().isNoContent());
        mvc.perform(as(an, delete(API + "/friends/" + binh.getId()))).andExpect(status().isNoContent());
        mvc.perform(as(binh, get(API + "/friends"))).andExpect(jsonPath("$.items", hasSize(0)));
        sendOk(an, binh);
    }

    @Test
    void thirtyRequestsPerRolling24Hours() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");
        Instant oldest = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MILLIS);
        // Lời mời đã đóng vẫn tính (thu hồi/từ chối không hoàn lại)
        for (int i = 0; i < 30; i++) {
            mongo.insert(new FriendRequest(an.getId(), "00000000000000000000000" + (i % 10), FriendRequest.CANCELLED,
                    oldest.plusSeconds(i)));
        }
        // Ngoài cửa sổ 24 giờ: không tính
        mongo.insert(new FriendRequest(an.getId(), "111111111111111111111111", FriendRequest.CANCELLED,
                Instant.now().minus(Duration.ofHours(25))));

        MvcResult result = send(an, binh);
        assertThat(result.getResponse().getStatus()).isEqualTo(429);
        String body = result.getResponse().getContentAsString();
        assertThat((String) JsonPath.read(body, "$.error.code")).isEqualTo("FRIEND_REQUEST_LIMIT");
        long retryAfter = ((Number) JsonPath.read(body, "$.error.details.retryAfterSec")).longValue();
        assertThat(retryAfter).isBetween(Duration.ofHours(23).toSeconds() - 5, Duration.ofHours(23).toSeconds() + 1);
        assertThat(result.getResponse().getHeader("Retry-After")).isEqualTo(String.valueOf(retryAfter));
    }

    @Test
    void friendsAreSortedByVietnameseNameAndPaged() throws Exception {
        User me = user("Tôi", "me@test.vn");
        List<String> names = List.of("Zoe", "Đạt", "Bình", "anh Ba", "Dũng", "Ánh");
        for (int i = 0; i < names.size(); i++) {
            User friend = user(names.get(i), "f" + i + "@test.vn");
            Friendship friendship = new Friendship();
            friendship.setPairKey(Friendship.pairKey(me.getId(), friend.getId()));
            friendship.setUserIds(List.of(me.getId(), friend.getId()));
            friendship.setCreatedAt(Instant.now());
            mongo.insert(friendship);
        }

        List<String> seen = new ArrayList<>();
        String cursor = null;
        do {
            var request = as(me, get(API + "/friends").param("limit", "4"));
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            seen.addAll(JsonPath.read(body, "$.items[*].displayName"));
            cursor = JsonPath.read(body, "$.nextCursor");
        } while (cursor != null);

        assertThat(seen).containsExactly("Ánh", "anh Ba", "Bình", "Dũng", "Đạt", "Zoe");
    }

    @Test
    void simultaneousCrossRequestsMakeExactlyOneFriendship() throws Exception {
        for (int round = 0; round < 10; round++) {
            cleanDatabase();
            User an = user("An", "an@test.vn");
            User binh = user("Bình", "binh@test.vn");
            CyclicBarrier start = new CyclicBarrier(2);
            CompletableFuture<Integer> a = CompletableFuture.supplyAsync(() -> race(start, an, binh));
            CompletableFuture<Integer> b = CompletableFuture.supplyAsync(() -> race(start, binh, an));

            assertThat(List.of(a.get(), b.get())).containsExactly(201, 201);
            assertThat(mongo.count(new org.springframework.data.mongodb.core.query.Query(), Friendship.class)).isEqualTo(1);
            mvc.perform(as(an, get(API + "/friend-requests").param("direction", "incoming")))
                    .andExpect(jsonPath("$.items", hasSize(0)));
        }
    }

    private int race(CyclicBarrier start, User from, User to) {
        try {
            start.await();
            return send(from, to).getResponse().getStatus();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
