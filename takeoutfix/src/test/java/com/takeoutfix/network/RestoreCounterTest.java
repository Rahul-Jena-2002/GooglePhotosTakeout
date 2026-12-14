package com.takeoutfix.network;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RestoreCounterTest {
    @Test void countContainsNoAccountOrRestoreDetails() {
        var request = RestoreCounter.request();
        assertEquals("POST", request.method());
        assertEquals("https://takeoutfix.pages.dev/api/activity", request.uri().toString());
        assertEquals(Map.of("X-TakeoutFix-Client", List.of("desktop")), request.headers().map());
        assertEquals(0L, request.bodyPublisher().orElseThrow().contentLength());
    }
}
