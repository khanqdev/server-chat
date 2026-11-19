package com.example.chat_server.controller;

import com.example.chat_server.dto.MeResponse;
import com.example.chat_server.dto.UserRelationResponse;
import com.example.chat_server.service.UserService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("${app.api.prefix}/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/me")
    public MeResponse me(Authentication auth) {
        return MeResponse.from(userService.requireCurrent(auth.getName()));
    }

    @GetMapping("/search")
    public UserRelationResponse search(Authentication auth, @RequestParam(required = false) String email) {
        return userService.searchByEmail(auth.getName(), email);
    }

    @GetMapping("/{userId}")
    public UserRelationResponse profile(Authentication auth, @PathVariable String userId) {
        return userService.publicProfile(auth.getName(), userId);
    }

    // Đọc body dạng Map để phân biệt "không gửi" với null
    @PatchMapping("/me")
    public MeResponse updateMe(Authentication auth, @RequestBody Map<String, Object> body) {
        return userService.updateProfile(auth.getName(), body);
    }
}
