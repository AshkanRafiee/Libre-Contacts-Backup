package com.ashkanrafiee.librecontactsbackup;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;

import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveReader;
import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveWriter;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactsSnapshotReader;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Date;
import java.util.function.Consumer;

/** Worker-thread operations. Password arrays are consumed and cleared on return. */
final class ComparisonFiles {
    private ComparisonFiles() {}

    static AndroidContactsSnapshot read(Context context, Uri source, char[] password) throws Exception {
        return read(context, source, password, null);
    }

    static AndroidContactsSnapshot read(Context context, Uri source, char[] password,
                                        Consumer<String> createdAt) throws Exception {
        try {
            if (source == null || !ContentResolver.SCHEME_CONTENT.equals(source.getScheme())) {
                throw new IOException("Expected a backup document");
            }
            BackupArchiveReader.ArchiveData archive = BackupManager.openArchive(context, source,
                    password == null ? null : new String(password), (message, current, total) -> {});
            AndroidContactsSnapshot snapshot = BackupManager.resolveSnapshot(archive);
            if (createdAt != null) {
                createdAt.accept(displayableDate(archive.manifest == null ? null : archive.manifest.createdAt));
            }
            return snapshot;
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    static String displayableDate(String date) {
        if (date == null) return null;
        try {
            Date.from(Instant.parse(date));
            return date;
        } catch (DateTimeParseException | IllegalArgumentException invalid) {
            return null;
        }
    }

    static AndroidContactsSnapshot phone(Context context) {
        return ContactsSnapshotReader.readForComparison(context);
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
        } catch (Exception | OutOfMemoryError failure) {
            if (started) {
                try {
                    DocumentsContract.deleteDocument(context.getContentResolver(), destination);
                } catch (Exception | OutOfMemoryError cleanup) {
                    if (!(failure instanceof OutOfMemoryError)) failure.addSuppressed(cleanup);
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
        // Count the final document, including ZIP metadata or encryption header and tag.
        out = bounded(out, BackupArchiveReader.MAX_RAW_SIZE);
        if (password == null || password.length == 0) {
            BackupArchiveWriter.writeMergedArchive(context, snapshot, out);
            return;
        }
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        BackupArchiveWriter.writeMergedArchive(context, snapshot, zip);
        byte[] plain = zip.toByteArray();
        try {
            out.write(BackupManager.encryptArchive(plain, new String(password)));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    static OutputStream bounded(OutputStream destination, long limit) {
        return new FilterOutputStream(destination) {
            private long remaining = limit;

            @Override public void write(int value) throws IOException {
                if (remaining == 0) throw new IOException("Merged file too large");
                out.write(value);
                remaining--;
            }

            @Override public void write(byte[] data, int offset, int length) throws IOException {
                if (length > remaining) throw new IOException("Merged file too large");
                out.write(data, offset, length);
                remaining -= length;
            }
        };
    }
}
