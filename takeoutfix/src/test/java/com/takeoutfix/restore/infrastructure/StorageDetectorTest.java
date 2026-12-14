package com.takeoutfix.restore.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.lang.reflect.Method;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class StorageDetectorTest {
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void probeCapturesOutputAndStopsAStalledCommand() throws Exception {
        Method command = StorageDetector.class.getDeclaredMethod("executeCommand", String.class, long.class);
        command.setAccessible(true);
        assertEquals("fixture", command.invoke(null, "Write-Output 'fixture'", 4000L));
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            Object output = command.invoke(null, "Start-Sleep -Seconds 20", 200L);
            assertTrue(output == null || output.equals(""));
        });
    }
}
