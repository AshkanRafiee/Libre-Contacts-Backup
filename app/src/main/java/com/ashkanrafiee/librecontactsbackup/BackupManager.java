package com.ashkanrafiee.librecontactsbackup;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;
import android.provider.DocumentsContract;
import android.util.Base64;
import android.util.Log;

import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveReader;
import com.ashkanrafiee.librecontactsbackup.archive.BackupArchiveWriter;
import com.ashkanrafiee.librecontactsbackup.archive.ContactsSnapshotRestorer;
import com.ashkanrafiee.librecontactsbackup.export.NormalizedCsvExporter;
import com.ashkanrafiee.librecontactsbackup.export.VCardExporter;
import com.ashkanrafiee.librecontactsbackup.export.VCardImporter;
import com.ashkanrafiee.librecontactsbackup.retention.RetentionDecider;
import com.ashkanrafiee.librecontactsbackup.retention.RetentionPolicy;
import com.ashkanrafiee.librecontactsbackup.retention.StoredBackup;
import com.ashkanrafiee.librecontactsbackup.snapshot.AndroidContactsSnapshot;
import com.ashkanrafiee.librecontactsbackup.snapshot.ContactsSnapshotReader;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreOptions;
import com.ashkanrafiee.librecontactsbackup.snapshot.RestoreResult;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimContact;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimContactsReader;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimRestoreDestination;
import com.ashkanrafiee.librecontactsbackup.snapshot.SimTarget;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

/**
 * Coordination layer for backup and restore operations.
 *
 * Architecture:
 *   Android Contacts Provider → ContactsSnapshotReader → AndroidContactsSnapshot
 *   AndroidContactsSnapshot → BackupArchiveWriter → .lcb archive
 *   .lcb archive → BackupArchiveReader → AndroidContactsSnapshot
 *   AndroidContactsSnapshot → ContactsSnapshotRestorer → Android Contacts Provider
 *
 * The .lcb archive contains:
 *   manifest.json        (versioned manifest with checksums)
 *   android-contacts.json (canonical lossless snapshot)
 *   contacts.vcf          (derived VCF for interoperability)
 *   contacts.json         (derived normalized JSON)
 *   contacts.csv          (derived CSV)
 *
 * VCF, JSON, and CSV are derived export formats.
 * The canonical backup representation is android-contacts.json.
 *
 * Legacy .lcb files (schemaVersion < 2) are detected and handled
 * via best-effort migration through VCF import.
 */
public final class BackupManager {
    private static final String PREFS = "librecontacts", KEY_URI = "folder", KEY_ALIAS = "LibreContactsPasswordKey";
    // v1 archives (pre-2.3.0) never stored their PBKDF2 iteration count, which is why
    // restoring one requires guessing between the current and legacy counts (see
    // decryptArchive). v2 archives store it explicitly right after the magic bytes, so
    // any future change to KEY_DERIVATION_ITERATIONS never breaks restoring an archive
    // written by this or a later version again — the count travels with the file.
    private static final byte[] MAGIC = "LIBRECB1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MAGIC_V2 = "LIBRECB2".getBytes(StandardCharsets.US_ASCII);

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
    public static String folder(Context c) { return prefs(c).getString(KEY_URI, ""); }

    public static RetentionPolicy retentionPolicy(Context c) {
        SharedPreferences p = prefs(c);
        boolean periodic = "periodic".equals(p.getString("retentionMode", "simple"));
        return new RetentionPolicy(periodic ? RetentionPolicy.Mode.PERIODIC : RetentionPolicy.Mode.SIMPLE,
                p.getInt("keep", RetentionPolicy.DEFAULT_KEEP),
                p.getInt("keepDaily", RetentionPolicy.DEFAULT_DAILY),
                p.getInt("keepWeekly", RetentionPolicy.DEFAULT_WEEKLY),
                p.getInt("keepMonthly", RetentionPolicy.DEFAULT_MONTHLY));
    }

    public static void saveRetentionPolicy(Context c, RetentionPolicy policy) {
        prefs(c).edit()
                .putString("retentionMode", policy.mode == RetentionPolicy.Mode.PERIODIC ? "periodic" : "simple")
                .putInt("keep", policy.simpleKeep)
                .putInt("keepDaily", policy.dailyKeep)
                .putInt("keepWeekly", policy.weeklyKeep)
                .putInt("keepMonthly", policy.monthlyKeep)
                .apply();
    }

