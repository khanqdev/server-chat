package com.example.chat_server.controller;

import com.example.chat_server.dto.PageResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.service.FriendService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("${app.api.prefix}/friends")
public class FriendListController {

    private final FriendService friendService;

    public FriendListController(FriendService friendService) {
        this.friendService = friendService;
    }

    @GetMapping
    public PageResponse<UserSummary> list(Authentication auth,
                                          @RequestParam(required = false) String cursor,
                                          @RequestParam(required = false) Integer limit) {
        return friendService.listFriends(auth.getName(), cursor, limit);
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfriend(Authentication auth, @PathVariable String userId) {
        friendService.unfriend(auth.getName(), userId);
    }
}
