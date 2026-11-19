package com.example.chat_server.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

// Kết quả tìm theo email (bio = null, bị ẩn) hoặc hồ sơ công khai (có bio nếu người đó đã đặt)
// relation: self | friend | outgoing_request | incoming_request | none
public record UserRelationResponse(UserSummary user, @JsonInclude(JsonInclude.Include.NON_NULL) String bio, String relation) {}