    public static String folderLabel(Context c) {
        String value = folder(c); if (value.isEmpty()) return c.getString(R.string.folder_not_selected);
        try {
            Uri tree = Uri.parse(value); Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor cursor = c.getContentResolver().query(document, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
            }
        } catch (Exception ignored) { }
        String id = Uri.decode(Uri.parse(value).getPath()); if (id == null) return c.getString(R.string.folder_selected_generic); int colon = id.lastIndexOf(':'); if (colon >= 0) id = id.substring(colon + 1); int slash = id.lastIndexOf('/'); return slash >= 0 ? id.substring(slash + 1) : id;
    }

    /**
     * Runs a lossless backup: reads all contacts from the provider into
     * a snapshot, then writes the .lcb archive with canonical + derived formats.
     */
    /** Whether a backup succeeded, alongside its display message — kept separate so callers never have to infer success from message text. */
    public static final class BackupOutcome {
        public final boolean success;
        final String notificationCategory;
        public final String message;
        public BackupOutcome(boolean success, String message) {
            this(success, message, false);
        }
        BackupOutcome(boolean success, String message, boolean warning) {
            this.success = success;
            this.notificationCategory = !success ? NotificationSettings.ERROR
                    : warning ? NotificationSettings.WARNING : NotificationSettings.SUCCESS;
            this.message = message;
        }
    }

    // Only one backup in flight at a time: the archive display name is derived
    // from the current minute, retention trims against the folder's live
    // children, and the outcome is written to prefs, so two overlapping runs
    // (a scheduled run colliding with a manual one, or two alarms after the
    // process was killed and restarted) would step on each other. Manual runs
    // are also guarded by the dashboard's active operation; this flag is the
    // process-wide backstop covering every entry point.
    private static final AtomicBoolean runInFlight = new AtomicBoolean(false);

    public static BackupOutcome runBackup(Context c, boolean notify) { return runBackup(c, notify, false); }

    /**
     * @param boundedSimRead bounds the SIM phonebook step to a few seconds —
     *   used by scheduled runs, which live in a short alarm window. A manual
     *   "Back up now" keeps the unbounded SIM read so nothing is silently
     *   dropped when the user is waiting for the result.
     */
    public static BackupOutcome runBackup(Context c, boolean notify, boolean boundedSimRead) {
        return runBackup(c, notify, boundedSimRead, null);
    }

    @FunctionalInterface
    public interface BackupProgress {
        /**
         * Runs on the backup thread with zero and the combined device/SIM total,
         * then once after each canonical contact record is serialized. Reaching
         * the total leaves archive generation and saving still in progress.
         */
        void update(int exported, int total);
    }

    public static BackupOutcome runBackup(Context c, boolean notify, boolean boundedSimRead,
                                          BackupProgress progress) {
        if (!runInFlight.compareAndSet(false, true)) {
            Log.w("LibreContactsBackup", "Skipping a backup run because another one is already in progress");
            String busy = c.getString(R.string.backup_already_running);
            // Recorded so a scheduled run colliding with a manual one leaves
            // proof instead of silence; the still-running first run overwrites
            // this with its own outcome when it finishes.
            recordLastRun(c, false, busy);
            return new BackupOutcome(false, busy);
        }
        try { return doRunBackup(c, notify, boundedSimRead, progress); }
        finally { runInFlight.set(false); }
    }

