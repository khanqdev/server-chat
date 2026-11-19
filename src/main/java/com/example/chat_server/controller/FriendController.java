package com.example.chat_server.controller;

import com.example.chat_server.dto.FriendRequestDto;
import com.example.chat_server.dto.PageResponse;
import com.example.chat_server.dto.SendFriendRequestBody;
import com.example.chat_server.service.FriendService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("${app.api.prefix}/friend-requests")
public class FriendController {

    private final FriendService friendService;

    public FriendController(FriendService friendService) {
        this.friendService = friendService;
    }

    // 201 khi tạo lời mời mới, 200 khi tự động chấp nhận lời mời ngược chiều
    @PostMapping
    public ResponseEntity<FriendRequestDto> send(Authentication auth, @RequestBody SendFriendRequestBody body) {
        FriendService.SendResult result = friendService.sendRequest(auth.getName(), body.toUserId());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.request());
    }

    @GetMapping
    public PageResponse<FriendRequestDto> list(Authentication auth,
                                               @RequestParam(required = false) String direction,
                                               @RequestParam(required = false) String cursor,
                                               @RequestParam(required = false) Integer limit) {
        return friendService.listRequests(auth.getName(), direction, cursor, limit);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(Authentication auth, @PathVariable String id) {
        friendService.withdraw(auth.getName(), id);
    }

    @PostMapping("/{id}/accept")
    public FriendRequestDto accept(Authentication auth, @PathVariable String id) {
        return friendService.accept(auth.getName(), id);
    }

    @PostMapping("/{id}/decline")
    public FriendRequestDto decline(Authentication auth, @PathVariable String id) {
        return friendService.decline(auth.getName(), id);
    }
}
