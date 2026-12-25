package com.example.chat_server.controller;

import com.example.chat_server.dto.*;
import com.example.chat_server.service.ChatService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("${app.api.prefix}/conversations")
public class ConversationController {

    private final ChatService chatService;

    public ConversationController(ChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping
    public PageResponse<ConversationDto> list(Authentication auth,
                                              @RequestParam(required = false) String cursor,
                                              @RequestParam(required = false) Integer limit,
                                              @RequestParam(required = false) String updatedAfter) {
        return chatService.list(auth.getName(), cursor, limit, updatedAfter);
    }

    @PostMapping("/direct")
    public ResponseEntity<ConversationDto> direct(Authentication auth, @RequestBody DirectConversationBody body) {
        ChatService.DirectResult result = chatService.openDirect(auth.getName(), body.userId());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.conversation());
    }

    @PostMapping("/group")
    @ResponseStatus(HttpStatus.CREATED)
    public ConversationDto createGroup(Authentication auth, @RequestBody CreateGroupBody body) {
        return chatService.createGroup(auth.getName(), body);
    }

    @PatchMapping("/{id}")
    public ConversationDto update(Authentication auth, @PathVariable String id, @RequestBody UpdateGroupBody body) {
        return chatService.updateGroup(auth.getName(), id, body);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void dissolve(Authentication auth, @PathVariable String id) {
        chatService.dissolve(auth.getName(), id);
    }

    @PostMapping("/{id}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(Authentication auth, @PathVariable String id,
                      @RequestBody(required = false) LeaveGroupBody body) {
        chatService.leave(auth.getName(), id, body == null ? null : body.newOwnerId());
    }

    @PostMapping("/{id}/members")
    public ConversationDto addMembers(Authentication auth, @PathVariable String id, @RequestBody AddMembersBody body) {
        return chatService.addMembers(auth.getName(), id, body.userIds());
    }

    @DeleteMapping("/{id}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(Authentication auth, @PathVariable String id, @PathVariable String userId) {
        chatService.removeMember(auth.getName(), id, userId);
    }

    @GetMapping("/{id}")
    public ConversationDto get(Authentication auth, @PathVariable String id) {
        return chatService.get(auth.getName(), id);
    }

    @GetMapping("/{id}/members")
    public List<MemberDto> members(Authentication auth, @PathVariable String id) {
        return chatService.members(auth.getName(), id);
    }

    @GetMapping("/{id}/messages")
    public MessageHistory history(Authentication auth, @PathVariable String id,
                                  @RequestParam(required = false) Long beforeSeq,
                                  @RequestParam(required = false) Long afterSeq,
                                  @RequestParam(required = false) Integer limit) {
        return chatService.history(auth.getName(), id, beforeSeq, afterSeq, limit);
    }

    @PostMapping("/{id}/messages")
    public ResponseEntity<MessageDto> send(Authentication auth, @PathVariable String id,
                                           @RequestBody SendMessageBody body) {
        ChatService.SendResult result = chatService.send(auth.getName(), id, body);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.message());
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(Authentication auth, @PathVariable String id, @RequestBody SeqBody body) {
        chatService.read(auth.getName(), id, body.seq());
    }
}
