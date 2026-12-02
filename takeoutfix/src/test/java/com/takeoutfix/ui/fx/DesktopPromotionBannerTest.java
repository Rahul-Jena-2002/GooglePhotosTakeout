package com.takeoutfix.ui.fx;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopPromotionBannerTest {
    private String document(boolean payments, String path, long expires) {
        return """
                {"fields": {
                  "enablePricingAndPayments":{"booleanValue":%s},
                  "desktopPromotion":{"mapValue":{"fields":{
                    "message":{"stringValue":"Seasonal offer"},
                    "path":{"stringValue":"%s"},
                    "endsAt":{"integerValue":"%s"}
                  }}}
                }}
                """.formatted(payments, path, expires);
    }

    @Test
    void requiresPaymentsAndAnUnexpiredOfferWithAnInternalPath() {
        var active = DesktopPromotionBanner.parse(document(true, "/profile", 200), 100).orElseThrow();
        assertEquals("Seasonal offer", active.message());
        assertEquals("/profile", active.path());
        assertTrue(DesktopPromotionBanner.parse(document(false, "/profile", 200), 100).isEmpty());
        assertTrue(DesktopPromotionBanner.parse(document(true, "/profile", 100), 100).isEmpty());
        assertTrue(DesktopPromotionBanner.parse(document(true, "//example.invalid", 200), 100).isEmpty());
        assertTrue(DesktopPromotionBanner.parse(document(true, "/../another", 200), 100).isEmpty());
        assertTrue(DesktopPromotionBanner.parse("{}", 100).isEmpty());
    }
}
