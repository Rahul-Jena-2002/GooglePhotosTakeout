package com.takeoutfix.updates;

import javafx.application.Platform;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * Prepares and launches external installers or updated binaries upon application shutdown.
 * Operating system processes cannot cleanly overwrite active running executable binaries on Windows,
 * so this orchestrates spawning the external installer/runtime and terminating the current JavaFX process.
 *
 * Safe engineering policy: OTA updates only modify application binaries.
 * User photo libraries, duplicate quarantine vaults, metadata backups, and user settings
 * in ~/.takeoutfix remain completely untouched.
 */
public class UpdateInstaller {

    /**
     * Launches the installer or updated package and shuts down the current application.
     *
     * @param packageFile The verified downloaded update file (.msi, .exe, or .jar)
     * @throws IOException If process launch fails
     */
    public static void launchAndExit(File packageFile, String sha256) throws IOException {
        launchPackage(packageFile, sha256);
        // Gracefully terminate JavaFX and JVM
        Platform.runLater(() -> {
            try {
                Platform.exit();
            } finally {
                System.exit(0);
            }
        });
    }

    public static void launchPackage(File packageFile, String sha256) throws IOException {
        if (packageFile == null || !packageFile.isFile()) {
            throw new IOException("The downloaded installer is missing.");
        }
        ProcessBuilder command = installerCommand(packageFile);
        if (command == null) {
            throw new IOException("This installer is unsupported on this operating system.");
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String launcher = ProcessHandle.current().info().command().orElse("");
        String name = packageFile.getName().toLowerCase(Locale.ROOT);
        if (os.startsWith("windows") && (name.endsWith(".exe") || name.endsWith(".msi"))
                && !launcher.isBlank() && new File(launcher).getName().equalsIgnoreCase("TakeoutFix.exe")) {
            command = windowsUpdateSupervisor(packageFile, new File(launcher), ProcessHandle.current().pid(), sha256, true);
        }
        command.start();
    }

    static ProcessBuilder windowsUpdateSupervisor(File installer, File launcher, long appPid, String sha256, boolean showErrors) {
        if (appPid <= 0) throw new IllegalArgumentException("Application process is required.");
        if (!UpdateVerifier.hasValidSha256(sha256)) throw new IllegalArgumentException("Installer checksum is required.");
        String encodedInstaller = Base64.getEncoder().encodeToString(installer.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        String encodedLauncher = Base64.getEncoder().encodeToString(launcher.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        String script = "$ErrorActionPreference='Stop';"
                + "function ReportFailure($message) {[Console]::Error.WriteLine($message);"
                + (showErrors ? "(New-Object -ComObject WScript.Shell).Popup($message, 0, 'TakeoutFix update', 48) | Out-Null;" : "")
                + "};"
                + "try { Wait-Process -Id " + appPid + " -Timeout 60 -ErrorAction Stop } "
                + "catch { if (Get-Process -Id " + appPid + " -ErrorAction SilentlyContinue) { ReportFailure 'TakeoutFix did not close in time. Close the app and try again.'; exit 1 } };"
                + "$package=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('" + encodedInstaller + "'));"
                + "$launcher=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('" + encodedLauncher + "'));"
                // Keep the verified file open without write or delete sharing through installer execution.
                + "try { $stream=[IO.File]::OpenRead($package);"
                + "$hasher=[Security.Cryptography.SHA256]::Create();"
                + "$digest=[BitConverter]::ToString($hasher.ComputeHash($stream)).Replace('-','');"
                + "if ($digest -ne '" + sha256.trim() + "') {"
                + "ReportFailure 'Installer verification failed. Download the update again.'; exit 1 };"
                + "if ($package.EndsWith('.msi',[StringComparison]::OrdinalIgnoreCase)) {"
                + "$p=Start-Process -FilePath 'msiexec.exe' -ArgumentList @('/i', ('\"'+$package+'\"')) -Wait -PassThru"
                + "} else {$p=Start-Process -FilePath $package -Wait -PassThru} } "
                + "catch { ReportFailure 'Could not start the installer. Open TakeoutFix and try again.'; exit 1 } "
                + "finally { if ($hasher) { $hasher.Dispose() }; if ($stream) { $stream.Dispose() } };"
                + "$exitCode=$p.ExitCode;"
                // Windows Installer returns 1602 when the user cancels and installation rolls back.
                + "if ($exitCode -eq 0 -or $exitCode -eq 1602) {"
                + "try { Start-Process -FilePath $launcher } "
                + "catch { ReportFailure 'TakeoutFix could not reopen. Try opening it from the Start menu.'; exit 1 }"
                + "} elseif ($exitCode -eq 3010 -or $exitCode -eq 1641) {"
                + "ReportFailure 'Windows needs to restart to finish the update.'"
                + "} else { ReportFailure ('The update could not be installed (code ' + $exitCode + '). Open TakeoutFix to try again.') };"
                + "exit $exitCode";
        String encodedScript = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        return new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encodedScript);
    }

    public static boolean supportsPackage(File file) {
        return installerCommand(file) != null;
    }

    private static ProcessBuilder installerCommand(File file) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String name = file.getName().toLowerCase(Locale.ROOT);
        String path = file.getAbsolutePath();
        if (name.endsWith(".jar")) {
            return new ProcessBuilder(os.startsWith("windows") ? "javaw" : "java", "-jar", path);
        }
        if (os.startsWith("windows")) {
            if (name.endsWith(".msi")) return new ProcessBuilder("msiexec", "/i", path);
            if (name.endsWith(".exe")) return new ProcessBuilder(path);
        } else if ((os.contains("mac") || os.contains("darwin")) && name.endsWith(".dmg")) {
            return new ProcessBuilder("open", path);
        } else if (os.contains("linux") && name.endsWith(".deb")) {
            return new ProcessBuilder("xdg-open", path);
        }
        return null;
    }
}
