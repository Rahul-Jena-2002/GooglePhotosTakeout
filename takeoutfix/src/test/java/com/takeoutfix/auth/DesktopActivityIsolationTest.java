package com.takeoutfix.auth;

import com.takeoutfix.restore.SessionStatsService;
import com.takeoutfix.restore.RestoreTaskService;
import com.takeoutfix.shared.history.OperationHistoryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class DesktopActivityIsolationTest {
    @Test void guestRestoreCompletingAfterSignInStaysWithGuest(@TempDir Path home) throws Exception {
        String originalHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", home.toString());
            UserController.logout();
            Path guest = UserController.activityDirectory();
            var restore = new RestoreTaskService(null, null);
            var task = restore.createRestoreTask(home.resolve("source").toFile(), home.resolve("output").toFile(),
                    false, false, false, false);
            signIn("alice");
            Path alice = UserController.activityDirectory();
            restore.recordCompletion(3, 120, false, task).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertNotEquals(guest, alice);
            assertEquals(3, totals(guest).getTotalFiles());
            assertEquals(0, totals(alice).getTotalFiles());
            assertEquals(1, new OperationHistoryService(guest.resolve("operations_history.json").toFile()).loadRecords().size());
            assertTrue(new OperationHistoryService(alice.resolve("operations_history.json").toFile()).loadRecords().isEmpty());
        } finally {
            UserController.logout();
            System.setProperty("user.home", originalHome);
        }
    }

    @Test void completedRestoreRetainsItsStartingOwner(@TempDir Path home) throws Exception {
        String originalHome = System.getProperty("user.home");
        try {
            System.setProperty("user.home", home.toString());
            signIn("first");
            Path first = UserController.activityDirectory();
            var restore = new RestoreTaskService(null, null);
            var task = restore.createRestoreTask(home.resolve("source").toFile(), home.resolve("output").toFile(),
                    false, false, false, false);
            signIn("second");
            Path second = UserController.activityDirectory();
            restore.recordCompletion(3, 120, false, task).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(3, totals(first).getTotalFiles());
            assertEquals(0, totals(second).getTotalFiles());
            assertEquals(1, new OperationHistoryService(first.resolve("operations_history.json").toFile()).loadRecords().size());
            assertTrue(new OperationHistoryService(second.resolve("operations_history.json").toFile()).loadRecords().isEmpty());
        } finally {
            UserController.logout();
            System.setProperty("user.home", originalHome);
        }
    }

    @Test void switchingAccountAndSigningOutSelectSeparateActivity(@TempDir Path temp) {
        UserController.logout();
        try {
            Path guest = UserController.activityDirectory();
            signIn("alice");
            Path alice = UserController.activityDirectory();
            var first = totals(temp.resolve(alice.getFileName()));
            first.record(7, 100);
            signIn("bob");
            Path bob = UserController.activityDirectory();
            assertNotEquals(alice, bob);
            assertEquals(0, totals(temp.resolve(bob.getFileName())).getTotalFiles());
            UserController.logout();
            assertEquals(guest, UserController.activityDirectory());
            assertNotEquals(guest, alice);
            assertEquals(0, totals(temp.resolve(guest.getFileName())).getTotalFiles());
            signIn("alice");
            assertEquals(7, totals(temp.resolve(UserController.activityDirectory().getFileName())).getTotalFiles());
        } finally {
            UserController.logout();
        }
    }

    private static void signIn(String uid) {
        UserController.syncUser(Map.of("uid", uid, "email", uid + "@example.test", "idToken", "fixture"));
    }

    private static SessionStatsService totals(Path directory) {
        return SessionStatsService.forActivityDirectory(directory);
    }
}
