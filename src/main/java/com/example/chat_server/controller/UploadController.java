package com.example.chat_server.controller;

import com.example.chat_server.dto.AttachmentDto;
import com.example.chat_server.dto.UploadBody;
import com.example.chat_server.dto.UploadTicket;
import com.example.chat_server.service.UploadService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("${app.api.prefix}/uploads")
public class UploadController {

    private final UploadService uploadService;

    public UploadController(UploadService uploadService) {
        this.uploadService = uploadService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket create(Authentication auth, @RequestBody UploadBody body) {
        return uploadService.create(auth.getName(), body);
    }

    @PostMapping("/{id}/complete")
    public AttachmentDto complete(Authentication auth, @PathVariable String id) {
        return uploadService.complete(auth.getName(), id);
    }
}
