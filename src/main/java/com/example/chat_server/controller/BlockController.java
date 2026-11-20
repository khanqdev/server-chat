package com.example.chat_server.controller;

import com.example.chat_server.dto.PageResponse;
import com.example.chat_server.dto.UserSummary;
import com.example.chat_server.service.BlockService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("${app.api.prefix}/blocks")
public class BlockController {

    private final BlockService blockService;

    public BlockController(BlockService blockService) {
        this.blockService = blockService;
    }

    @GetMapping
    public PageResponse<UserSummary> list(Authentication auth,
                                          @RequestParam(required = false) String cursor,
                                          @RequestParam(required = false) Integer limit) {
        return blockService.list(auth.getName(), cursor, limit);
    }

    @PutMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void block(Authentication auth, @PathVariable String userId) {
        blockService.block(auth.getName(), userId);
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(Authentication auth, @PathVariable String userId) {
        blockService.unblock(auth.getName(), userId);
    }
}
