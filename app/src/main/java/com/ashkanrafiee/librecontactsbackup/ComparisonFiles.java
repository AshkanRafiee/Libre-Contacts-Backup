package com.ashkanrafiee.librecontactsbackup;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveWriter;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactsSnapshotReader;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimContactsReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

/** Worker-thread operations. Password arrays are consumed and cleared on return. */
final class ComparisonFiles {
    private ComparisonFiles() {}

    static AndroidContactsSnapshot read(Context context, Uri source, char[] password) throws Exception {
        try {
            if (source == null || !ContentResolver.SCHEME_CONTENT.equals(source.getScheme())) {
                throw new IOException("Expected a backup document");
            }
            return BackupManager.resolveSnapshot(BackupManager.openArchive(context, source,
                    password == null ? null : new String(password), (message, current, total) -> {}));
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    static AndroidContactsSnapshot phone(Context context) {
        AndroidContactsSnapshot snapshot = ContactsSnapshotReader.read(context);
        snapshot.simContacts.addAll(SimContactsReader.readSimContacts(context.getContentResolver()).contacts);
        return snapshot;
    }

    /** Destination must come directly from ACTION_CREATE_DOCUMENT. */
    static void write(Context context, Uri destination, AndroidContactsSnapshot snapshot,
                      char[] password) throws Exception {
        boolean started = false;
        try {
            if (destination == null || !DocumentsContract.isDocumentUri(context, destination)) {
                throw new IOException("Expected a new document");
            }
            // rw preserves existing bytes. Check the very same descriptor we write to.
            try (ParcelFileDescriptor file = context.getContentResolver().openFileDescriptor(destination, "rw")) {
                requireEmpty(file);
                started = true;
                try (OutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(file)) {
                    writeArchive(context, snapshot, password, out);
                }
            }
        } catch (Exception failure) {
            if (started) {
                try {
                    DocumentsContract.deleteDocument(context.getContentResolver(), destination);
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    static void requireEmpty(ParcelFileDescriptor file) throws IOException {
        if (file == null || file.getStatSize() != 0) {
            throw new IOException("Cannot verify an empty destination");
        }
    }

    static void writeArchive(Context context, AndroidContactsSnapshot snapshot, char[] password,
                             OutputStream out) throws Exception {
        if (password == null || password.length == 0) {
            BackupArchiveWriter.writeArchive(context, snapshot, out);
            return;
        }
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        BackupArchiveWriter.writeArchive(context, snapshot, zip);
        byte[] plain = zip.toByteArray();
        try {
            out.write(BackupManager.encryptArchive(plain, new String(password)));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }
}
