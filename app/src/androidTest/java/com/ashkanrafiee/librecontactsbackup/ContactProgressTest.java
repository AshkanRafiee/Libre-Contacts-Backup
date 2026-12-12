package com.ashkanrafiee.librecontactsbackup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.ContentProvider;
import android.content.ContentProviderOperation;
import android.content.ContentProviderResult;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveReader;
import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveWriter;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreCategory;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreOptions;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreResult;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimContact;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimRestoreDestination;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class ContactProgressTest {
    @Test
    public void archiveCountsCanonicalContactsOnceAndExcludesGroups() throws Exception {
        AndroidContactsSnapshot snapshot = new AndroidContactsSnapshot();
        snapshot.addContact(new AndroidContactSnapshot(1, "Device contact"));
        snapshot.addGroup(new AndroidContactsSnapshot.GroupSnapshot());
        snapshot.addSimContact(new SimContact("SIM contact", "5550100"));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        List<String> events = new ArrayList<>();
        BackupArchiveWriter.writeArchive(targetContext(), snapshot, bytes,
                (exported, total) -> events.add(exported + "/" + total));

        assertEquals(Arrays.asList("0/2", "1/2", "2/2"), events);
        BackupArchiveReader.ArchiveData archive = BackupArchiveReader.readArchive(
                new ByteArrayInputStream(bytes.toByteArray()));
        assertTrue(archive.checksumValid);
        assertEquals(1, archive.snapshot.getContactCount());
        assertEquals(1, archive.snapshot.getSimContactCount());
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    public void restoreCountsLegacyAndSkippedContactsAfterTheirOutcomes() throws Exception {
        BackupArchiveReader.ArchiveData archive = new BackupArchiveReader.ArchiveData();
        archive.isLegacy = true;
        archive.vcfContent = "BEGIN:VCARD\nVERSION:3.0\nFN:Legacy contact\nTEL:5550100\nEND:VCARD\n";
        AndroidContactsSnapshot snapshot = BackupManager.resolveSnapshot(archive);
        snapshot.addContact(new AndroidContactSnapshot(2, "Empty contact"));
        snapshot.addSimContact(new SimContact("Unselected SIM contact", "5550101"));

        List<String> events = new ArrayList<>();
        RestoreResult result = BackupManager.restoreWithOptions(fakeContactsContext(events), snapshot,
                RestoreOptions.of(RestoreCategory.CONTACT_INFO), recordingProgress(events));

        assertEquals(Arrays.asList("PREPARING", "0/2 restored 0", "device write", "1/2 restored 1",
                "2/2 restored 1", "FINALIZING"), events);
        assertEquals(1, result.contactsCreated);
        assertEquals(0, result.simContactsRead);
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    public void bothDestinationsCountOneSourceAfterSimWrite() {
        AndroidContactsSnapshot snapshot = new AndroidContactsSnapshot();
        snapshot.addSimContact(new SimContact("SIM contact", "5550100"));

        List<String> events = new ArrayList<>();
        RestoreResult result = BackupManager.restoreWithOptions(fakeContactsContext(events), snapshot,
                RestoreOptions.of(RestoreCategory.SIM_CONTACTS), SimRestoreDestination.BOTH,
                recordingProgress(events));

        assertEquals(Arrays.asList("PREPARING", "0/1 restored 0", "device write", "SIM write",
                "1/1 restored 1", "FINALIZING"), events);
        assertEquals(1, result.simContactsRestoredSim);
        assertEquals(1, result.simContactsRestoredDevice);
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    public void simCardFailuresAreCountedAfterDeviceFallback() {
        AndroidContactsSnapshot snapshot = new AndroidContactsSnapshot();
        snapshot.addSimContact(new SimContact("Name without number", ""));
        snapshot.addSimContact(new SimContact("", ""));

        List<String> events = new ArrayList<>();
        RestoreResult result = BackupManager.restoreWithOptions(fakeContactsContext(events), snapshot,
                RestoreOptions.of(RestoreCategory.SIM_CONTACTS), SimRestoreDestination.SIM_CARD,
                recordingProgress(events));

        assertEquals(Arrays.asList("PREPARING", "0/2 restored 0", "device write", "1/2 restored 1",
                "2/2 restored 1", "FINALIZING"), events);
        assertEquals(1, result.simContactsRestoredDevice);
        assertEquals(1, result.simRestoreFailed);
    }

    private static Context targetContext() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private static BackupManager.RestoreProgress recordingProgress(List<String> events) {
        return new BackupManager.RestoreProgress() {
            @Override
            public void update(String message, int current, int total) {}

            @Override
            public void phase(Phase phase) {
                events.add(phase.name());
            }

            @Override
            public void records(int processed, int total, int restored) {
                events.add(processed + "/" + total + " restored " + restored);
            }
        };
    }

    private static Context fakeContactsContext(List<String> events) {
        ContentResolver resolver = ContentResolver.wrap(new ContentProvider() {
            @Override
            public ContentProviderResult[] applyBatch(String authority, ArrayList<ContentProviderOperation> operations) {
                events.add("device write");
                ContentProviderResult[] results = new ContentProviderResult[operations.size()];
                results[0] = new ContentProviderResult(Uri.withAppendedPath(ContactsContract.RawContacts.CONTENT_URI, "1"));
                return results;
            }

            @Override
            public Uri insert(Uri uri, ContentValues values) {
                events.add("SIM write");
                return Uri.withAppendedPath(uri, "1");
            }

            @Override
            public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
                return null;
            }

            @Override public boolean onCreate() { return true; }
            @Override public String getType(Uri uri) { throw new UnsupportedOperationException(); }
            @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
        });
        return new ContextWrapper(targetContext()) {
            @Override
            public ContentResolver getContentResolver() {
                return resolver;
            }
        };
    }
}
