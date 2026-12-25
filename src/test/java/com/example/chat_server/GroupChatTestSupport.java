package com.example.chat_server;

import com.example.chat_server.dto.RealtimeEvent;
import com.example.chat_server.model.Friendship;
import com.example.chat_server.model.User;
import com.example.chat_server.service.PairKey;
import com.jayway.jsonpath.JsonPath;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

// Hàm dùng chung cho test nhóm và thao tác trên tin nhắn
abstract class GroupChatTestSupport extends BlockTestSupport {

    protected static final String API = "/api/v1/conversations";

    protected ResultActions call(User who, MockHttpServletRequestBuilder request, String json) throws Exception {
        request.header("Authorization", bearer(who));
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(request);
    }

    // Ghi thẳng quan hệ bạn bè, không qua lời mời (tránh giới hạn 30 lời mời)
    protected User friendOf(User owner, String name) {
        User u = user(name);
        Friendship f = new Friendship();
        f.setPairKey(PairKey.of(owner.getId(), u.getId()));
        f.setUserIds(List.of(owner.getId(), u.getId()));
        mongo.insert(f);
        return u;
    }

    protected static String ids(User... users) {
        return Arrays.stream(users).map(u -> "\"" + u.getId() + "\"").collect(Collectors.joining(",", "[", "]"));
    }

    protected ResultActions createGroup(User owner, String name, User... members) throws Exception {
        return call(owner, post(API + "/group"),
                "{\"name\":\"" + name + "\",\"memberIds\":" + ids(members) + "}");
    }

    protected String groupOk(User owner, User... members) throws Exception {
        return read(createGroup(owner, "Nhom", members), "$.id");
    }

    protected ResultActions add(User who, String conversationId, User... users) throws Exception {
        return call(who, post(API + "/" + conversationId + "/members"), "{\"userIds\":" + ids(users) + "}");
    }

    protected ResultActions remove(User who, String conversationId, User target) throws Exception {
        return call(who, delete(API + "/" + conversationId + "/members/" + target.getId()), null);
    }

    protected ResultActions say(User who, String conversationId, String content, String replyToId) throws Exception {
        return call(who, post(API + "/" + conversationId + "/messages"), "{\"clientMsgId\":\"" + UUID.randomUUID()
                + "\",\"content\":\"" + content + "\""
                + (replyToId == null ? "" : ",\"replyToId\":\"" + replyToId + "\"") + "}");
    }

    protected String sayOk(User who, String conversationId, String content) throws Exception {
        return read(say(who, conversationId, content, null), "$.id");
    }

    protected ResultActions fetch(User who, String path) throws Exception {
        return call(who, get(API + path), null);
    }

    protected static <T> T read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), path);
    }

    // Dữ liệu các sự kiện một loại mà người này đã nhận
    protected List<Object> events(User recipient, String type) {
        return Mockito.mockingDetails(messaging).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("convertAndSendToUser"))
                .filter(i -> recipient.getUsername().equals(i.getArgument(0)))
                .map(i -> (Object) i.getArgument(2))
                .filter(o -> o instanceof RealtimeEvent e && e.type().equals(type))
                .map(o -> ((RealtimeEvent) o).data())
                .toList();
    }
}
