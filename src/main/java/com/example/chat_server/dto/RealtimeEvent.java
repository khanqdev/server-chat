package com.example.chat_server.dto;

// Phong bì sự kiện realtime của contract (mục 3.3): { type, ts, data }
public record RealtimeEvent(String type, String ts, Object data) {}
