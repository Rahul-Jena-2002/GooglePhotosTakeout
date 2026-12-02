package com.takeoutfix.updates;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromotionServiceTest {

    @Test
    void parsesValidActivePromotionAndRejectsExpiredOnes() {
        long now = 1_700_000_000_000L;
        String validDoc = """
                {
                  "fields": {
                    "enablePricingAndPayments": { "booleanValue": true },
                    "desktopPromotion": {
                      "mapValue": {
                        "fields": {
                          "message": { "stringValue": "30% off TakeoutFix Pro today" },
                          "path": { "stringValue": "/pricing" },
                          "endsAt": { "integerValue": "1700086400000" }
                        }
                      }
                    }
                  }
                }
                """;
        var active = PromotionService.parse(validDoc, now);
        assertTrue(active.isPresent());
        assertEquals("30% off TakeoutFix Pro today", active.get().message());
        assertEquals("https://takeoutfix.pages.dev/pricing", active.get().fullUrl());

        assertTrue(PromotionService.parse(validDoc, 1_700_090_000_000L).isEmpty());
    }
}
