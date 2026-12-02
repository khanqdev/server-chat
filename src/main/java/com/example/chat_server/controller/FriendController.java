package com.example.chat_server.controller;

import com.example.chat_server.dto.FriendRequestResponse;
import com.example.chat_server.dto.PageResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.service.FriendService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

// Bạn bè và lời mời kết bạn (contract mục 2.3, B1–B9)
@RestController
@RequestMapping("${app.api.prefix}")
public class FriendController {

    private final FriendService friendService;

    public FriendController(FriendService friendService) {
        this.friendService = friendService;
    }

    @GetMapping("/friends")
    public PageResponse<UserSummary> friends(Principal principal,
                                             @RequestParam(required = false) String cursor,
                                             @RequestParam(required = false) Integer limit) {
        return friendService.friends(principal.getName(), cursor, limit);
    }

    @DeleteMapping("/friends/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfriend(Principal principal, @PathVariable String userId) {
        friendService.unfriend(principal.getName(), userId);
    }

    @GetMapping("/friend-requests")
    public PageResponse<FriendRequestResponse> requests(Principal principal,
                                                        @RequestParam(required = false) String direction,
                                                        @RequestParam(required = false) String cursor,
                                                        @RequestParam(required = false) Integer limit) {
        return friendService.requests(principal.getName(), direction, cursor, limit);
    }

    @PostMapping("/friend-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public FriendRequestResponse send(Principal principal, @RequestBody Map<String, Object> body) {
        Object to = body.get("toUserId");
        return friendService.send(principal.getName(), to instanceof String s ? s : null);
    }

    @PostMapping("/friend-requests/{id}/accept")
    public FriendRequestResponse accept(Principal principal, @PathVariable String id) {
        return friendService.accept(principal.getName(), id);
    }

    @PostMapping("/friend-requests/{id}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decline(Principal principal, @PathVariable String id) {
        friendService.decline(principal.getName(), id);
    }

    @DeleteMapping("/friend-requests/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(Principal principal, @PathVariable String id) {
        friendService.withdraw(principal.getName(), id);
    }
}
