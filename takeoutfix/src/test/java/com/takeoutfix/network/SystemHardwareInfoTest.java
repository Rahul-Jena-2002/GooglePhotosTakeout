package com.takeoutfix.network;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class SystemHardwareInfoTest {
    @Test
    void readsOnlyReportedGraphicsModels() {
        var adapters = SystemHardwareInfo.parseMacGraphics("""
                {"SPDisplaysDataType":[{"sppci_model":"Apple M2"},{"spdisplays_ndrvs":[]}]}
                """);
        assertEquals(java.util.List.of("Apple M2"), adapters);
        assertTrue(SystemHardwareInfo.parseMacGraphics("unavailable").isEmpty());
        assertEquals(java.util.List.of("Integrated GPU", "Discrete GPU"),
                SystemHardwareInfo.parseLinuxGraphics(java.util.List.of("00:02.0 VGA compatible controller: Integrated GPU",
                        "01:00.0 3D controller: Discrete GPU", "01:00.1 Audio device: HDMI")));
    }

    @Test
    public void formatsAvailableMemoryModulesWithoutInventingMissingValues() {
        assertEquals("Samsung · 7467 MHz configured, Unknown manufacturer · 3200 MHz configured, Other",
                SystemHardwareInfo.formatMemoryModules(java.util.List.of(
                        "Samsung|7467", "Samsung|7467", "unknown|3200", "Other|0", "bad input", "|")));
        assertEquals("8 GiB installed · Samsung · 7467 MHz configured",
                SystemHardwareInfo.formatMemoryModules(java.util.List.of("Samsung|7467|4294967296", "Samsung|7467|4294967296")));
        assertEquals("", SystemHardwareInfo.formatMemoryModules(java.util.List.of("unknown|0", "|")));
    }

    @Test
    public void testDirectPowershellProcess() throws Exception {
        // Brief pause for background detection
        Thread.sleep(800);

        int cores = SystemHardwareInfo.getPhysicalCores();
        int threads = SystemHardwareInfo.getLogicalProcessors();
        double totalRam = SystemHardwareInfo.getTotalMemoryGB();
        double usedRam = SystemHardwareInfo.getUsedMemoryGB();

        long processWsMb = SystemHardwareInfo.getProcessWorkingSetMB();
        assertNotNull(SystemHardwareInfo.getMemoryModuleSummary());

        System.out.println("SystemHardwareInfo: Cores=" + cores
                + ", Threads=" + threads
                + ", CPU=" + SystemHardwareInfo.getCpuName()
                + ", Process Working Set=" + processWsMb + " MB"
                + ", System RAM=" + String.format("%.2f GB / %.2f GB", usedRam, totalRam));

        assertTrue(cores == -1 || cores > 0, "Physical cores must be positive or unavailable");
        assertTrue(threads > 0, "Logical processors must be positive");
        assertTrue(totalRam > 0, "Total RAM must be > 0");
        assertTrue(processWsMb == -1 || processWsMb > 0, "Resident memory must be positive or unavailable");
    }
}
