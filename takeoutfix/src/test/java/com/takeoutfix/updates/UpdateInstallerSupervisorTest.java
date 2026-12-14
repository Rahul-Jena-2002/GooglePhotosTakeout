package com.takeoutfix.updates;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class UpdateInstallerSupervisorTest {
    @Test void reopensAfterSuccessOrUserCancellation(@TempDir Path directory) throws Exception {
        assumeTrue(System.getProperty("os.name").toLowerCase().startsWith("windows"));
        Path folder = Files.createDirectory(directory.resolve("path with spaces & O'Neil"));
        Path marker = folder.resolve("reopened.txt");
        Path launcher = folder.resolve("launcher.cmd");
        Files.writeString(launcher, "@echo off\r\necho reopened>\"" + marker + "\"\r\n");
        Path installer = folder.resolve("installer.cmd");
        Files.writeString(installer, "@echo off\r\nexit /b 1\r\n");
        Process completedApp = new ProcessBuilder("cmd.exe", "/c", "exit", "0").start();
        long exitedPid = completedApp.pid();
        assertTrue(completedApp.waitFor(10, TimeUnit.SECONDS));
        String digest = UpdateVerifier.computeSha256(installer.toFile());
        Process failed = UpdateInstaller.windowsUpdateSupervisor(installer.toFile(), launcher.toFile(), exitedPid, digest, false).start();
        assertTrue(failed.waitFor(20, TimeUnit.SECONDS));
        assertEquals(1, failed.exitValue());
        String failure = new String(failed.getErrorStream().readAllBytes());
        assertTrue(failure.contains("The update could not be installed (code 1)."), failure);
        assertFalse(Files.exists(marker));

        Files.writeString(installer, "@echo off\r\nexit /b 1602\r\n");
        Process changed = UpdateInstaller.windowsUpdateSupervisor(installer.toFile(), launcher.toFile(), exitedPid, digest, false).start();
        assertTrue(changed.waitFor(20, TimeUnit.SECONDS));
        assertEquals(1, changed.exitValue());
        assertTrue(new String(changed.getErrorStream().readAllBytes()).contains("Installer verification failed"));
        assertFalse(Files.exists(marker));

        Process cancelled = UpdateInstaller.windowsUpdateSupervisor(installer.toFile(), launcher.toFile(), exitedPid,
                UpdateVerifier.computeSha256(installer.toFile()), false).start();
        assertTrue(cancelled.waitFor(20, TimeUnit.SECONDS));
        assertEquals(1602, cancelled.exitValue());
        waitForLauncher(marker);
        Files.delete(marker);

        Path started = folder.resolve("installer-started.txt");
        Files.writeString(installer, "@echo off\r\necho started>\"" + started + "\"\r\npowershell.exe -NoProfile -Command \"Start-Sleep -Seconds 2\"\r\nexit /b 0\r\n");
        Process app = new ProcessBuilder("powershell.exe", "-NoProfile", "-Command", "Start-Sleep -Seconds 3").start();
        Process success = UpdateInstaller.windowsUpdateSupervisor(installer.toFile(), launcher.toFile(), app.pid(),
                UpdateVerifier.computeSha256(installer.toFile()), false).start();
        Thread.sleep(500);
        assertFalse(Files.exists(started), "The installer must wait for the app to exit");
        assertFalse(Files.exists(marker), "The app must not restart while the installer is running");
        assertTrue(app.waitFor(10, TimeUnit.SECONDS));
        assertTrue(success.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, success.exitValue());
        waitForLauncher(marker);
    }

    private void waitForLauncher(Path marker) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!Files.exists(marker) && System.nanoTime() < deadline) Thread.sleep(25);
        assertTrue(Files.exists(marker), "The app should reopen after installation or cancellation");
    }
}
