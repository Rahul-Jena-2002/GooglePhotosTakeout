package com.takeoutfix.network;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance, zero-overhead hardware and system resource detector.
 * Resolves genuine physical cores, hyperthreaded logical processors, CPU model brand string,
 * host memory, and process-specific memory / CPU telemetry across Windows, macOS, and Linux.
 */
public final class SystemHardwareInfo {

    private static volatile int physicalCores = -1;
    private static volatile int logicalProcessors = -1;
    private static volatile String cpuName = "";
    private static volatile long cachedTotalMemoryBytes = -1;
    private static final AtomicBoolean detecting = new AtomicBoolean(false);

    private static final boolean IS_LINUX;
    private static final boolean IS_MAC;
    private static final boolean IS_WIN;

    static {
        String os = System.getProperty("os.name", "").toLowerCase();
        IS_LINUX = os.contains("linux");
        IS_MAC = os.contains("mac");
        IS_WIN = os.contains("win");

        // Safe baseline fallbacks from JVM runtime
        int available = Runtime.getRuntime().availableProcessors();
        logicalProcessors = available;

        // Immediate fast-path detection for Linux (reading /proc takes < 0.5ms)
        if (IS_LINUX) {
            detectLinux();
        }

        // Launch background detection for platform-specific hardware details
        detectHardwareAsync();
    }

    private SystemHardwareInfo() {}

    /**
     * Initializes hardware detection in a background thread if not already detected.
     */
    public static void detectHardwareAsync() {
        if (detecting.compareAndSet(false, true)) {
            Thread t = new Thread(() -> {
                try {
                    if (IS_WIN) {
                        detectWindows();
                    } else if (IS_MAC) {
                        detectMac();
                    } else if (IS_LINUX) {
                        detectLinux();
                    }
                } finally {
                    detecting.set(false);
                }
            }, "Hardware-Detector");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        }
    }

    public static void initializeAsync() {
        detectHardwareAsync();
    }

    /** Called off the UI thread when a settings snapshot needs the initial CPU probe. */
    public static void awaitCpuDetails() throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (detecting.get() && physicalCores <= 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
    }

    // ─── Linux Hardware Detection ──────────────────────────────────────────

