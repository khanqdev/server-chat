package com.example.chat_server.controller;

import com.example.chat_server.dto.PushSubscriptionBody;
import com.example.chat_server.service.PushService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("${app.api.prefix}/push")
public class PushController {

    private final PushService pushService;

    public PushController(PushService pushService) {
        this.pushService = pushService;
    }

    @GetMapping("/vapid-public-key")
    public Map<String, String> publicKey() {
        return Map.of("publicKey", pushService.publicKey());
    }

    @PostMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void subscribe(Authentication auth, @RequestBody PushSubscriptionBody body) {
        pushService.subscribe(auth.getName(), body);
    }

    @DeleteMapping("/subscriptions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsubscribe(Authentication auth, @RequestBody PushSubscriptionBody body) {
        pushService.unsubscribe(auth.getName(), body.endpoint());
    }
}
