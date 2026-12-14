package com.takeoutfix.ui.fx;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RestoreLogPrivacyTest {
    @Test
    void restoreFailureOmitsPrivateDetails() {
        var failure = new IOException("C:\\private\\holiday.jpg?token=example");
        assertEquals(TakeoutRestoreView.restoreFailureMessage(null),
                TakeoutRestoreView.restoreFailureMessage(failure));
        assertFalse(TakeoutRestoreView.restoreFailureMessage(failure).contains("private"));
    }

    @Test
    void fileNamesCannotInsertExtraLogLines() {
        var entry = new RestoreLogPanel.LogEntry("WARN", "旅行.jpg\r\n[INFO] next\u2028line");
        assertEquals("旅行.jpg [INFO] next line", entry.message);
        assertEquals(1, entry.toString().lines().count());
    }
}
