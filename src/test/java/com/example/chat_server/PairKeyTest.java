package com.example.chat_server;

import com.example.chat_server.service.PairKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PairKeyTest {
    @Test
    void independentOfOrder() {
        assertEquals("a1:b2", PairKey.of("a1", "b2"));
        assertEquals(PairKey.of("a1", "b2"), PairKey.of("b2", "a1"));
    }
}
