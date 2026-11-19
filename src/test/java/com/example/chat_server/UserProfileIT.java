package com.example.chat_server;

import com.example.chat_server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// M2-01: AC1-5, AC8-10 (AC6/AC7 upload chuyển sang M5, ở đây chỉ kiểm tra UPLOAD_NOT_FOUND)
class UserProfileIT extends IntegrationTestBase {

    private ResultActions patchMe(User u, String json) throws Exception {
        return mvc.perform(patch("/api/v1/users/me").header("Authorization", bearer(u))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void getMe() throws Exception { // AC1
        User u = user("An Nguyen");
        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("An Nguyen"))
                .andExpect(jsonPath("$.email").value(u.getEmail()));
    }

    @Test
    void updateDisplayNameAndBio() throws Exception { // AC2, AC5
        User u = user("An Nguyen");
        patchMe(u, "{\"displayName\":\"  Binh Tran \",\"bio\":\" hello \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Binh Tran"))
                .andExpect(jsonPath("$.bio").value("hello"));
        assertEquals("Binh Tran", userRepository.findById(u.getId()).orElseThrow().getFullName());
        patchMe(u, "{\"bio\":\"\"}").andExpect(status().isOk()).andExpect(jsonPath("$.bio").doesNotExist());
        patchMe(u, "{}").andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Binh Tran"));
    }

    @Test
    void invalidDisplayNameRejected() throws Exception { // AC3, AC4
        User u = user("An Nguyen");
        for (String bad : new String[]{"\"A\"", "\"" + "x".repeat(51) + "\"", "\"   \"", "\"\"", "null"}) {
            patchMe(u, "{\"displayName\":" + bad + "}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.error.details.fields[0]").value("displayName"));
        }
        assertEquals("An Nguyen", userRepository.findById(u.getId()).orElseThrow().getFullName());
        patchMe(u, "{\"bio\":\"" + "x".repeat(201) + "\"}").andExpect(status().isBadRequest());
    }

    @Test
    void avatar() throws Exception { // AC6/AC7 (S4), AC8
        User u = user("An Nguyen");
        patchMe(u, "{\"avatarFileId\":\"abc\"}").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("UPLOAD_NOT_FOUND"));
        patchMe(u, "{\"avatarFileId\":null}").andExpect(status().isOk()).andExpect(jsonPath("$.avatarUrl").doesNotExist());
    }

    @Test
    void otherUserSeesNewName() throws Exception { // AC9
        User a = user("An Nguyen");
        User b = user("Binh");
        patchMe(a, "{\"displayName\":\"An Moi\"}").andExpect(status().isOk());
        assertEquals("An Moi", userRepository.findById(a.getId()).orElseThrow().getFullName());
        assertNull(userRepository.findById(b.getId()).orElseThrow().getBio());
    }

    @Test
    void forbiddenFieldsRejectedAndNothingApplied() throws Exception { // AC10
        User u = user("An Nguyen");
        for (String key : new String[]{"email", "id", "settings"}) {
            patchMe(u, "{\"displayName\":\"Doi Ten\",\"" + key + "\":\"x\"}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.error.details.fields[0]").value(key));
        }
        User fresh = userRepository.findById(u.getId()).orElseThrow();
        assertEquals("An Nguyen", fresh.getFullName());
        assertEquals(u.getEmail(), fresh.getEmail());
    }
}
