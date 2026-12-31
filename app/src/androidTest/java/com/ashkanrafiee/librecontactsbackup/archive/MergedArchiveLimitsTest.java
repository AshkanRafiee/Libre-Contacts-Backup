package com.ashkanrafiee.librecontactsbackup.archive;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class MergedArchiveLimitsTest {
    @Test public void mergedEntriesMustFitBothRestoreLimits() throws IOException {
        int entry = (int) BackupArchiveReader.MAX_ENTRY_SIZE;
        long total = BackupArchiveReader.MAX_TOTAL_SIZE;
        assertEquals(total, BackupArchiveWriter.checkMergedEntry(total - entry, entry));
        assertThrows(IOException.class, () -> BackupArchiveWriter.checkMergedEntry(0, entry + 1));
        assertThrows(IOException.class, () -> BackupArchiveWriter.checkMergedEntry(total, 1));
    }
}
