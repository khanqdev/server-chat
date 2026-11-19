package com.example.chat_server.service;

// Khóa không phụ thuộc thứ tự cho một cặp người dùng: id nhỏ hơn + ":" + id lớn hơn
public final class PairKey {
    private PairKey() {}

    public static String of(String a, String b) {
        return a.compareTo(b) <= 0 ? a + ":" + b : b + ":" + a;
    }
}
