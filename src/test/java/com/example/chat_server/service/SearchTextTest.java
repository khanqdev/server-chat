package com.example.chat_server.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchTextTest {

    @Test
    void ignoresCaseAndVietnameseDiacriticsIncludingD() {
        assertThat(SearchText.fold("Nguyễn Đặng Đức")).isEqualTo("nguyen dang duc");
        assertThat(SearchText.fold("đường")).isEqualTo("duong");
        // Dạng tổ hợp (NFD) và dựng sẵn cho cùng kết quả
        assertThat(SearchText.fold("Nguye\u0302\u0303n")).isEqualTo("nguyen");
    }
}
