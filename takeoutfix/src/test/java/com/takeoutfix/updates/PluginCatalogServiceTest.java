package com.takeoutfix.updates;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginCatalogServiceTest {

    @Test
    void parsesMarketplaceCatalogAndTogglesLocalState() {
        PluginCatalogService service = new PluginCatalogService();
        String json = """
                {
                  "plugins": [
                    {
                      "id": "duplicate-finder",
                      "name": "Duplicate Finder",
                      "tagline": "Find exact copies",
                      "description": "SHA-256 deduplication",
                      "version": "3.2.0",
                      "badge": "Popular",
                      "core": false,
                      "builtIn": true,
                      "routeKey": "duplicates"
                    }
                  ]
                }
                """;
        List<PluginCatalogService.PluginDescriptor> parsed = service.parseCatalogJson(json);
        assertEquals(1, parsed.size());
        assertEquals("Duplicate Finder", parsed.getFirst().name());

        List<PluginCatalogService.PluginDescriptor> defaults = service.getCachedOrDefaultCatalog();
        assertTrue(defaults.stream().filter(p -> !p.core()).noneMatch(PluginCatalogService.PluginDescriptor::installed));

        boolean origInstalled = service.isInstalled("duplicate-finder", false);
        try {
            service.uninstallPlugin("duplicate-finder");
            assertFalse(service.isInstalled("duplicate-finder", true));
            service.setInstalled("duplicate-finder", true);
            assertTrue(service.isInstalled("duplicate-finder", false));
        } finally {
            service.setInstalled("duplicate-finder", origInstalled);
        }
    }
}
