package com.example.chat_server.controller;

import com.example.chat_server.dto.MeResponse;
import com.example.chat_server.dto.UserLookupResponse;
import com.example.chat_server.service.UserService;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

// Hồ sơ và tìm người dùng (contract mục 2.2); Principal.getName() là user id lấy từ JWT
@RestController
@RequestMapping("${app.api.prefix}/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping("/me")
    public MeResponse me(Principal principal) {
        return userService.me(principal.getName());
    }

    // Body partial; đọc dạng Map để phân biệt "không gửi" với null
    @PatchMapping("/me")
    public MeResponse updateMe(Principal principal, @RequestBody Map<String, Object> body) {
        return userService.updateMe(principal.getName(), body);
    }

    @GetMapping("/search")
    public UserLookupResponse search(Principal principal, @RequestParam(required = false) String email) {
        return userService.searchByEmail(principal.getName(), email);
    }

    @GetMapping("/{userId}")
    public UserLookupResponse byId(Principal principal, @PathVariable String userId) {
        return userService.getById(principal.getName(), userId);
    }
}
