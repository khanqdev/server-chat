package com.example.chat_server.dto;

public record PushSubscriptionBody(String endpoint, Keys keys) {
    public record Keys(String p256dh, String auth) {}
}
