package com.example.chat_server.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

// Kết quả tìm theo email (bio = null, bị ẩn) hoặc hồ sơ công khai (có bio nếu người đó đã đặt)
// relation: self | friend | outgoing_request | incoming_request | blocked | none
// requestId: id lời mời đang chờ khi relation là incoming_request/outgoing_request, còn lại null (contract v0.3, A3)
public record UserRelationResponse(UserSummary user, @JsonInclude(JsonInclude.Include.NON_NULL) String bio,
                                   String relation, String requestId) {}
