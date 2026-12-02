package com.example.chat_server.api;

import com.example.chat_server.model.User;
import com.example.chat_server.security.JwtTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UserApiTest extends ApiTestBase {

    @Test
    void meRequiresAValidToken() throws Exception {
        User an = user("An Nguyễn", "an@test.vn");

        mvc.perform(get(API + "/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
        mvc.perform(get(API + "/users/me").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        String expired = new JwtTokenProvider(jwtSecret, -1000).generateToken(an.getId());
        mvc.perform(get(API + "/users/me").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_EXPIRED"));

        mvc.perform(as(an, get(API + "/users/me")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(an.getId()))
                .andExpect(jsonPath("$.displayName").value("An Nguyễn"))
                .andExpect(jsonPath("$.bio").value(nullValue()));
    }

    @Test
    void patchMeTrimsAndStoresBlankBioAsNull() throws Exception {
        User an = user("An", "an@test.vn");

        mvc.perform(as(an, patch(API + "/users/me")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"  An Mới  \",\"bio\":\"  Xin chào\\n  \",\"avatarFileId\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("An Mới"))
                .andExpect(jsonPath("$.bio").value("Xin chào"));

        // Chỉ gửi bio: displayName giữ nguyên
        mvc.perform(as(an, patch(API + "/users/me")).contentType(MediaType.APPLICATION_JSON).content("{\"bio\":\"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("An Mới"))
                .andExpect(jsonPath("$.bio").value(nullValue()));

        mvc.perform(as(an, patch(API + "/users/me")).contentType(MediaType.APPLICATION_JSON).content("{\"bio\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").value(nullValue()));
    }

    @Test
    void patchMeReportsEveryInvalidField() throws Exception {
        User an = user("An", "an@test.vn");
        String longBio = "a".repeat(161);

        mvc.perform(as(an, patch(API + "/users/me")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\" A \",\"bio\":\"" + longBio + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.details.fields", containsInAnyOrder("displayName", "bio")));

        mvc.perform(as(an, patch(API + "/users/me")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":null,\"bio\":\"" + "b".repeat(160) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("displayName")));

        mvc.perform(as(an, get(API + "/users/me"))).andExpect(jsonPath("$.displayName").value("An"));
    }

    @Test
    void searchByExactEmail() throws Exception {
        User an = user("An", "an@test.vn");
        User binh = user("Bình", "binh@test.vn");

        mvc.perform(as(an, get(API + "/users/search").param("email", "  BINH@Test.vn ")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(binh.getId()))
                .andExpect(jsonPath("$.user.displayName").value("Bình"))
                .andExpect(jsonPath("$.user.avatarUrl").value(nullValue()))
                .andExpect(jsonPath("$.relation").value("none"))
                .andExpect(jsonPath("$.requestId").value(nullValue()));

        mvc.perform(as(an, get(API + "/users/search").param("email", "an@test.vn")))
                .andExpect(jsonPath("$.relation").value("self"));

        mvc.perform(as(an, get(API + "/users/search").param("email", "nobody@test.vn")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));

        // Không khớp một phần
        mvc.perform(as(an, get(API + "/users/search").param("email", "binh@test")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("email")));
        mvc.perform(as(an, get(API + "/users/search")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.fields", contains("email")));

        mvc.perform(as(an, get(API + "/users/" + binh.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.relation").value("none"));
        mvc.perform(as(an, get(API + "/users/000000000000000000000000"))).andExpect(status().isNotFound());
        mvc.perform(as(an, get(API + "/users/bad-id"))).andExpect(status().isNotFound());
    }
}
