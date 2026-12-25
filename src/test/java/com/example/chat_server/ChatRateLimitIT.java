package com.example.chat_server;

import com.example.chat_server.model.User;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Filter theo IP bỏ qua localhost nên chỉ còn giới hạn gửi tin theo người
@TestPropertySource(properties = {"app.rate-limit.enabled=true", "app.rate-limit.skip-localhost=true"})
class ChatRateLimitIT extends IntegrationTestBase {

    @Test
    void twentyFirstMessageIsBlockedForThirtySecondsButResendStillWorks() throws Exception {
        User an = user("An");
        User binh = user("Binh");
        String body = mvc.perform(post("/api/v1/conversations/direct").header("Authorization", bearer(an))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + binh.getId() + "\"}"))
                .andReturn().getResponse().getContentAsString();
        String url = "/api/v1/conversations/" + JsonPath.<String>read(body, "$.id") + "/messages";
        String first = UUID.randomUUID().toString();

        for (int i = 0; i <= 20; i++) {
            var result = mvc.perform(post(url).header("Authorization", bearer(an)).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"clientMsgId\":\"" + (i == 0 ? first : UUID.randomUUID()) + "\",\"content\":\"x\"}"));
            if (i < 20) {
                result.andExpect(status().isCreated());
            } else {
                result.andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"))
                        .andExpect(jsonPath("$.error.details.retryAfterSec").value(30))
                        .andExpect(header().string("Retry-After", "30"));
            }
        }
        mvc.perform(post(url).header("Authorization", bearer(an)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientMsgId\":\"" + first + "\",\"content\":\"x\"}")).andExpect(status().isOk());
    }
}
