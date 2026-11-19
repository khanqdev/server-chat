package com.example.chat_server;

import com.example.chat_server.exception.ApiException;
import com.example.chat_server.service.PageCursor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PageCursorTest {
    @Test
    void roundTrip() {
        PageCursor c = new PageCursor("Nguyễn Văn Ân", "65f000000000000000000001");
        assertEquals(c, PageCursor.decode(c.encode()));
    }

    @Test
    void malformedIs400() {
        assertThrows(ApiException.class, () -> PageCursor.decode("***"));
        assertThrows(ApiException.class, () -> PageCursor.decode("bm8tc2VwYXJhdG9y")); // "no-separator"
    }
}
