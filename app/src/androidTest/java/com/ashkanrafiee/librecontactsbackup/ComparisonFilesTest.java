package com.ashkanrafiee.librecontactsbackup;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ComparisonFilesTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void onlyDisplayableManifestDatesReachComparison() {
        String valid = "2026-01-01T00:00:00.123456Z";
        assertEquals(valid, ComparisonFiles.displayableDate(valid));
        assertNull(ComparisonFiles.displayableDate(null));
        assertNull(ComparisonFiles.displayableDate("invalid"));
        assertNull(ComparisonFiles.displayableDate("+999999999-12-31T23:59:59Z"));
        assertNull(ComparisonFiles.displayableDate("-999999999-01-01T00:00:00Z"));
    }

    @Test public void exportsOpenWithRegularRestoreAndCannotBeReused() throws Exception {
        for (String password : new String[]{"", "test export"}) {
            File file = File.createTempFile("merged", ".lcb", context.getCacheDir());
            try {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    ComparisonFiles.writeArchive(context, new AndroidContactsSnapshot(), password.toCharArray(), out);
                }
                Uri uri = Uri.fromFile(file);
                assertEquals(!password.isEmpty(), BackupManager.isEncrypted(context, uri));
                try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)) {
                    try {
                        ComparisonFiles.requireEmpty(fd);
                        fail("Existing archive accepted for writing");
                    } catch (IOException expected) { }
                }
                assertEquals(0, BackupManager.resolveSnapshot(BackupManager.openArchive(context, uri,
                        password, (message, current, total) -> {})).getContactCount());
            } finally {
                file.delete();
            }
        }
    }

    @Test public void finalSizeIncludesEncryptionFraming() throws Exception {
        byte[] plain = new byte[32];
        byte[] framed = BackupManager.encryptArchive(plain, "test export");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        OutputStream limited = ComparisonFiles.bounded(bytes, plain.length);
        assertThrows(IOException.class, () -> limited.write(framed));
        assertEquals(0, bytes.size());
        limited.write(plain);
        assertThrows(IOException.class, () -> limited.write(0));
        assertArrayEquals(plain, bytes.toByteArray());
    }

    @Test public void invalidDestinationClearsPassword() throws Exception {
        char[] password = "test".toCharArray();
        try {
            ComparisonFiles.write(context, null, new AndroidContactsSnapshot(), password);
            fail("Missing destination accepted");
        } catch (IOException expected) {
            assertArrayEquals(new char[password.length], password);
        }
    }
}
