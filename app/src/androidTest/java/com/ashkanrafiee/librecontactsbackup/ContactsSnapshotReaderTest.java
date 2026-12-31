package com.ashkanrafiee.librecontactsbackup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.ContactsContract;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.librecontactsbackup.snapshot.ContactsSnapshotReader;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class ContactsSnapshotReaderTest {
    @Test public void comparisonAcceptsEmptyCursors() {
        assertEquals(0, ContactsSnapshotReader.readForComparison(context(null, false)).getContactCount());
    }

    @Test public void onlyComparisonRejectsNullCursors() {
        for (Uri uri : new Uri[] { ContactsContract.Contacts.CONTENT_URI,
                ContactsContract.RawContacts.CONTENT_URI, ContactsContract.Data.CONTENT_URI,
                ContactsContract.Groups.CONTENT_URI }) {
            Context context = context(uri, false);
            assertEquals(0, ContactsSnapshotReader.read(context).getContactCount());
            try {
                ContactsSnapshotReader.readForComparison(context);
                fail("Accepted null cursor for " + uri);
            } catch (IllegalStateException expected) {
                // Provider unavailable, not an empty table.
            }
        }
    }

    @Test public void comparisonPropagatesGroupQueryFailure() {
        Context context = context(ContactsContract.Groups.CONTENT_URI, true);
        assertEquals(0, ContactsSnapshotReader.readIdentities(context).getContactCount());
        assertEquals(0, ContactsSnapshotReader.read(context).getContactCount());
        try {
            ContactsSnapshotReader.readForComparison(context);
            fail("Ignored group query failure");
        } catch (SecurityException expected) {
            // Only the comparison must propagate this failure.
        }
    }

    private static Context context(Uri unavailable, boolean deny) {
        ContentResolver resolver = ContentResolver.wrap(new ContentProvider() {
            @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
                if (!uri.equals(unavailable)) return new MatrixCursor(projection);
                if (deny) throw new SecurityException();
                return null;
            }

            @Override public boolean onCreate() { return true; }
            @Override public String getType(Uri uri) { throw new UnsupportedOperationException(); }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
            @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
            @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
        });
        return new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
    }
}
