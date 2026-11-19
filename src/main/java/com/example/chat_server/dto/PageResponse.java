package com.example.chat_server.dto;

import java.util.List;

// Trang kết quả theo cursor; nextCursor = null khi hết dữ liệu
public record PageResponse<T>(List<T> items, String nextCursor) {}
