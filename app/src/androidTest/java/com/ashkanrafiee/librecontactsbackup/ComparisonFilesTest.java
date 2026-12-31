package com.ashkanrafiee.librecontactsbackup;

import android.content.Context;
import android.content.ContentValues;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactComparison;
import com.ashkanrafiee.librecontactsbackup.snapshot.SnapshotSelection;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import java.io.OutputStream;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ComparisonFilesTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test @SdkSuppress(minSdkVersion = 29)
    public void encryptedSubsetMergeReopensWithDateAndRejectsWrongPasswordAndCorruption() throws Exception {
        AndroidContactsSnapshot older = new AndroidContactsSnapshot(), newer = new AndroidContactsSnapshot();
        older.addContact(new AndroidContactSnapshot(1, "Selected"));
        older.addContact(new AndroidContactSnapshot(2, "Skipped"));
        newer.addContact(new AndroidContactSnapshot(1, "Kept"));
        AndroidContactSnapshot missing = ContactComparison.compare(older, newer).get(0).before;
        AndroidContactsSnapshot merged = SnapshotSelection.merge(newer, older, Collections.singletonList(missing));
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, "comparison-test.lcb.enc");
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        try {
            try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                ComparisonFiles.writeArchive(context, merged, "test password".toCharArray(), out);
            }
            assertTrue(BackupManager.isEncrypted(context, uri));
            char[] wrong = "incorrect".toCharArray();
            try {
                ComparisonFiles.read(context, uri, wrong);
                fail("Wrong password accepted");
            } catch (javax.crypto.BadPaddingException expected) { }
            assertArrayEquals(new char[wrong.length], wrong);
            AtomicReference<String> date = new AtomicReference<>();
            AndroidContactsSnapshot reopened = ComparisonFiles.read(context, uri, "test password".toCharArray(), date::set);
            assertNotNull(date.get());
            assertEquals(2, reopened.contacts.size());
            assertEquals("Kept", reopened.contacts.get(0).displayName);
            assertEquals("Selected", reopened.contacts.get(1).displayName);
            try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt")) {
                out.write(new byte[]{1, 2, 3});
            }
            try {
                ComparisonFiles.read(context, uri, null);
                fail("Corrupt file accepted");
            } catch (IOException expected) { }
        } finally {
            context.getContentResolver().delete(uri, null, null);
        }
    }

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
                        password, null)).getContactCount());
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
