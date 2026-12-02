package com.takeoutfix.ui.fx;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DuplicateFinderDialogTest {
    @Test
    void findsExactMediaCopiesAcrossFolders(@TempDir Path folder) throws Exception {
        Path original = Files.writeString(folder.resolve("original.jpg"), "original");
        Path nested = Files.createDirectory(folder.resolve("nested"));
        Path copy = Files.writeString(nested.resolve("copy.jpeg"), "original");
        Path other = Files.writeString(folder.resolve("same-size.jpg"), "distinct");
        Files.writeString(folder.resolve("ignored.json"), "original");

        var results = DuplicateFinderDialog.findDuplicates(folder.toFile());

        assertEquals(1, results.size());
        assertEquals(Set.of(original, copy), Set.copyOf(results.getFirst()));
        assertEquals("original", Files.readString(original));
        assertEquals("original", Files.readString(copy));
        assertEquals("distinct", Files.readString(other));
    }
}
