package com.example.chat_server.controller;

import com.example.chat_server.dto.MessageDto;
import com.example.chat_server.dto.ReactionBody;
import com.example.chat_server.service.ChatService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Objects;

@RestController
@RequestMapping("${app.api.prefix}/messages")
public class MessageController {

    private final ChatService chatService;

    public MessageController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping("/{id}/recall")
    public MessageDto recall(Authentication auth, @PathVariable String id) {
        return chatService.recall(auth.getName(), id);
    }

    @PutMapping("/{id}/reaction")
    public MessageDto react(Authentication auth, @PathVariable String id, @RequestBody ReactionBody body) {
        // null là "gỡ" trong service, nên PUT thiếu type phải bị từ chối như loại lạ
        return chatService.react(auth.getName(), id, Objects.requireNonNullElse(body.type(), ""));
    }

    @DeleteMapping("/{id}/reaction")
    public MessageDto unreact(Authentication auth, @PathVariable String id) {
        return chatService.react(auth.getName(), id, null);
    }
}