    private static BackupOutcome doRunBackup(Context c, boolean notify, boolean boundedSimRead,
                                             BackupProgress progress) {
        try {
            if (folder(c).isEmpty()) {
                String message = c.getString(R.string.error_choose_folder_first);
                recordLastRun(c, false, message);
                return new BackupOutcome(false, message);
            }
            Uri tree = Uri.parse(folder(c));

            // Step 1: Read lossless snapshot from provider
            AndroidContactsSnapshot snapshot = ContactsSnapshotReader.read(c);
            // Capture the SIM card phonebook (best-effort) so every backup
            // carries the SIM contacts as a separate, additive part. A device
            // with no SIM or a non-exposed provider simply yields zero entries.
            boolean simUnavailable = false;
            try {
                SimContactsReader.Result sim = boundedSimRead
                        ? readSimContactsBounded(c.getContentResolver())
                        : SimContactsReader.readSimContacts(c.getContentResolver());
                simUnavailable = !sim.providerAvailable;
                for (SimContact simContact : sim.contacts) snapshot.addSimContact(simContact);
            } catch (Exception e) {
                Log.w("LibreContactsBackup", "SIM phonebook capture failed; continuing without it", e);
                simUnavailable = true;
            }

            // Step 2: Write .lcb archive
            String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
            boolean encrypted = prefs(c).getBoolean("encrypted", false);
            String password = encrypted ? loadEncryptionPassword(c) : null;
            if (encrypted && (password == null || password.isEmpty())) {
                String message = c.getString(R.string.error_set_password_first);
                recordLastRun(c, false, message);
                return new BackupOutcome(false, message);
            }

            ByteArrayOutputStream zipOutput = new ByteArrayOutputStream();
            BackupArchiveWriter.writeArchive(c, snapshot, zipOutput, progress == null ? null : progress::update);
            byte[] archive = zipOutput.toByteArray();
            if (encrypted) archive = encryptArchive(archive, password);

            String fileSuffix = encrypted ? ".lcb.enc" : ".lcb";
            String fileBase = findUniqueBase(c, tree, "librecontacts_" + stamp);
            saveToFolder(c, tree, fileBase + fileSuffix, archive);
            // The backup itself is already safely written at this point — a
            // failure trimming old backups afterward must not turn a
            // successful backup into a reported failure.
            // The just-written set is always kept: if the system clock moved
            // backward its stamp can look older than existing backups, and a
            // pure newest-N decision would otherwise delete it immediately.
            try {
                trim(c, tree, fileBase);
            } catch (Exception e) {
                Log.w("LibreContactsBackup", "Failed to trim old backups", e);
            }
            prefs(c).edit().putLong("last", System.currentTimeMillis()).apply();

            String message = savedContactsMessage(c, snapshot.getContactCount());
            if (snapshot.getSimContactCount() > 0) {
                String simPart = c.getResources().getQuantityString(
                        R.plurals.sim_contacts_count, snapshot.getSimContactCount(), snapshot.getSimContactCount());
                message += " · " + simPart;
            }
            if (simUnavailable) message += " · " + c.getString(R.string.sim_backup_unavailable);
            if (notify) MainActivity.notice(c, c.getString(R.string.notice_backup_complete_title), message);
            recordLastRun(c, true, message);
            return new BackupOutcome(true, message, simUnavailable);
        } catch (Exception e) {
            String message = c.getString(R.string.backup_failed_prefix, e.getMessage());
            recordLastRun(c, false, message);
            if (notify) MainActivity.notice(c, c.getString(R.string.notice_backup_failed_title), e.getMessage());
            return new BackupOutcome(false, message);
        }
    }

