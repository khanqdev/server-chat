package com.example.chat_server.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

// Contract mục 3.2: ack trên /user/queue/acks
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MessageAck(String clientMsgId, boolean ok, MessageDto message, Error error) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Error(String code, Map<String, Object> details) {}
}