    private static void detectLinux() {
        File cpuinfo = new File("/proc/cpuinfo");
        if (!cpuinfo.exists()) return;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(cpuinfo), StandardCharsets.UTF_8), 2048)) {
            String line;
            String socket = "", core = "";
            var coreIds = new java.util.HashSet<String>();
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    if (!socket.isEmpty() && !core.isEmpty()) coreIds.add(socket + ":" + core);
                    socket = core = "";
                    continue;
                }
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                String value = line.substring(colon + 1).trim();
                switch (line.substring(0, colon).trim()) {
                    case "model name" -> { if (cpuName.isEmpty()) cpuName = value; }
                    case "physical id" -> socket = value;
                    case "core id" -> core = value;
                }
            }
            if (!socket.isEmpty() && !core.isEmpty()) coreIds.add(socket + ":" + core);
            if (!coreIds.isEmpty()) physicalCores = coreIds.size();
        } catch (Throwable ignored) {}
    }

    // ─── Windows Hardware Detection ────────────────────────────────────────

    private static void detectWindows() {
        // Fast path 1: Windows Registry query for CPU Brand (zero WMI overhead, returns in ~15ms)
        try {
            Process p = new ProcessBuilder("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0", "/v", "ProcessorNameString").start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.contains("ProcessorNameString")) {
                        String[] parts = line.split("REG_SZ", 2);
                        if (parts.length > 1) {
                            String name = parts[1].trim();
                            if (!name.isEmpty()) cpuName = name;
                        }
                    }
                }
            }
            p.waitFor();
        } catch (Throwable ignored) {}

        // Fast path 2: PowerShell CIM query for Cores & Threads (accurate for Intel P/E hybrid cores)
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "Get-CimInstance Win32_Processor -ErrorAction Stop | ForEach-Object { " +
                    "Write-Output ('CORES:' + $_.NumberOfCores); Write-Output ('THREADS:' + $_.NumberOfLogicalProcessors); " +
                    "Write-Output ('NAME:' + $_.Name) }"
            );
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int sumCores = 0;
                int sumThreads = 0;
                String foundName = "";
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.startsWith("CORES:")) {
                        try { sumCores += Integer.parseInt(line.substring(6).trim()); } catch (NumberFormatException ignored) {}
                    } else if (line.startsWith("THREADS:")) {
                        try { sumThreads += Integer.parseInt(line.substring(8).trim()); } catch (NumberFormatException ignored) {}
                    } else if (line.startsWith("NAME:")) {
                        String name = line.substring(5).trim();
                        if (!name.isEmpty() && foundName.isEmpty()) foundName = name;
                    }
                }
                proc.waitFor();
                if (sumCores > 0) physicalCores = sumCores;
                if (sumThreads > 0) logicalProcessors = sumThreads;
                if (!foundName.isEmpty() && cpuName.isEmpty()) cpuName = foundName;
                if (sumCores > 0 && sumThreads > 0) return;
            }
        } catch (Throwable ignored) {}

        // Fallback: WMIC (older Windows versions without CIM)
        try {
            ProcessBuilder pb = new ProcessBuilder("wmic", "cpu", "get", "NumberOfCores,NumberOfLogicalProcessors,Name", "/format:csv");
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                int sumCores = 0;
                int sumThreads = 0;
                String foundName = "";
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("Node")) continue;
                    String[] parts = line.split(",");
                    if (parts.length >= 4) {
                        try {
                            foundName = parts[1].trim();
                            sumCores += Integer.parseInt(parts[2].trim());
                            sumThreads += Integer.parseInt(parts[3].trim());
                        } catch (Exception ignored) {}
                    }
                }
                proc.waitFor();
                if (sumCores > 0) physicalCores = sumCores;
                if (sumThreads > 0) logicalProcessors = sumThreads;
                if (!foundName.isEmpty() && cpuName.isEmpty()) cpuName = foundName;
            }
        } catch (Throwable ignored) {}
    }

    // ─── macOS Hardware Detection ──────────────────────────────────────────

    private static void detectMac() {
        try {
            int cores = runCommandForInt("/usr/sbin/sysctl", "-n", "hw.physicalcpu");
            int threads = runCommandForInt("/usr/sbin/sysctl", "-n", "hw.logicalcpu");
            String brand = runCommandForString("/usr/sbin/sysctl", "-n", "machdep.cpu.brand_string");
            if (cores > 0) physicalCores = cores;
            if (threads > 0) logicalProcessors = threads;
            if (!brand.isEmpty()) cpuName = brand;
        } catch (Throwable ignored) {}
    }

    private static int runCommandForInt(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line = r.readLine();
                if (line != null) return Integer.parseInt(line.trim());
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static String runCommandForString(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line = r.readLine();
                if (line != null) return line.trim();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    // ─── Public Getters (Optimized & Non-Blocking) ─────────────────────────

    public static int getPhysicalCores() {
        return physicalCores;
    }

    public static int getLogicalProcessors() {
        if (logicalProcessors <= 0) {
            return Runtime.getRuntime().availableProcessors();
        }
        return logicalProcessors;
    }

    public static String getCpuBrand() {
        if (cpuName == null || cpuName.isEmpty()) {
            return "Model unavailable";
        }
        return cpuName;
    }

    public static String getCpuName() {
        return getCpuBrand();
    }

    /** Returns Windows-reported module details, or an empty string when unavailable. */
    public static String getMemoryModuleSummary() {
        if (!IS_WIN) return "";
        return formatMemoryModules(readHardwareLines("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                "Get-CimInstance Win32_PhysicalMemory -ErrorAction Stop | ForEach-Object { Write-Output ($_.Manufacturer + '|' + $_.ConfiguredClockSpeed + '|' + $_.Capacity) }"));
    }

    public static java.util.List<String> getGraphicsAdapters() {
        if (IS_WIN) {
            return readHardwareLines("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "[Console]::OutputEncoding = [Text.Encoding]::UTF8; Get-CimInstance Win32_VideoController -ErrorAction Stop | Select-Object -ExpandProperty Name");
        }
        if (IS_MAC) {
            return parseMacGraphics(String.join("", readHardwareLines(
                    "/usr/sbin/system_profiler", "SPDisplaysDataType", "-json", "-detailLevel", "mini")));
        }
        if (IS_LINUX) {
            return parseLinuxGraphics(readHardwareLines("lspci"));
        }
        return java.util.List.of();
    }

    static java.util.List<String> parseLinuxGraphics(java.util.List<String> lines) {
        return lines.stream()
                .filter(line -> line.matches("(?i).* (VGA compatible controller|3D controller|Display controller): .+"))
                .map(line -> line.substring(line.indexOf(": ") + 2)).toList();
    }

    static java.util.List<String> parseMacGraphics(String json) {
        try {
            var devices = new org.json.JSONObject(json).optJSONArray("SPDisplaysDataType");
            var names = new java.util.ArrayList<String>();
            if (devices == null) return names;
            for (int i = 0; i < devices.length(); i++) {
                var device = devices.optJSONObject(i);
                if (device == null) continue;
                String name = device.optString("sppci_model", "").trim();
                if (!name.isEmpty()) names.add(name);
            }
            return names;
        } catch (org.json.JSONException unavailable) {
            return java.util.List.of();
        }
    }

    private static java.util.List<String> readHardwareLines(String... command) {
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("LC_ALL", "C");
            process = builder.start();
            var source = process;
            var output = new java.util.concurrent.FutureTask<>(() -> {
                try (var reader = source.inputReader(StandardCharsets.UTF_8)) {
                    return reader.lines().map(String::trim).filter(line -> !line.isEmpty()).toList();
                }
            });
            Thread.startVirtualThread(output);
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0) return java.util.List.of();
            return output.get(1, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return java.util.List.of();
        } catch (java.io.IOException | SecurityException | java.util.concurrent.TimeoutException
                 | java.util.concurrent.ExecutionException unavailable) {
            return java.util.List.of();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    static String formatMemoryModules(java.util.List<String> lines) {
        var modules = new java.util.LinkedHashSet<String>();
        long installedBytes = 0;
        boolean capacityKnown = !lines.isEmpty();
        for (String line : lines) {
            String[] fields = line.split("\\|", -1);
            if (fields.length == 3 && fields[2].matches("[1-9][0-9]{0,14}")) {
                installedBytes += Long.parseLong(fields[2]);
            } else {
                capacityKnown = false;
            }
            if (fields.length != 2 && fields.length != 3) continue;
            String manufacturer = fields[0].trim();
            String speed = fields[1].trim();
            if (manufacturer.equalsIgnoreCase("unknown") || manufacturer.equalsIgnoreCase("not specified")) manufacturer = "";
            if (!speed.matches("[1-9][0-9]{0,5}")) speed = "";
            if (!manufacturer.isEmpty() || !speed.isEmpty()) {
                modules.add((manufacturer.isEmpty() ? "Unknown manufacturer" : manufacturer)
                        + (speed.isEmpty() ? "" : " · " + speed + " MHz configured"));
            }
        }
        String details = String.join(", ", modules);
        if (!capacityKnown) return details;
        String capacity = new java.text.DecimalFormat("0.#").format(installedBytes / 1073741824.0) + " GiB installed";
        return details.isEmpty() ? capacity : capacity + " · " + details;
    }

    /**
     * Total physical RAM of the host machine in bytes.
     */
    public static long getTotalPhysicalMemoryBytes() {
        if (cachedTotalMemoryBytes > 0) {
            return cachedTotalMemoryBytes;
        }

        try {
            var osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                long total = sunBean.getTotalMemorySize();
                if (total > 0) {
                    cachedTotalMemoryBytes = total;
                    return total;
                }
            }
        } catch (Throwable ignored) {}

        if (IS_LINUX) {
            long total = parseLinuxMeminfoTotal();
            if (total > 0) {
                cachedTotalMemoryBytes = total;
                return total;
            }
        }

        if (IS_MAC) {
            try {
                long total = Long.parseLong(runCommandForString("/usr/sbin/sysctl", "-n", "hw.memsize"));
                if (total > 0) {
                    cachedTotalMemoryBytes = total;
                    return total;
                }
            } catch (Throwable ignored) {}
        }

        long fallback = Runtime.getRuntime().maxMemory() * 2;
        return fallback > 0 ? fallback : (8L * 1024 * 1024 * 1024);
    }

    /**
     * Free physical RAM of the host machine in bytes.
     */
    public static long getFreePhysicalMemoryBytes() {
        try {
            var osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                long free = sunBean.getFreeMemorySize();
                if (free > 0) return free;
            }
        } catch (Throwable ignored) {}

        if (IS_LINUX) {
            long free = parseLinuxMeminfoAvailable();
            if (free > 0) return free;
        }

        return Runtime.getRuntime().freeMemory();
    }

    /**
     * Genuine physical RAM currently in use by the OS and running processes.
     */
    public static long getUsedPhysicalMemoryBytes() {
        long total = getTotalPhysicalMemoryBytes();
        long free = getFreePhysicalMemoryBytes();
        return Math.max(0, total - free);
    }

    private static long parseLinuxMeminfoTotal() {
        File meminfo = new File("/proc/meminfo");
        if (!meminfo.exists()) return -1;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(meminfo), StandardCharsets.US_ASCII), 1024)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("MemTotal:")) {
                    return parseMeminfoKb(line);
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static long parseLinuxMeminfoAvailable() {
        File meminfo = new File("/proc/meminfo");
        if (!meminfo.exists()) return -1;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(meminfo), StandardCharsets.US_ASCII), 1024)) {
            String line;
            long free = -1;
            long buffers = -1;
            long cached = -1;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("MemAvailable:")) {
                    return parseMeminfoKb(line); // Immediate early return on line ~3
                } else if (line.startsWith("MemFree:")) {
                    free = parseMeminfoKb(line);
                } else if (line.startsWith("Buffers:")) {
                    buffers = parseMeminfoKb(line);
                } else if (line.startsWith("Cached:")) {
                    cached = parseMeminfoKb(line);
                }
            }
            if (free > 0) {
                return free + Math.max(0, buffers) + Math.max(0, cached);
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static long parseMeminfoKb(String line) {
        int colon = line.indexOf(':');
        if (colon < 0) return 0;
        int start = colon + 1;
        while (start < line.length() && Character.isWhitespace(line.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < line.length() && Character.isDigit(line.charAt(end))) {
            end++;
        }
        if (start < end) {
            try {
                return Long.parseLong(line.substring(start, end)) * 1024L;
            } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    /**
     * Genuine host CPU load percent (0.0 to 100.0).
     */
    public static double getCpuLoadPercent() {
        try {
            var osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                double load = sunBean.getCpuLoad();
                if (load >= 0) return load * 100.0;
            }
        } catch (Throwable ignored) {}
        return 0.0;
    }

    private static volatile long lastMacRssQueryTime = 0;
    private static volatile long cachedMacRssBytes = 0;

    /**
     * Process-specific native Working Set (Physical RAM) in bytes.
     * On Windows: Returns WorkingSetSize from PSAPI to match Windows Task Manager's "Memory" column.
     * On Linux: Reads genuine resident set size (VmRSS) from /proc/self/status.
     * On macOS: Queries POSIX/BSD resident set size (RSS) to match Activity Monitor.
     * Returns -1 when resident memory cannot be measured.
     */
    public static long getProcessWorkingSetBytes() {
        if (IS_WIN) {
            try {
                com.sun.jna.platform.win32.WinNT.HANDLE proc = com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentProcess();
                WinPsapi.PROCESS_MEMORY_COUNTERS_EX counters = new WinPsapi.PROCESS_MEMORY_COUNTERS_EX();
                counters.cb = counters.size();
                if (WinPsapi.INSTANCE.GetProcessMemoryInfo(proc, counters, counters.cb)) {
                    // Windows Task Manager 'Memory' column displays physical WorkingSetSize
                    long ws = counters.WorkingSetSize != null ? counters.WorkingSetSize.longValue() : 0;
                    if (ws > 0) return ws;
                }
            } catch (Throwable ignored) {}
        } else if (IS_LINUX) {
            try {
                File status = new File("/proc/self/status");
                if (status.exists()) {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(status), StandardCharsets.US_ASCII), 1024)) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (line.startsWith("VmRSS:")) {
                                long bytes = parseMeminfoKb(line);
                                if (bytes > 0) return bytes;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        } else if (IS_MAC) {
            try {
                long now = System.currentTimeMillis();
                if (now - lastMacRssQueryTime < 1000 && cachedMacRssBytes > 0) {
                    return cachedMacRssBytes;
                }
                long pid = ProcessHandle.current().pid();
                int rssKb = runCommandForInt("ps", "-o", "rss=", "-p", String.valueOf(pid));
                if (rssKb > 0) {
                    cachedMacRssBytes = rssKb * 1024L;
                    lastMacRssQueryTime = now;
                    return cachedMacRssBytes;
                }
            } catch (Throwable ignored) {}
        }

        return -1;
    }

    public static long getProcessWorkingSetMB() {
        long bytes = getProcessWorkingSetBytes();
        long mb = bytes / (1024 * 1024);
        return bytes > 0 ? Math.max(1, mb) : -1;
    }

    private interface WinPsapi extends com.sun.jna.win32.StdCallLibrary {
        WinPsapi INSTANCE = com.sun.jna.Native.load("psapi", WinPsapi.class);

        class PROCESS_MEMORY_COUNTERS_EX extends com.sun.jna.Structure {
            public int cb;
            public int PageFaultCount;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T PeakWorkingSetSize;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T WorkingSetSize;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T QuotaPeakPagedPoolUsage;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T QuotaPagedPoolUsage;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T QuotaPeakNonPagedPoolUsage;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T QuotaNonPagedPoolUsage;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T PagefileUsage;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T PeakPagefileUsage;
            public com.sun.jna.platform.win32.BaseTSD.SIZE_T PrivateUsage;

            @Override
            protected java.util.List<String> getFieldOrder() {
                return java.util.Arrays.asList(
                        "cb", "PageFaultCount",
                        "PeakWorkingSetSize", "WorkingSetSize",
                        "QuotaPeakPagedPoolUsage", "QuotaPagedPoolUsage",
                        "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage",
                        "PagefileUsage", "PeakPagefileUsage", "PrivateUsage"
                );
            }
        }

        boolean GetProcessMemoryInfo(com.sun.jna.platform.win32.WinNT.HANDLE Process, PROCESS_MEMORY_COUNTERS_EX ppsmemCounters, int cb);
    }

    public static double getTotalMemoryGB() {
        return getTotalPhysicalMemoryBytes() / (1024.0 * 1024.0 * 1024.0);
    }

    public static double getUsedMemoryGB() {
        long total = getTotalPhysicalMemoryBytes();
        long free = getFreePhysicalMemoryBytes();
        return Math.max(0, total - free) / (1024.0 * 1024.0 * 1024.0);
    }
}
