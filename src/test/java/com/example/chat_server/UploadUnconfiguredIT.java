package com.example.chat_server;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = "app.s3.endpoint=")
class UploadUnconfiguredIT extends IntegrationTestBase {

    @Test
    void uploadsAnswer503() throws Exception {
        mvc.perform(post("/api/v1/uploads").header("Authorization", bearer(user("A")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fileName\":\"a.txt\",\"mimeType\":\"text/plain\",\"size\":1,\"purpose\":\"attachment\"}"))
                .andExpect(status().isServiceUnavailable());
    }
}
