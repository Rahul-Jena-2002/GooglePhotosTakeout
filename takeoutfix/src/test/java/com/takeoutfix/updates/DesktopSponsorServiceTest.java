package com.takeoutfix.updates;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DesktopSponsorServiceTest {

    @Test
    void parsesValidFeedWithSponsorsAndGuides() {
        String json = """
                {
                  "enabled": true,
                  "syncedAt": 1796200000000,
                  "sponsors": [
                    {
                      "id": "partner_ssd_backup",
                      "title": "Portable SSD Backup for Large Photo Libraries",
                      "description": "Keep an offline duplicate of restored Google Takeout photos on hardware storage.",
                      "ctaText": "View Storage Guide",
                      "destinationUrl": "https://example.com/storage-partner",
                      "tag": "Partner Recommendation"
                    }
                  ],
                  "guides": [
                    {
                      "title": "Verify restored dates & locations",
                      "url": "https://takeoutfix.pages.dev/guides/verify-restored-photo-metadata"
                    }
                  ]
                }
                """;

        var feed = DesktopSponsorService.parse(json);
        assertTrue(feed.enabled());
        assertEquals(1796200000000L, feed.syncedAt());
        assertEquals(1, feed.sponsors().size());
        assertEquals("partner_ssd_backup", feed.sponsors().get(0).id());
        assertEquals("https://example.com/storage-partner", feed.sponsors().get(0).destinationUrl());
        assertEquals(1, feed.guides().size());
        assertEquals("https://takeoutfix.pages.dev/guides/verify-restored-photo-metadata", feed.guides().get(0).url());
    }

    @Test
    void rejectsNonHttpsUrlsAndBoundsOverlongFields() {
        String longTitle = "X".repeat(220);
        String json = """
                {
                  "enabled": true,
                  "syncedAt": 1796200000000,
                  "sponsors": [
                    {
                      "id": "http_bad",
                      "title": "HTTP Sponsor",
                      "description": "Should be rejected",
                      "ctaText": "Open",
                      "destinationUrl": "http://example.com/insecure",
                      "tag": "Sponsored"
                    },
                    {
                      "id": "js_bad",
                      "title": "JS Sponsor",
                      "description": "Should be rejected",
                      "ctaText": "Open",
                      "destinationUrl": "javascript:alert(1)",
                      "tag": "Sponsored"
                    },
                    {
                      "id": "valid_bounded",
                      "title": "%s",
                      "description": "%s",
                      "ctaText": "Learn More",
                      "destinationUrl": "https://partner.example.org/backup",
                      "tag": "Partner Recommendation"
                    }
                  ],
                  "guides": [
                    {
                      "title": "Insecure Guide",
                      "url": "http://takeoutfix.pages.dev/guides/bad"
                    },
                    {
                      "title": "Valid Guide",
                      "url": "https://takeoutfix.pages.dev/guides/restore-multiple-takeout-zips"
                    }
                  ]
                }
                """.formatted(longTitle, longTitle);

        var feed = DesktopSponsorService.parse(json);
        assertTrue(feed.enabled());
        assertEquals(1, feed.sponsors().size());
        assertEquals("valid_bounded", feed.sponsors().get(0).id());
        assertEquals(160, feed.sponsors().get(0).title().length());
        assertEquals(160, feed.sponsors().get(0).description().length());
        assertEquals(1, feed.guides().size());
        assertEquals("Valid Guide", feed.guides().get(0).title());
    }

    @Test
    void clearsSponsorsWhenDisabledAndHandlesMalformedJsonSafely() {
        String disabledJson = """
                {
                  "enabled": false,
                  "syncedAt": 1796200000000,
                  "sponsors": [
                    {
                      "id": "ignored_when_disabled",
                      "title": "Should not surface",
                      "description": "Disabled globally",
                      "ctaText": "Open",
                      "destinationUrl": "https://example.com/offer",
                      "tag": "Sponsored"
                    }
                  ],
                  "guides": [
                    {
                      "title": "Verify restored dates & locations",
                      "url": "https://takeoutfix.pages.dev/guides/verify-restored-photo-metadata"
                    }
                  ]
                }
                """;

        var disabledFeed = DesktopSponsorService.parse(disabledJson);
        assertFalse(disabledFeed.enabled());
        assertTrue(disabledFeed.sponsors().isEmpty());
        assertEquals(1, disabledFeed.guides().size());

        var malformedFeed = DesktopSponsorService.parse("{not valid json");
        assertFalse(malformedFeed.enabled());
        assertTrue(malformedFeed.sponsors().isEmpty());
        assertTrue(malformedFeed.guides().isEmpty());

        var nullFeed = DesktopSponsorService.parse(null);
        assertFalse(nullFeed.enabled());
        assertTrue(nullFeed.sponsors().isEmpty());
        assertTrue(nullFeed.guides().isEmpty());
    }
}
