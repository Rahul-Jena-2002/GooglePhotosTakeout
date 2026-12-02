package com.takeoutfix;

import com.takeoutfix.auth.GoogleAuthService;
import com.takeoutfix.restore.infrastructure.ExtractionService;
import com.takeoutfix.task.TaskManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DesktopSpringContextTest {
    @Test
    void startupDiagnosticRetainsThePhaseAndFrames() {
        var failure = new IllegalArgumentException("private account details",
                new IllegalStateException("private configuration values"));
        failure.addSuppressed(new IllegalStateException("private provider output"));

        var diagnostic = TakeoutFxApplication.safeStartupFailure("initialization", failure);

        assertEquals("TakeoutFix startup failed during initialization (IllegalArgumentException).", diagnostic.getMessage());
        assertArrayEquals(failure.getStackTrace(), diagnostic.getStackTrace());
        assertNull(diagnostic.getCause());
        assertEquals(0, diagnostic.getSuppressed().length);
    }

    @Test
    void configuresDesktopServicesWithoutAWebServer(@TempDir Path home) {
        String originalHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        try (var context = new SpringApplicationBuilder(TakeoutFxApplication.class)
                .web(WebApplicationType.NONE)
                .lazyInitialization(true)
                .run()) {
            assertInstanceOf(AnnotationConfigApplicationContext.class, context);
            assertNotNull(context.getBean(ExtractionService.class));
            assertNotNull(context.getBean(GoogleAuthService.class));
            assertNotNull(context.getBean(TaskManager.class));
        } finally {
            System.setProperty("user.home", originalHome);
        }
    }
}