    // SIM phonebook reads can block for a long time inside some OEM providers
    // (an ICC/RIL round-trip that can take tens of seconds or hang outright).
    // A scheduled backup runs inside an alarm broadcast with only a short
    // execution window, so the SIM step is kept best-effort and time-bounded:
    // if it does not answer in time, the backup proceeds with the device
    // contacts only rather than being killed before it writes anything.
    // The pool is cached (so one hung read can never poison future runs) and
    // daemon-threaded (so a hung provider read cannot keep the process alive).
    private static final ExecutorService SIM_READER = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "lcb-sim-read");
        t.setDaemon(true);
        return t;
    });
    private static final long SIM_READ_TIMEOUT_MS = 10_000;

    private static SimContactsReader.Result readSimContactsBounded(ContentResolver resolver) {
        Future<SimContactsReader.Result> future = SIM_READER.submit(() -> SimContactsReader.readSimContacts(resolver));
        try {
            return future.get(SIM_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            Log.w("LibreContactsBackup", "SIM phonebook read did not finish within " + SIM_READ_TIMEOUT_MS + "ms; continuing without SIM contacts");
            return new SimContactsReader.Result(false);
        } catch (Exception e) {
            future.cancel(true);
            Log.w("LibreContactsBackup", "SIM phonebook read failed; continuing without SIM contacts", e);
            return new SimContactsReader.Result(false);
        }
    }

    /**
     * Runs the whole scheduled backup pipeline on the caller's thread.
     *
     * The next occurrence is re-armed <em>first</em>, so a run that is later
     * killed by the system (broadcast timeout, low-memory, OEM aggressor)
     * cannot take the schedule down with it — the freshly installed alarm
     * still fires again next time. Then the folder and permission are
     * re-checked (called from the receiver's background thread, since the
     * folder-accessibility query may block on the DocumentsProvider) and the
     * outcome is recorded and surfaced in a notification.
     */
    public static void executeScheduledRun(Context c) {
        AlarmScheduler.scheduleNext(c);

        List<String> issues = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        String folder = folder(c);
        if (folder.isEmpty()) { issues.add(c.getString(R.string.issue_folder_not_configured)); actions.add("folder_missing"); }
        else if (!isFolderAccessible(c, folder)) { issues.add(c.getString(R.string.issue_folder_not_accessible)); actions.add("folder_revoked"); }
        if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { issues.add(c.getString(R.string.issue_permission_not_granted)); actions.add("permission_missing"); }

        if (!issues.isEmpty()) {
            String message = c.getString(R.string.scheduled_backup_skipped, String.join(", ", issues));
            recordLastRun(c, false, message);
            MainActivity.showScheduledNotification(c, message, NotificationSettings.ERROR, String.join(",", actions));
            return;
        }

        BackupOutcome outcome = runBackup(c, false, true);
        MainActivity.showScheduledNotification(c, outcome.message, outcome.notificationCategory, null);
    }

    /** Records that an alarm delivery reached the app, before any slow work runs.
     *  Committed synchronously so a kill later in the run still leaves proof
     *  that the alarm was delivered. Never overwrites the outcome keys. */
    public static void recordScheduleAttempt(Context c) {
        boolean written = prefs(c).edit().putLong("lastAttempt", System.currentTimeMillis()).commit();
        if (!written) Log.w("LibreContactsBackup", "Failed to persist the scheduled attempt");
    }

    /** Records the outcome of the most recent run so the app can surface it to the user. */
    private static void recordLastRun(Context c, boolean success, String message) {
        // Committed synchronously (not apply()): a scheduled run is usually the
        // last thing the process does before it is killed, so the status must be
        // on disk before the process can be torn down — apply()'s async flush can
        // be lost in exactly that window.
        boolean written = prefs(c).edit().putLong("lastRun", System.currentTimeMillis())
                .putBoolean("lastRunSuccess", success)
                .putString("lastRunMessage", message == null ? "" : message)
                .commit();
        if (!written) Log.w("LibreContactsBackup", "Failed to persist the last run outcome");
    }

    /** Whether the picked folder still answers its own root document. */
    private static boolean isFolderAccessible(Context c, String folder) {
        try {
            Uri tree = Uri.parse(folder);
            Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor cursor = c.getContentResolver().query(document,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                return cursor != null && cursor.moveToFirst();
            }
        } catch (Exception e) { return false; }
    }

    private static String savedContactsMessage(Context c, int contactCount) {
        String contactsPart = c.getResources().getQuantityString(R.plurals.contacts_count, contactCount, contactCount);
        return c.getString(R.string.saved_contacts_message, contactsPart);
    }

    /**
     * Opens, decrypts, and decodes a .lcb backup file, without restoring
     * anything, so callers can analyze the backup and let the user choose
     * restore categories before any restore actually runs.
     */
    public static BackupArchiveReader.ArchiveData openArchive(Context c, Uri file, String password,
                                                               RestoreProgress progress) throws Exception {
        if (progress == null) progress = (message, current, total) -> {};
        progress.phase(RestoreProgress.Phase.PREPARING);
        progress.update("Opening backup", 0, 0);
        byte[] data;
        try (InputStream in = c.getContentResolver().openInputStream(file)) {
            data = readAll(in);
        }

        progress.update("Decrypting backup", 0, 0);
        data = decryptArchive(data, password);

        progress.update("Reading archive", 0, 0);
        BackupArchiveReader.ArchiveData archiveData;
        try (InputStream zipIn = new ByteArrayInputStream(data)) {
            archiveData = BackupArchiveReader.readArchive(zipIn);
        }

        if (!archiveData.checksumValid) {
            throw new IOException("Backup integrity check failed: checksums do not match");
        }
        return archiveData;
    }

    /**
     * Resolves an opened archive (new lossless format or legacy VCF-only
     * format) into a restorable snapshot. Never mutates the archive.
     */
    public static AndroidContactsSnapshot resolveSnapshot(BackupArchiveReader.ArchiveData archiveData) throws Exception {
        if (archiveData.isLegacy) {
            if (archiveData.vcfContent == null || archiveData.vcfContent.isEmpty()) {
                throw new IOException("No VCF content found in backup");
            }
            AndroidContactsSnapshot snapshot = VCardImporter.importVcf(archiveData.vcfContent);
            if (snapshot.getContactCount() == 0) {
                throw new IOException("No contacts found in backup");
            }
            return snapshot;
        } else if (archiveData.isLossless() && archiveData.snapshot != null) {
            return archiveData.snapshot;
        } else {
            throw new IOException("Invalid backup format");
        }
    }

    /**
     * Restores only the categories selected in {@code options} from an
     * already-opened/decoded snapshot. The snapshot (and the .lcb it came
     * from) is never modified — the same snapshot can be restored again
     * later with a different selection.
     */
    public static RestoreResult restoreWithOptions(Context c, AndroidContactsSnapshot snapshot,
                                                    RestoreOptions options, RestoreProgress progress) {
        return restoreWithOptions(c, snapshot, options, SimRestoreDestination.DEVICE, progress);
    }

    /**
     * As {@link #restoreWithOptions(Context, AndroidContactsSnapshot, RestoreOptions, RestoreProgress)}
     * but with an explicit {@link SimRestoreDestination} for the backup's SIM
     * card entries (used when the user picked a SIM destination in the
     * restore-selection dialog).
     */
    public static RestoreResult restoreWithOptions(Context c, AndroidContactsSnapshot snapshot,
                                                    RestoreOptions options, SimRestoreDestination simDestination,
                                                    RestoreProgress progress) {
        return restoreWithOptions(c, snapshot, options, simDestination, SimTarget.ORIGINAL_CARDS, progress);
    }

    /**
     * As {@link #restoreWithOptions(Context, AndroidContactsSnapshot, RestoreOptions, SimRestoreDestination, RestoreProgress)}
     * but with an explicit SIM target card: {@link SimTarget#ORIGINAL_CARDS}
     * keeps each entry on the card it was captured from, while a concrete
     * subscription id redirects every SIM entry to that single card (for
     * moving contacts onto a newly acquired SIM).
     */
    public static RestoreResult restoreWithOptions(Context c, AndroidContactsSnapshot snapshot,
                                                    RestoreOptions options, SimRestoreDestination simDestination,
                                                    int targetSubId, RestoreProgress progress) {
        return ContactsSnapshotRestorer.restore(c, snapshot, options, simDestination, targetSubId, progress);
    }

    // ============================================================
    // Manual Export (derived formats only - not for backup)
    // ============================================================

    /**
     * Writes a manual export in the requested format ("csv" or "vcf").
     * These are derived export formats, not the canonical backup.
     */
    public static void writeManualExport(Context c, Uri destination, String format) throws Exception {
        AndroidContactsSnapshot snapshot = ContactsSnapshotReader.read(c);
        String value;

        // Said out loud rather than falling through to a default, so a format
        // this method doesn't write is reported instead of being written as a
        // CSV under another format's name.
        if (format.equals("vcf")) {
            value = VCardExporter.exportVcf(snapshot);
        } else if (format.equals("csv")) {
            value = NormalizedCsvExporter.exportCsv(snapshot);
        } else {
            throw new IllegalArgumentException("Unsupported manual export format: " + format);
        }

        try (OutputStream out = c.getContentResolver().openOutputStream(destination)) {
            if (out == null) throw new IOException(c.getString(R.string.error_cannot_open_export_destination));
            out.write(value.getBytes(StandardCharsets.UTF_8));
        }
        MainActivity.notice(c, c.getString(R.string.notice_manual_export_complete_title), savedContactsMessage(c, snapshot.getContactCount()));
    }

    // ============================================================
    // Encryption (preserved from original implementation)
    // ============================================================

    public static void saveEncryptionPassword(Context c, String password) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, key()); byte[] iv = cipher.getIV();
        byte[] passwordBytes = password.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] encrypted = cipher.doFinal(passwordBytes); ByteArrayOutputStream data = new ByteArrayOutputStream(); data.write(iv); data.write(encrypted);
            prefs(c).edit().putString("password", Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP)).apply();
        } finally {
            Arrays.fill(passwordBytes, (byte) 0);
        }
    }

    public static void clearEncryptionPassword(Context c) {
        prefs(c).edit().remove("password").apply();
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
            if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS);
        } catch (Exception ignored) {
        }
    }

    private static String loadEncryptionPassword(Context c) throws Exception {
        String encoded = prefs(c).getString("password", ""); if (encoded.isEmpty()) return null; byte[] data = Base64.decode(encoded, Base64.DEFAULT);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, data, 0, 12)); return new String(cipher.doFinal(data, 12, data.length - 12), StandardCharsets.UTF_8);
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        if (!store.containsAlias(KEY_ALIAS)) { KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"); generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()); generator.generateKey(); }
        return ((KeyStore.SecretKeyEntry) store.getEntry(KEY_ALIAS, null)).getSecretKey();
    }

    // Writes the current, self-describing (v2) format: MAGIC_V2 + iterations(4 bytes,
    // big-endian) + salt(16) + iv(12) + ciphertext. The header (everything before the
    // ciphertext) is bound in as AEAD associated data, so tampering with the magic,
    // iteration count, salt, or iv is caught by GCM's own authentication tag rather
    // than just happening to derive a key that doesn't decrypt — the same guarantee
    // the ciphertext itself already had.
    static byte[] encryptArchive(byte[] input, String password) throws Exception {
        byte[] salt = new byte[16], iv = new byte[12]; SecureRandom random = new SecureRandom(); random.nextBytes(salt); random.nextBytes(iv);
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        header.write(MAGIC_V2); header.write(intToBytes(KEY_DERIVATION_ITERATIONS)); header.write(salt); header.write(iv);
        byte[] headerBytes = header.toByteArray();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt, KEY_DERIVATION_ITERATIONS), new GCMParameterSpec(128, iv));
        cipher.updateAAD(headerBytes);
        byte[] encrypted = cipher.doFinal(input);
        ByteArrayOutputStream output = new ByteArrayOutputStream(); output.write(headerBytes); output.write(encrypted); return output.toByteArray();
    }

    // v1 archives (pre-2.3.0) never stored their iteration count, so restoring one means
    // trying the current count first and falling back to the one legacy value every such
    // archive could have used; AES-GCM authenticates the ciphertext, so deriving the
    // wrong key from the wrong count always fails loudly with AEADBadTagException rather
    // than silently returning garbage, which is what makes trying both safe. v2 archives
    // just read the count they were actually written with — no guessing.
    private static byte[] decryptArchive(byte[] input, String password) throws Exception {
        if (input.length >= MAGIC_V2.length + 4 + 28 && Arrays.equals(Arrays.copyOf(input, MAGIC_V2.length), MAGIC_V2)) {
            if (password == null || password.isEmpty()) throw new SecurityException("Password required");
            int headerEnd = MAGIC_V2.length + 4 + 28;
            byte[] headerBytes = Arrays.copyOf(input, headerEnd);
            int iterations = bytesToInt(input, MAGIC_V2.length);
            if (iterations < MIN_KEY_DERIVATION_ITERATIONS || iterations > MAX_KEY_DERIVATION_ITERATIONS) throw new SecurityException("Unreasonable key derivation cost");
            byte[] salt = Arrays.copyOfRange(input, MAGIC_V2.length + 4, MAGIC_V2.length + 20);
            byte[] iv = Arrays.copyOfRange(input, MAGIC_V2.length + 20, headerEnd);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt, iterations), new GCMParameterSpec(128, iv));
            cipher.updateAAD(headerBytes);
            return cipher.doFinal(input, headerEnd, input.length - headerEnd);
        }
        if (input.length < MAGIC.length + 28 || !Arrays.equals(Arrays.copyOf(input, MAGIC.length), MAGIC)) return input;
        if (password == null || password.isEmpty()) throw new SecurityException("Password required"); byte[] salt = Arrays.copyOfRange(input, 8, 24), iv = Arrays.copyOfRange(input, 24, 36);
        try {
            return decryptV1WithIterations(input, password, salt, iv, KEY_DERIVATION_ITERATIONS);
        } catch (AEADBadTagException e) {
            return decryptV1WithIterations(input, password, salt, iv, LEGACY_KEY_DERIVATION_ITERATIONS);
        }
    }

    private static byte[] decryptV1WithIterations(byte[] input, String password, byte[] salt, byte[] iv, int iterations) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt, iterations), new GCMParameterSpec(128, iv)); return cipher.doFinal(input, 36, input.length - 36);
    }

    private static byte[] intToBytes(int value) {
        return new byte[]{(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    private static int bytesToInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    // 600,000 iterations follows OWASP's current PBKDF2-HMAC-SHA256 guidance;
    // this only runs once per backup/restore, not on any hot path.
    private static final int KEY_DERIVATION_ITERATIONS = 600_000;
    // What every v1-format backup (pre-2.3.0) actually used. Restore tries this only if
    // KEY_DERIVATION_ITERATIONS fails to authenticate a v1 archive; v2 archives store
    // their own count and never need this at all.
    private static final int LEGACY_KEY_DERIVATION_ITERATIONS = 120_000;
    // Bound on iterations read from an untrusted archive header: a sane floor and
    // ceiling keep a crafted file from pinning a core for hours before GCM never
    // even gets a chance to reject the input. 600k is our own value; 10M is long
    // enough to be useless to attackers but too big to be DoS-relevant.
    private static final int MIN_KEY_DERIVATION_ITERATIONS = 1_000;
    private static final int MAX_KEY_DERIVATION_ITERATIONS = 10_000_000;

    private static SecretKey deriveKey(String password, byte[] salt, int iterations) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
        try {
            byte[] bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new javax.crypto.spec.SecretKeySpec(bytes, "AES");
        } finally {
            spec.clearPassword();
        }
    }

    public static boolean isEncrypted(Context c, Uri file) throws Exception { try (InputStream in = c.getContentResolver().openInputStream(file)) { byte[] header = new byte[8]; int read = in.read(header); return read == 8 && (Arrays.equals(header, MAGIC) || Arrays.equals(header, MAGIC_V2)); } }

    @FunctionalInterface
    public interface RestoreProgress extends ContactsSnapshotRestorer.RestoreProgress {
        @Override
        void update(String message, int current, int total);
    }

    // ============================================================
    // Archive I/O
    // ============================================================

    private static void saveToFolder(Context c, Uri tree, String name, byte[] bytes) throws Exception {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri file = DocumentsContract.createDocument(c.getContentResolver(), parent, "application/octet-stream", name);
        if (file == null) throw new IOException(c.getString(R.string.error_cannot_create_backup_file));
        try (OutputStream out = c.getContentResolver().openOutputStream(file)) { out.write(bytes); }
        catch (Exception writeError) {
            // Remove the half-written document so an in-process write failure
            // never leaves a truncated .lcb behind that looks like a real
            // backup. (A process killed mid-write is covered by the archive
            // checksums, which refuse to restore such a file.)
            try { DocumentsContract.deleteDocument(c.getContentResolver(), file); } catch (Exception ignored) { }
            throw writeError;
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int n;
        long total = 0;
        while ((n = input.read(buffer)) > 0) {
            total += n;
            if (total > BackupArchiveReader.MAX_RAW_SIZE) throw new IOException("Backup file too large");
            output.write(buffer, 0, n);
        }
        return output.toByteArray();
    }

    // ============================================================
    // Retention management (preserved from original)
    // ============================================================

    private static final String[] BACKUP_SUFFIXES = {".enc", ".lcb"};

    // Only a name that parses as one of our timestamps is undoubtedly a backup
    // this app created. A file that merely happens to use the same prefix and
    // suffix (e.g. a user's own "librecontacts_notes.lcb") is never touched —
    // and a leftover of an interrupted write still carries a valid timestamp
    // because the name is chosen before content is written. So non-timestamped
    // names are always skipped.
    static boolean isRetentionCandidate(String name) {
        if (!isOwnArchiveName(name)) return false;
        return isTimestamped(stripArchiveSuffixes(name));
    }

    private static void trim(Context c, Uri tree) throws Exception {
        trim(c, tree, null);
    }

    private static void trim(Context c, Uri tree, String keepExtra) throws Exception {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        LinkedHashMap<String, ArrayList<Uri>> sets = new LinkedHashMap<>();

        try (Cursor q = c.getContentResolver().query(children,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE},
                null, null, null)) {
            if (q != null) {
                while (q.moveToNext()) {
                    String name = q.getString(1);
                    if (name == null || !isRetentionCandidate(name)) continue;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(q.getString(2))) continue;
                    Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0));
                    String base = stripArchiveSuffixes(name);
                    sets.computeIfAbsent(base, k -> new ArrayList<>()).add(file);
                }
            }
        }

        if (sets.isEmpty()) return;

        // Decide which sets survive under the user's retention policy. A set
        // whose base name carries no parseable timestamp was already skipped
        // above, so everything here is a real, timestamped backup.
        ArrayList<String> names = new ArrayList<>(sets.keySet());
        Map<String, LocalDateTime> parsed = parseTimestamps(names);
        ArrayList<StoredBackup> stored = new ArrayList<>();
        for (String name : names) {
            LocalDateTime at = parsed.get(name);
            if (at != null) stored.add(new StoredBackup(name, at));
        }
        Set<String> keep = RetentionDecider.decide(stored, retentionPolicy(c), LocalDateTime.now());
        if (keepExtra != null) keep.add(keepExtra);
        for (String name : names) {
            if (keep.contains(name)) continue;
            for (Uri file : sets.get(name)) DocumentsContract.deleteDocument(c.getContentResolver(), file);
        }
    }

    // Second-resolution stamps collide when two runs share a second (manual +
    // scheduled, or a retry). SAF allows duplicate display names, which would
    // then count as one retention set. Suffix only on collision ("-1", "-2"),
    // so normal names never change. Fail-open: a listing failure returns the
    // plain base rather than blocking the backup.
    static String findUniqueBase(Context c, Uri tree, String stampBase) {
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            java.util.HashSet<String> taken = new java.util.HashSet<>();
            try (Cursor q = c.getContentResolver().query(children,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (q != null) {
                    while (q.moveToNext()) {
                        String name = q.getString(0);
                        if (name == null) continue;
                        taken.add(stripArchiveSuffixes(name));
                    }
                }
            }
            for (int n = 0; n < 100; n++) {
                String candidate = n == 0 ? stampBase : stampBase + "-" + n;
                if (!taken.contains(candidate)) return candidate;
            }
            return stampBase + "-" + System.currentTimeMillis();
        } catch (Exception e) {
            Log.w("LibreContactsBackup", "Could not list backup folder for unique name; using plain stamp", e);
            return stampBase;
        }
    }

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    /** True when {@code name} looks like an archive this app created: the exact
     *  {@code librecontacts_...} prefix followed by our {@code .lcb}/{@code .lcb.enc}
     *  suffix. Anything else — including user files or folders merely sharing
     *  the prefix — is never treated as app-owned. */
    static boolean isOwnArchiveName(String name) {
        if (name == null || !name.startsWith("librecontacts_")) return false;
        return name.endsWith(".lcb") || name.endsWith(".lcb.enc");
    }

    private static String stripArchiveSuffixes(String name) {
        String base = name;
        for (String suffix : BACKUP_SUFFIXES) {
            if (base.endsWith(suffix)) base = base.substring(0, base.length() - suffix.length());
        }
        return base;
    }

    static boolean isTimestamped(String baseName) {
        return timestampPart(baseName) != null;
    }

    // Timestamp embedded in a base name, ignoring an optional "-N" collision
    // suffix from findUniqueBase. Null when no valid stamp is present, so
    // user files like "librecontacts_notes" never qualify.
    static LocalDateTime timestampPart(String baseName) {
        if (baseName == null || !baseName.startsWith("librecontacts_")) return null;
        String rest = baseName.substring("librecontacts_".length());
        try {
            return LocalDateTime.parse(rest, TIMESTAMP_FORMAT);
        } catch (Exception ignored) {
        }
        int dash = rest.lastIndexOf('-');
        if (dash > 0 && rest.substring(dash + 1).matches("\\d+")) {
            try {
                return LocalDateTime.parse(rest.substring(0, dash), TIMESTAMP_FORMAT);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static Map<String, LocalDateTime> parseTimestamps(List<String> names) {
        Map<String, LocalDateTime> parsed = new HashMap<>();
        for (String name : names) {
            LocalDateTime at = timestampPart(name);
            if (at != null) parsed.put(name, at);
        }
        return parsed;
    }
}
