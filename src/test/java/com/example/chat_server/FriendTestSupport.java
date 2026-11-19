package com.example.chat_server;

import com.example.chat_server.dto.RealtimeEvent;
import com.example.chat_server.model.User;
import com.jayway.jsonpath.JsonPath;
import org.mockito.ArgumentMatchers;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

// Hàm dùng chung cho các test kết bạn
abstract class FriendTestSupport extends IntegrationTestBase {

    protected ResultActions send(User from, String toUserId) throws Exception {
        return mvc.perform(post("/api/v1/friend-requests").header("Authorization", bearer(from))
                .contentType(MediaType.APPLICATION_JSON).content("{\"toUserId\":\"" + toUserId + "\"}"));
    }

    protected String sendOk(User from, User to) throws Exception {
        String body = send(from, to.getId()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    // verb: accept | decline | withdraw
    protected ResultActions act(String verb, User who, String requestId) throws Exception {
        String url = "/api/v1/friend-requests/" + requestId;
        return switch (verb) {
            case "accept" -> mvc.perform(post(url + "/accept").header("Authorization", bearer(who)));
            case "decline" -> mvc.perform(post(url + "/decline").header("Authorization", bearer(who)));
            default -> mvc.perform(delete(url).header("Authorization", bearer(who)));
        };
    }

    protected ResultActions list(User who, String query) throws Exception {
        return mvc.perform(get("/api/v1/friend-requests?" + query).header("Authorization", bearer(who)));
    }

    protected void becomeFriends(User a, User b) throws Exception {
        act("accept", b, sendOk(a, b));
    }

    protected void verifyEvent(User recipient, String type, int times) {
        verify(messaging, times(times)).convertAndSendToUser(eq(recipient.getUsername()), eq("/queue/events"),
                ArgumentMatchers.argThat(o -> o instanceof RealtimeEvent e && e.type().equals(type)));
    }

    protected void verifyNoEvents() {
        verify(messaging, never()).convertAndSendToUser(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any());
    }
}
