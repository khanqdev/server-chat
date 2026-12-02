package com.example.chat_server.dto;

import java.util.List;

// Phân trang cursor của contract mục 0: nextCursor = null là hết
public record PageResponse<T>(List<T> items, String nextCursor) {}
