package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateDownloadFlowTest {
    @Test
    void sizesAreDescribedInReadableUnits() {
        assertEquals("512 B", UpdateDownloadFlow.describeSize(512));
        assertEquals("100 KB", UpdateDownloadFlow.describeSize(100 * 1024));
        assertEquals("1.5 MB", UpdateDownloadFlow.describeSize((long) (1.5 * 1024 * 1024)));
        assertEquals("182.0 MB", UpdateDownloadFlow.describeSize(182L * 1024 * 1024));
    }

    @Test
    void installersGoToAnExistingFolder() {
        assertTrue(Files.isDirectory(UpdateDownloadFlow.downloadDirectory()));
    }
}
