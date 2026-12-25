package com.example.chat_server.controller;

import com.example.chat_server.dto.SearchResult;
import com.example.chat_server.service.ChatService;
import com.example.chat_server.service.FriendService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("${app.api.prefix}/search")
public class SearchController {

    private final FriendService friendService;
    private final ChatService chatService;

    public SearchController(FriendService friendService, ChatService chatService) {
        this.friendService = friendService;
        this.chatService = chatService;
    }

    @GetMapping
    public SearchResult search(Authentication auth, @RequestParam String q,
                               @RequestParam(required = false) Integer limit) {
        int size = limit == null || limit < 1 ? 10 : Math.min(limit, 50);
        return new SearchResult(friendService.searchFriends(auth.getName(), q, size),
                chatService.searchGroups(auth.getName(), q, size));
    }
}
