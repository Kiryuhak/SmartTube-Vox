package com.liskovsoft.smartyoutubetv2.common.misc;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build.VERSION;
import android.os.Environment;
import android.os.Handler;

import androidx.annotation.VisibleForTesting;

import com.liskovsoft.sharedutils.helpers.AppInfoHelpers;
import com.liskovsoft.sharedutils.helpers.FileHelpers;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.helpers.PermissionHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.utils.AppDialogUtil;
import com.liskovsoft.smartyoutubetv2.common.prefs.HiddenPrefs;
import com.liskovsoft.smartyoutubetv2.common.prefs.VotData;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import io.reactivex.disposables.Disposable;

public class BackupAndRestoreManager implements MotherActivity.OnPermissions {
    private static final String TAG = BackupAndRestoreManager.class.getSimpleName();
    private static final String BACKUP_DIR_NAME = "Backup";
    private final Context mContext;
    public static final String PORTABLE_VOT_BACKUP_FILE = "vox_portable_vot_prefs.json";
    public static final int MAX_PORTABLE_VOT_FILE_BYTES = VotData.MAX_PORTABLE_JSON_LENGTH;
    private static final long MAX_ZIP_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 5000;
    private static final String SHARED_PREFS_SUBDIR = "shared_prefs";
    private static final String FILES_SUBDIR = "files";
    public static final String RECOVERY_ROOT_DIR_NAME = ".vox_restore_recovery";
    public static final String PENDING_RECOVERY_FILE = "pending_recovery.json";
    public static final String RECOVERY_MANIFEST_FILE = "recovery_manifest.json";
    public static final String TRANSACTION_JOURNAL_FILE = "transaction_journal.json";
    private static final Pattern SEQ_JOURNAL_PATTERN = Pattern.compile("^journal_(\\d+)_([A-Z_]+)\\.json$");
    public static final int TRANSACTION_JOURNAL_SCHEMA_VERSION = 1;
    private static final int MAX_JOURNAL_FILE_BYTES = 1024 * 1024;
    public static final Object RESTORE_LOCK = new Object();

    public enum JournalPhase {
        PREPARED,
        APPLYING,
        COMMITTED,
        ROLLED_BACK,
        RECOVERY_REQUIRED
    }

    public interface JournalIoOps {
        void writeJournalAtomically(File targetFile, String jsonContent) throws IOException;
        void fsync(FileOutputStream fos) throws IOException;
        File[] listRecoveryChildren(File recoveryRoot);
    }

    private final File mSharedPrefsDir;
    private final File mFilesDir;
    private final List<File> mBackupDirs;
    private final BackupAndRestoreHelper mHelper;
    private final boolean mForceApi30;
    private Runnable mPendingHandler;
    private Disposable mZipAction;
    private Runnable mExitScheduler;
    private volatile RestoreOutcome mLastRestoreOutcome;
    private volatile RestoreIoOps mIoOps = new RestoreIoOps() {
        @Override
        public void copyFile(File src, File dst) throws IOException {
            copyFileRawStrict(src, dst);
        }

        @Override
        public void deleteFile(File target) throws IOException {
            deleteStrict(target);
        }
    };
    private final JournalIoOps mDefaultJournalIoOps = new JournalIoOps() {
        @Override
        public void writeJournalAtomically(File targetFile, String jsonContent) throws IOException {
            writeJournalAtomicallyDefault(targetFile, jsonContent);
        }

        @Override
        public void fsync(FileOutputStream fos) throws IOException {
            if (fos != null) {
                fos.getFD().sync();
            }
        }

        @Override
        public File[] listRecoveryChildren(File recoveryRoot) {
            return recoveryRoot != null ? recoveryRoot.listFiles() : null;
        }
    };
    private volatile JournalIoOps mJournalIoOps = mDefaultJournalIoOps;

    public interface OnBackupNames {
        void onBackupNames(List<String> backupNames);
    }

    public interface RestoreIoOps {
        void copyFile(File src, File dst) throws IOException;
        void deleteFile(File target) throws IOException;
        default File[] listDir(File dir) {
            return dir != null ? dir.listFiles() : null;
        }
    }

    public interface RecoveryResultCallback {
        void onRecoveryResult(RestoreOutcome outcome);
    }

    public static final class RestoreOutcome {
        public enum Status {
            COMPLETE,
            NO_MUTATION,
            RECOVERY_REQUIRED
        }

        private final Status mStatus;
        private final boolean mSharedPrefsRestored;
        private final boolean mFilesRestored;
        private final boolean mPortablePrefsRestored;
        private final boolean mRollbackAttempted;
        private final boolean mRollbackSucceeded;
        private final boolean mCleanupSucceeded;
        private final String mRecoverySnapshotPath;
        private final String mErrorCode;

        public RestoreOutcome(Status status, boolean sharedPrefsRestored, boolean filesRestored,
                              boolean portablePrefsRestored, boolean rollbackAttempted,
                              boolean rollbackSucceeded, boolean cleanupSucceeded,
                              String recoverySnapshotPath, String errorCode) {
            mStatus = status;
            mSharedPrefsRestored = sharedPrefsRestored;
            mFilesRestored = filesRestored;
            mPortablePrefsRestored = portablePrefsRestored;
            mRollbackAttempted = rollbackAttempted;
            mRollbackSucceeded = rollbackSucceeded;
            mCleanupSucceeded = cleanupSucceeded;
            mRecoverySnapshotPath = recoverySnapshotPath;
            mErrorCode = errorCode;
        }

        public Status getStatus() {
            return mStatus;
        }

        public boolean isSharedPrefsRestored() {
            return mSharedPrefsRestored;
        }

        public boolean isFilesRestored() {
            return mFilesRestored;
        }

        public boolean isPortablePrefsRestored() {
            return mPortablePrefsRestored;
        }

        public boolean isRollbackAttempted() {
            return mRollbackAttempted;
        }

        public boolean isRollbackSucceeded() {
            return mRollbackSucceeded;
        }

        public boolean isCleanupSucceeded() {
            return mCleanupSucceeded;
        }

        public String getRecoverySnapshotPath() {
            return mRecoverySnapshotPath;
        }

        public String getErrorCode() {
            return mErrorCode;
        }

        public boolean isComplete() {
            return mStatus == Status.COMPLETE;
        }

        public boolean isRecoveryRequired() {
            return mStatus == Status.RECOVERY_REQUIRED;
        }
    }

    public BackupAndRestoreManager(Context context) {
        this(context, false);
    }

    public BackupAndRestoreManager(Context context, boolean forceApi30) {
        mContext = context;
        mForceApi30 = forceApi30;

        mHelper = new BackupAndRestoreHelper(context);

        mSharedPrefsDir = new File(mContext.getApplicationInfo().dataDir, SHARED_PREFS_SUBDIR);
        mFilesDir = FileHelpers.getFilesDir(context);

        mBackupDirs = new ArrayList<>();
        mExitScheduler = () -> new Handler(mContext.getMainLooper()).postDelayed(() -> Runtime.getRuntime().exit(0), 1_000);
    }

    @VisibleForTesting
    public void setExitSchedulerForTesting(Runnable exitScheduler) {
        mExitScheduler = exitScheduler;
    }

    @VisibleForTesting
    public void setRestoreIoOpsForTesting(RestoreIoOps ioOps) {
        mIoOps = ioOps != null ? ioOps : new RestoreIoOps() {
            @Override
            public void copyFile(File src, File dst) throws IOException {
                copyFileRawStrict(src, dst);
            }

            @Override
            public void deleteFile(File target) throws IOException {
                deleteStrict(target);
            }
        };
    }

    @VisibleForTesting
    public void setJournalIoOpsForTesting(JournalIoOps journalIoOps) {
        mJournalIoOps = journalIoOps != null ? journalIoOps : mDefaultJournalIoOps;
    }

    public RestoreOutcome getLastRestoreOutcome() {
        return mLastRestoreOutcome;
    }

    private void initBackupDirs() {
        if (!mBackupDirs.isEmpty()) {
            return;
        }

        File externalDir = getExternalStorageDirectory();
        // Main backup dir
        mBackupDirs.add(createBackupDir(new File(externalDir, String.format("data/%s", mContext.getPackageName()))));

        File dataDir = new File(externalDir, "data");

        if (!dataDir.exists()) {
            dataDir.mkdirs();
        }

        File[] appDirs = dataDir.listFiles();

        if (appDirs == null) {
            return;
        }

        // Fallback dirs: in case multiple app flavors installed
        for (File appDir : appDirs) {
            File backupDir = createBackupDir(appDir);
            if (!mBackupDirs.contains(backupDir)) {
                mBackupDirs.add(backupDir);
            }
        }
    }

    private File createBackupDir(File appDir) {
        return new File(appDir, BACKUP_DIR_NAME);
    }

    private File getExternalStorageDirectory() {
        File result;

        if (hasAccessOnlyToAppFolders()) {
            result = FileHelpers.getExternalMediaDirectory(mContext);
        } else {
            result = Environment.getExternalStorageDirectory();
        }

        return result;
    }

    public void checkPermAndRestore() {
        List<String> backupNames = getBackupNames();

        if (!backupNames.isEmpty()) {
            checkPermAndRestore(backupNames.get(0));
        }
    }

    public void checkPermAndRestore(String backupName) {
        if (backupName == null) {
            return;
        }

        if (FileHelpers.isExternalStorageReadable()) {
            if (hasStoragePermissions(mContext)) {
                restoreData(backupName);
            } else {
                mPendingHandler = () -> restoreData(backupName);
                verifyStoragePermissionsAndReturn();
            }
        }
    }

    public void checkPermAndBackup() {
        if (FileHelpers.isExternalStorageWritable()) {
            if (hasStoragePermissions(mContext)) {
                backupData();
            } else {
                mPendingHandler = this::backupData;
                verifyStoragePermissionsAndReturn();
            }
        }
    }

    public void backupData() {
        Log.d(TAG, "App has been updated or installed. Doing data backup...");

        File currentBackup = getBackup();

        if (currentBackup == null || !hasStoragePermissions(mContext)) {
            Log.d(TAG, "Oops. Backup location not writable.");
            return;
        }

        backupToDir(currentBackup);

        if (hasAccessOnlyToAppFolders()) {
            mHelper.exportAppMediaFolder();
        } else {
            RxHelper.disposeActions(mZipAction);
            mZipAction = RxHelper.runAsync(this::saveDataToZip);
        }
    }

    public static boolean isExcludedSensitivePrefFile(String name) {
        if (name == null) {
            return false;
        }
        String fileName = new File(name).getName();
        return "vot_data.xml".equalsIgnoreCase(fileName)
                || "vot_auth_secure.xml".equalsIgnoreCase(fileName)
                || "vox_video_language_cache.xml".equalsIgnoreCase(fileName)
                || (HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml").equalsIgnoreCase(fileName);
    }

    public static boolean isSafeChild(File root, File target) {
        if (root == null || target == null) {
            return false;
        }
        try {
            String rootCanonical = root.getCanonicalPath();
            String targetCanonical = target.getCanonicalPath();
            String rootPrefix = rootCanonical.endsWith(File.separator)
                    ? rootCanonical
                    : rootCanonical + File.separator;
            if (!targetCanonical.equals(rootCanonical) && !targetCanonical.startsWith(rootPrefix)) {
                return false;
            }
            if (targetCanonical.equals(rootCanonical)) {
                return target.equals(root);
            }
            File cur = target;
            while (cur != null && !cur.equals(root)) {
                String name = cur.getName();
                if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
                    return false;
                }
                File parent = cur.getParentFile();
                if (parent == null) {
                    return false;
                }
                String parentCanonical = parent.getCanonicalPath();
                String parentPrefix = parentCanonical.endsWith(File.separator)
                        ? parentCanonical
                        : parentCanonical + File.separator;
                if (!cur.getCanonicalPath().equals(parentPrefix + name)) {
                    return false;
                }
                cur = parent;
            }
            return cur != null;
        } catch (IOException e) {
            return false;
        }
    }

    public void backupToDir(File target) {
        if (target.isDirectory()) { // plain sdcard storage
            // remove old backup <app_id>/Backup
            FileHelpers.delete(target);
        }
        target.mkdirs();

        if (mSharedPrefsDir.isDirectory() && !FileHelpers.isEmpty(mSharedPrefsDir)) {
            File destination = new File(target, mSharedPrefsDir.getName());
            FileHelpers.copy(mSharedPrefsDir, destination,
                    file -> Helpers.endsWithAny(file.getName(), Utils.BACKUP_PREFS) && !isExcludedSensitivePrefFile(file.getName()),
                    null);

            // Don't store unique id
            FileHelpers.delete(new File(destination, HiddenPrefs.SHARED_PREFERENCES_NAME + ".xml"));
        }

        if (mFilesDir != null && mFilesDir.isDirectory() && !FileHelpers.isEmpty(mFilesDir)) {
            File destination = new File(target, mFilesDir.getName());
            FileHelpers.copy(mFilesDir, destination, null,
                    dir -> !RECOVERY_ROOT_DIR_NAME.equals(dir.getName()) && Helpers.equalsAny(dir.getName(), Utils.BACKUP_DIRS));
        }

        try {
            writeUtf8File(new File(target, PORTABLE_VOT_BACKUP_FILE), VotData.instance(mContext).exportPortablePreferencesJson());
        } catch (IOException e) {
            Log.w(TAG, "Failed writing portable backup file: " + e.getMessage());
        }
    }

    private File getRecoveryRoot() {
        File base = mFilesDir != null ? mFilesDir : (mContext != null ? mContext.getFilesDir() : null);
        return base != null ? new File(base, RECOVERY_ROOT_DIR_NAME) : null;
    }

    private static final class ParsedJournal {
        final int seq;
        final String txId;
        final JournalPhase phase;
        final long timestampMs;
        final boolean hasSharedPrefs;
        final boolean hasFiles;
        final boolean hasPortableVot;
        final Map<String, String> sharedPrefsFileHashes;
        final Map<String, String> filesHashes;
        final VotData.PortableSnapshot priorPortableSnapshot;

        ParsedJournal(int seq, String txId, JournalPhase phase, long timestampMs,
                      boolean hasSharedPrefs, boolean hasFiles, boolean hasPortableVot,
                      Map<String, String> sharedPrefsFileHashes, Map<String, String> filesHashes,
                      VotData.PortableSnapshot priorPortableSnapshot) {
            this.seq = seq;
            this.txId = txId;
            this.phase = phase;
            this.timestampMs = timestampMs;
            this.hasSharedPrefs = hasSharedPrefs;
            this.hasFiles = hasFiles;
            this.hasPortableVot = hasPortableVot;
            this.sharedPrefsFileHashes = sharedPrefsFileHashes;
            this.filesHashes = filesHashes;
            this.priorPortableSnapshot = priorPortableSnapshot;
        }
    }

    private static final class SnapInspection {
        final File snapDir;
        final ParsedJournal journal;
        final String parseError;

        SnapInspection(File snapDir, ParsedJournal journal, String parseError) {
            this.snapDir = snapDir;
            this.journal = journal;
            this.parseError = parseError;
        }

        boolean isVerifiedTerminal() {
            return journal != null
                    && (journal.phase == JournalPhase.COMMITTED || journal.phase == JournalPhase.ROLLED_BACK);
        }
    }

    private static final class RecoveryInspection {
        final boolean rootUnavailable;
        final boolean rootUnreadable;
        final File pendingMarker;
        final List<SnapInspection> unresolvedSnaps = new ArrayList<>();
        final List<SnapInspection> terminalSnaps = new ArrayList<>();

        RecoveryInspection(boolean rootUnavailable, boolean rootUnreadable, File pendingMarker) {
            this.rootUnavailable = rootUnavailable;
            this.rootUnreadable = rootUnreadable;
            this.pendingMarker = pendingMarker;
        }
    }

    private RecoveryInspection inspectRecoveryRoot(File recoveryRoot, boolean cleanupVerifiedTerminal) {
        if (recoveryRoot == null) {
            return new RecoveryInspection(true, false, null);
        }
        if (!recoveryRoot.exists()) {
            return new RecoveryInspection(false, false, null);
        }
        if (!recoveryRoot.isDirectory()) {
            return new RecoveryInspection(false, true, null);
        }
        File[] children = mJournalIoOps.listRecoveryChildren(recoveryRoot);
        if (children == null) {
            return new RecoveryInspection(false, true, null);
        }

        File pendingMarker = null;
        File directPending = new File(recoveryRoot, PENDING_RECOVERY_FILE);
        if (directPending.exists()) {
            pendingMarker = directPending;
        }

        RecoveryInspection result = new RecoveryInspection(false, false, pendingMarker);
        for (File child : children) {
            String name = child.getName();
            if (PENDING_RECOVERY_FILE.equals(name)) {
                if (result.pendingMarker == null) {
                    result = new RecoveryInspection(false, false, child);
                }
                continue;
            }
            if (name != null && name.startsWith("snap_")) {
                if (!child.isDirectory()) {
                    result.unresolvedSnaps.add(new SnapInspection(child, null, "CORRUPT_SNAPSHOT_ENTRY"));
                    continue;
                }
                if (pendingMarker == null) {
                    File nestedPending = new File(child, PENDING_RECOVERY_FILE);
                    if (nestedPending.exists()) {
                        pendingMarker = nestedPending;
                    }
                }
                String[] errOut = new String[1];
                ParsedJournal parsed = parseSnapshotJournal(child, errOut);
                SnapInspection snap = new SnapInspection(child, parsed, parsed == null ? errOut[0] : null);
                if (snap.isVerifiedTerminal()) {
                    result.terminalSnaps.add(snap);
                } else {
                    result.unresolvedSnaps.add(snap);
                }
            }
        }

        if (pendingMarker != result.pendingMarker) {
            RecoveryInspection updated = new RecoveryInspection(false, false, pendingMarker);
            updated.unresolvedSnaps.addAll(result.unresolvedSnaps);
            updated.terminalSnaps.addAll(result.terminalSnaps);
            result = updated;
        }

        if (cleanupVerifiedTerminal && result.unresolvedSnaps.isEmpty() && result.pendingMarker == null) {
            for (SnapInspection terminal : result.terminalSnaps) {
                deleteDirBestEffort(terminal.snapDir);
            }
        }
        return result;
    }

    private RestoreOutcome evaluateBlockingOutcome(File recoveryRoot, boolean cleanupTerminal) {
        RecoveryInspection inspection = inspectRecoveryRoot(recoveryRoot, cleanupTerminal);
        if (inspection.rootUnavailable) {
            return noMutation("RECOVERY_ROOT_UNAVAILABLE");
        }
        if (inspection.rootUnreadable) {
            return recordOutcome(new RestoreOutcome(
                    RestoreOutcome.Status.NO_MUTATION,
                    false, false, false, false, false, false,
                    recoveryRoot.getAbsolutePath(),
                    "RECOVERY_ROOT_UNREADABLE"));
        }
        if (inspection.unresolvedSnaps.size() > 1) {
            return recordOutcome(new RestoreOutcome(
                    RestoreOutcome.Status.NO_MUTATION,
                    false, false, false, false, false, false,
                    inspection.unresolvedSnaps.get(0).snapDir.getAbsolutePath(),
                    "MULTIPLE_PENDING_SNAPSHOTS"));
        }
        if (inspection.pendingMarker != null) {
            return recordOutcome(new RestoreOutcome(
                    RestoreOutcome.Status.NO_MUTATION,
                    false, false, false, false, false, false,
                    inspection.pendingMarker.getAbsolutePath(),
                    "PENDING_RECOVERY_PRESENT"));
        }
        if (inspection.unresolvedSnaps.size() == 1) {
            return recordOutcome(new RestoreOutcome(
                    RestoreOutcome.Status.NO_MUTATION,
                    false, false, false, false, false, false,
                    inspection.unresolvedSnaps.get(0).snapDir.getAbsolutePath(),
                    "UNRESOLVED_RECOVERY_SNAPSHOT"));
        }
        return null;
    }

    public static RestoreOutcome checkRecoveryBlocked(Context context) {
        if (context == null) {
            return null;
        }
        BackupAndRestoreManager mgr = new BackupAndRestoreManager(context);
        synchronized (RESTORE_LOCK) {
            return mgr.evaluateBlockingOutcome(mgr.getRecoveryRoot(), false);
        }
    }

    public static boolean isRecoveryBlockedError(String errorCode) {
        return "RECOVERY_ROOT_UNREADABLE".equals(errorCode)
                || "MULTIPLE_PENDING_SNAPSHOTS".equals(errorCode)
                || "PENDING_RECOVERY_PRESENT".equals(errorCode)
                || "UNRESOLVED_RECOVERY_SNAPSHOT".equals(errorCode)
                || "PENDING_MARKER_DELETE_FAILED".equals(errorCode)
                || "ORPHAN_PENDING_MARKER".equals(errorCode);
    }

    public static String formatRecoveryBlockedMessage(Context context, RestoreOutcome blocked) {
        String code = (blocked != null && blocked.getErrorCode() != null)
                ? blocked.getErrorCode()
                : "PENDING_RECOVERY_PRESENT";
        if (context == null) {
            return code;
        }
        return context.getString(R.string.vox_restore_recovery_blocked, code);
    }

    public static String formatRecoveryFailedMessage(Context context, RestoreOutcome failed) {
        String code = (failed != null && failed.getErrorCode() != null)
                ? failed.getErrorCode()
                : "RECOVERY_FAILED";
        if (context == null) {
            return code;
        }
        return context.getString(R.string.vox_restore_recovery_failed, code);
    }

    public static OptionItem createRecoveryActionIfBlocked(Context context, Runnable exitScheduler) {
        return createRecoveryActionIfBlocked(context, exitScheduler, null);
    }

    public static OptionItem createRecoveryActionIfBlocked(Context context, Runnable exitScheduler,
                                                           RecoveryResultCallback onResult) {
        RestoreOutcome blocked = checkRecoveryBlocked(context);
        if (blocked == null || context == null) {
            return null;
        }
        return UiOptionItem.from(
                context.getString(R.string.vox_restore_recovery_action),
                formatRecoveryBlockedMessage(context, blocked),
                option -> showRecoveryConfirmationDialog(context, exitScheduler, onResult));
    }

    public static void showRecoveryConfirmationDialog(Context context, Runnable exitScheduler,
                                                      RecoveryResultCallback onResult) {
        if (context == null) {
            return;
        }
        AppDialogUtil.showConfirmationDialog(context, context.getString(R.string.vox_restore_recovery_confirm), () -> {
            BackupAndRestoreManager mgr = new BackupAndRestoreManager(context);
            RestoreOutcome outcome = mgr.recoverPendingTransactionWithRestart(exitScheduler);
            if (outcome.isComplete()) {
                MessageHelpers.showLongMessage(context, context.getString(R.string.vox_restore_recovery_complete_restart));
            } else {
                MessageHelpers.showLongMessage(context, formatRecoveryFailedMessage(context, outcome));
            }
            if (onResult != null) {
                onResult.onRecoveryResult(outcome);
            }
        });
    }

    private RestoreOutcome recordOutcome(RestoreOutcome outcome) {
        mLastRestoreOutcome = outcome;
        return outcome;
    }

    private RestoreOutcome noMutation(String errorCode) {
        return recordOutcome(new RestoreOutcome(
                RestoreOutcome.Status.NO_MUTATION, false, false, false, false, false, false, null, errorCode));
    }

    public boolean restoreFromDir(File backupDir) {
        return restoreFromDirWithOutcome(backupDir).isComplete();
    }

    public RestoreOutcome restoreFromDirWithOutcome(File backupDir) {
        synchronized (RESTORE_LOCK) {
            File recoveryRoot = getRecoveryRoot();
            RestoreOutcome blocked = evaluateBlockingOutcome(recoveryRoot, true);
            if (blocked != null) {
                return blocked;
            }

            if (backupDir == null || !backupDir.isDirectory()) {
                return noMutation("INVALID_BACKUP_DIR");
            }

            // Phase 1: Pre-validation BEFORE any delete or mutation
            File sharedPrefsBackupDir = new File(backupDir, SHARED_PREFS_SUBDIR);
            File filesBackupDir = new File(backupDir, FILES_SUBDIR);
            File portableVotFile = new File(backupDir, PORTABLE_VOT_BACKUP_FILE);

            if (!isSafeChild(backupDir, sharedPrefsBackupDir)
                    || !isSafeChild(backupDir, filesBackupDir)
                    || !isSafeChild(backupDir, portableVotFile)) {
                return noMutation("UNSAFE_BACKUP_CHILD_PATH");
            }

            if (sharedPrefsBackupDir.exists() && !sharedPrefsBackupDir.isDirectory()) {
                return noMutation("INVALID_SHARED_PREFS_DIR");
            }
            if (filesBackupDir.exists() && !filesBackupDir.isDirectory()) {
                return noMutation("INVALID_FILES_DIR");
            }
            if (portableVotFile.exists() && !portableVotFile.isFile()) {
                return noMutation("INVALID_PORTABLE_FILE");
            }

            boolean hasSharedPrefs = sharedPrefsBackupDir.isDirectory() && !FileHelpers.isEmpty(sharedPrefsBackupDir);
            boolean hasFiles = filesBackupDir.isDirectory() && !FileHelpers.isEmpty(filesBackupDir);
            boolean hasPortableVot = portableVotFile.isFile();
            if (!hasSharedPrefs && !hasPortableVot) {
                return noMutation("EMPTY_BACKUP");
            }

            if (sharedPrefsBackupDir.isDirectory() && !validateBackupSubtree(sharedPrefsBackupDir, mSharedPrefsDir, true)) {
                return noMutation("INVALID_SHARED_PREFS_SUBTREE");
            }
            if (filesBackupDir.isDirectory() && !validateBackupSubtree(filesBackupDir, mFilesDir, false)) {
                return noMutation("INVALID_FILES_SUBTREE");
            }

            VotData.PortableImportResult parsedPortable = null;
            if (hasPortableVot) {
                if (portableVotFile.length() > MAX_PORTABLE_VOT_FILE_BYTES) {
                    return noMutation("PORTABLE_FILE_OVERSIZE");
                }
                String json;
                try {
                    json = readUtf8File(portableVotFile, MAX_PORTABLE_VOT_FILE_BYTES);
                } catch (IOException e) {
                    Log.w(TAG, "Failed reading portable backup file: " + e.getMessage());
                    return noMutation("PORTABLE_FILE_READ_ERROR");
                }
                parsedPortable = VotData.parseAndValidatePortablePreferencesJson(json);
                if (!parsedPortable.isValid()) {
                    return noMutation("PORTABLE_JSON_INVALID:" + parsedPortable.getErrorCode());
                }
            }

            VotData votData = VotData.instance(mContext);
            if (hasPortableVot && votData == null) {
                return noMutation("VOT_DATA_UNAVAILABLE");
            }

            if (recoveryRoot == null) {
                return noMutation("RECOVERY_ROOT_UNAVAILABLE");
            }
            if (!recoveryRoot.exists() && !recoveryRoot.mkdirs()) {
                return noMutation("RECOVERY_ROOT_CREATE_FAILED");
            }

            String txId = UUID.randomUUID().toString();
            File rollbackRoot = createUniqueSnapshotDir(recoveryRoot, txId);
            if (rollbackRoot == null) {
                return noMutation("SNAPSHOT_MKDIR_FAILED");
            }

            if (!mSharedPrefsDir.exists() && !mSharedPrefsDir.mkdirs()) {
                boolean cleaned = deleteDirBestEffort(rollbackRoot);
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.NO_MUTATION, false, false, false, false, false, cleaned, null,
                        "SHARED_PREFS_DIR_CREATE_FAILED"));
            }

            File rollbackSharedPrefs = new File(rollbackRoot, SHARED_PREFS_SUBDIR);
            File rollbackFiles = new File(rollbackRoot, FILES_SUBDIR);
            VotData.PortableSnapshot portableSnapshot = votData != null ? votData.capturePortableSnapshot() : null;
            long txTimestampMs = System.currentTimeMillis();
            Map<String, String> spHashes;
            Map<String, String> filesHashes;

            try {
                if (hasSharedPrefs) {
                    copyNonSensitivePrefsDirStrict(mSharedPrefsDir, rollbackSharedPrefs);
                }
                if (hasFiles && mFilesDir != null) {
                    copyAllowedFilesDirStrict(mFilesDir, rollbackFiles);
                }
                spHashes = computeDirectorySha256Map(rollbackSharedPrefs);
                filesHashes = computeDirectorySha256Map(rollbackFiles);
                writeRecoveryManifest(rollbackRoot, hasSharedPrefs, hasFiles, hasPortableVot,
                        rollbackSharedPrefs, rollbackFiles, portableSnapshot);

                writeAndVerifyJournalPhase(rollbackRoot, 1, txId, JournalPhase.PREPARED, txTimestampMs,
                        hasSharedPrefs, hasFiles, hasPortableVot, spHashes, filesHashes, portableSnapshot);
                writeAndVerifyJournalPhase(rollbackRoot, 2, txId, JournalPhase.APPLYING, txTimestampMs,
                        hasSharedPrefs, hasFiles, hasPortableVot, spHashes, filesHashes, portableSnapshot);
            } catch (IOException e) {
                Log.w(TAG, "Failed preparing transaction journal/snapshot: " + e.getMessage());
                boolean cleaned = deleteDirBestEffort(rollbackRoot);
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.NO_MUTATION, false, false, false, false, false, cleaned,
                        cleaned ? null : rollbackRoot.getAbsolutePath(),
                        "JOURNAL_PREPARE_FAILED"));
            }

            boolean sharedPrefsAttempted = false;
            boolean filesAttempted = false;
            boolean portableAttempted = false;
            VotData.PortableApplyOutcome portableOutcome = null;
            String failureErrorCode = null;

            try {
                if (hasSharedPrefs) {
                    sharedPrefsAttempted = true;
                    deleteNonSensitiveFilesStrict(mSharedPrefsDir);
                    copyNonSensitivePrefsDirStrict(sharedPrefsBackupDir, mSharedPrefsDir);
                    fixFileNamesStrict(mSharedPrefsDir);
                }

                if (hasFiles && mFilesDir != null) {
                    filesAttempted = true;
                    if (!mFilesDir.exists() && !mFilesDir.mkdirs()) {
                        throw new IOException("Unable to create files directory");
                    }
                    copyAllowedFilesDirStrict(filesBackupDir, mFilesDir);
                }

                if (parsedPortable != null) {
                    portableAttempted = true;
                    portableOutcome = votData.applyPortablePreferencesTransactional(parsedPortable.getValidatedPreferences());
                    if (!portableOutcome.isComplete()) {
                        failureErrorCode = portableOutcome.getErrorCode() != null
                                ? portableOutcome.getErrorCode()
                                : "PORTABLE_APPLY_FAILED";
                        throw new IOException("Portable preference apply rejected: " + failureErrorCode);
                    }
                }

                writeAndVerifyJournalPhase(rollbackRoot, 3, txId, JournalPhase.COMMITTED, txTimestampMs,
                        hasSharedPrefs, hasFiles, hasPortableVot, spHashes, filesHashes, portableSnapshot);

                boolean cleanupOk = deleteDirBestEffort(rollbackRoot);
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.COMPLETE,
                        hasSharedPrefs,
                        hasFiles,
                        parsedPortable != null,
                        false,
                        false,
                        cleanupOk,
                        cleanupOk ? null : rollbackRoot.getAbsolutePath(),
                        null));
            } catch (Exception e) {
                if (failureErrorCode == null) {
                    failureErrorCode = "RESTORE_APPLY_FAILED";
                }
                Log.w(TAG, "Restore failed, rolling back: " + e.getMessage());

                boolean sharedPrefsRollbackOk = !sharedPrefsAttempted
                        || rollbackAndVerifySharedPrefs(rollbackSharedPrefs);
                boolean filesRollbackOk = !filesAttempted
                        || rollbackAndVerifyFiles(rollbackFiles);
                boolean portableRollbackOk = !portableAttempted
                        || rollbackAndVerifyPortable(votData, portableSnapshot, portableOutcome);

                boolean rollbackSucceeded = sharedPrefsRollbackOk && filesRollbackOk && portableRollbackOk;
                if (rollbackSucceeded) {
                    try {
                        writeAndVerifyJournalPhase(rollbackRoot, 3, txId, JournalPhase.ROLLED_BACK, txTimestampMs,
                                hasSharedPrefs, hasFiles, hasPortableVot, spHashes, filesHashes, portableSnapshot);
                        boolean cleanupOk = deleteDirBestEffort(rollbackRoot);
                        return recordOutcome(new RestoreOutcome(
                                RestoreOutcome.Status.NO_MUTATION,
                                false, false, false,
                                true, true, cleanupOk,
                                cleanupOk ? null : rollbackRoot.getAbsolutePath(),
                                failureErrorCode));
                    } catch (IOException jex) {
                        Log.w(TAG, "Failed writing ROLLED_BACK journal phase: " + jex.getMessage());
                        writePendingRecoveryMarker(recoveryRoot, rollbackRoot, "JOURNAL_ROLLED_BACK_WRITE_FAILED",
                                true, true, true);
                        return recordOutcome(new RestoreOutcome(
                                RestoreOutcome.Status.RECOVERY_REQUIRED,
                                false, false, false,
                                true, true, false,
                                rollbackRoot.getAbsolutePath(),
                                "JOURNAL_ROLLED_BACK_WRITE_FAILED"));
                    }
                }

                try {
                    writeAndVerifyJournalPhase(rollbackRoot, 3, txId, JournalPhase.RECOVERY_REQUIRED, txTimestampMs,
                            hasSharedPrefs, hasFiles, hasPortableVot, spHashes, filesHashes, portableSnapshot);
                } catch (IOException jex) {
                    Log.w(TAG, "Failed updating journal to RECOVERY_REQUIRED: " + jex.getMessage());
                }
                writePendingRecoveryMarker(recoveryRoot, rollbackRoot, failureErrorCode,
                        sharedPrefsRollbackOk, filesRollbackOk, portableRollbackOk);
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false,
                        true, false, false,
                        rollbackRoot.getAbsolutePath(),
                        "ROLLBACK_FAILED"));
            }
        }
    }

    public RestoreOutcome recoverPendingTransactionWithRestart() {
        return recoverPendingTransactionWithRestart(mExitScheduler);
    }

    public RestoreOutcome recoverPendingTransactionWithRestart(Runnable exitScheduler) {
        RestoreOutcome outcome = recoverPendingTransaction();
        if (outcome != null && outcome.isComplete()) {
            Runnable scheduler = exitScheduler != null ? exitScheduler : mExitScheduler;
            if (scheduler != null) {
                scheduler.run();
            }
        }
        return outcome;
    }

    public RestoreOutcome recoverPendingTransaction() {
        synchronized (RESTORE_LOCK) {
            File recoveryRoot = getRecoveryRoot();
            RecoveryInspection inspection = inspectRecoveryRoot(recoveryRoot, false);
            if (inspection.rootUnavailable) {
                return noMutation("RECOVERY_ROOT_UNAVAILABLE");
            }
            if (inspection.rootUnreadable) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false, false, false, false,
                        recoveryRoot.getAbsolutePath(),
                        "RECOVERY_ROOT_UNREADABLE"));
            }
            if (!recoveryRoot.exists()) {
                return noMutation("NO_PENDING_TRANSACTION");
            }
            if (inspection.unresolvedSnaps.size() > 1) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false, false, false, false,
                        inspection.unresolvedSnaps.get(0).snapDir.getAbsolutePath(),
                        "MULTIPLE_PENDING_SNAPSHOTS"));
            }
            if (inspection.unresolvedSnaps.isEmpty()) {
                if (inspection.pendingMarker != null) {
                    if (!isPendingMarkerMatchedToVerifiedTerminalSnap(inspection.pendingMarker, inspection.terminalSnaps)) {
                        return recordOutcome(new RestoreOutcome(
                                RestoreOutcome.Status.RECOVERY_REQUIRED,
                                false, false, false, false, false, false,
                                inspection.pendingMarker.getAbsolutePath(),
                                "ORPHAN_PENDING_MARKER"));
                    }
                    File directPending = new File(recoveryRoot, PENDING_RECOVERY_FILE);
                    deletePendingMarkerBestEffort(directPending);
                    for (SnapInspection terminal : inspection.terminalSnaps) {
                        deletePendingMarkerBestEffort(new File(terminal.snapDir, PENDING_RECOVERY_FILE));
                    }
                    if (directPending.exists() || hasAnyNestedPendingMarker(inspection.terminalSnaps)) {
                        return recordOutcome(new RestoreOutcome(
                                RestoreOutcome.Status.RECOVERY_REQUIRED,
                                false, false, false, true, true, false,
                                inspection.pendingMarker.getAbsolutePath(),
                                "PENDING_MARKER_DELETE_FAILED"));
                    }
                }
                boolean terminalCleanupOk = true;
                for (SnapInspection terminal : inspection.terminalSnaps) {
                    if (!deleteDirBestEffort(terminal.snapDir)) {
                        terminalCleanupOk = false;
                    }
                }
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.COMPLETE,
                        false, false, false, false, false, terminalCleanupOk, null, null));
            }

            SnapInspection target = inspection.unresolvedSnaps.get(0);
            if (target.journal == null) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false, false, false, false,
                        target.snapDir.getAbsolutePath(),
                        target.parseError != null ? target.parseError : "CORRUPT_TRANSACTION_JOURNAL"));
            }

            ParsedJournal journal = target.journal;
            if (!verifySnapshotFilesAgainstJournal(target.snapDir, journal)) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false, false, false, false,
                        target.snapDir.getAbsolutePath(),
                        "SNAPSHOT_HASH_MISMATCH"));
            }

            if (journal.hasSharedPrefs && !mSharedPrefsDir.exists() && !mSharedPrefsDir.mkdirs()) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false, true, false, false,
                        target.snapDir.getAbsolutePath(),
                        "SHARED_PREFS_DIR_CREATE_FAILED"));
            }
            if (journal.hasFiles && mFilesDir != null && !mFilesDir.exists() && !mFilesDir.mkdirs()) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false, true, false, false,
                        target.snapDir.getAbsolutePath(),
                        "FILES_DIR_CREATE_FAILED"));
            }

            VotData votData = VotData.instance(mContext);
            File rollbackSharedPrefs = new File(target.snapDir, SHARED_PREFS_SUBDIR);
            File rollbackFiles = new File(target.snapDir, FILES_SUBDIR);

            boolean spOk = !journal.hasSharedPrefs || rollbackAndVerifySharedPrefs(rollbackSharedPrefs);
            boolean filesOk = !journal.hasFiles || rollbackAndVerifyFiles(rollbackFiles);
            boolean portableOk = !journal.hasPortableVot
                    || (votData != null && journal.priorPortableSnapshot != null
                    && votData.restorePortableSnapshot(journal.priorPortableSnapshot));

            int nextSeq = journal.seq > 0 ? journal.seq + 1 : getNextJournalSequence(target.snapDir);
            if (!(spOk && filesOk && portableOk)) {
                try {
                    writeAndVerifyJournalPhase(
                            target.snapDir,
                            nextSeq,
                            journal.txId,
                            JournalPhase.RECOVERY_REQUIRED,
                            journal.timestampMs,
                            journal.hasSharedPrefs,
                            journal.hasFiles,
                            journal.hasPortableVot,
                            journal.sharedPrefsFileHashes,
                            journal.filesHashes,
                            journal.priorPortableSnapshot);
                } catch (IOException ignored) {
                }
                writePendingRecoveryMarker(recoveryRoot, target.snapDir, "RECOVERY_ROLLBACK_FAILED",
                        spOk, filesOk, portableOk);
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false,
                        true, false, false,
                        target.snapDir.getAbsolutePath(),
                        "RECOVERY_ROLLBACK_FAILED"));
            }

            try {
                writeAndVerifyJournalPhase(
                        target.snapDir,
                        nextSeq,
                        journal.txId,
                        JournalPhase.ROLLED_BACK,
                        journal.timestampMs,
                        journal.hasSharedPrefs,
                        journal.hasFiles,
                        journal.hasPortableVot,
                        journal.sharedPrefsFileHashes,
                        journal.filesHashes,
                        journal.priorPortableSnapshot);
            } catch (IOException e) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        false, false, false,
                        true, true, false,
                        target.snapDir.getAbsolutePath(),
                        "JOURNAL_FINALIZE_FAILED"));
            }

            File directPending = new File(recoveryRoot, PENDING_RECOVERY_FILE);
            deletePendingMarkerBestEffort(directPending);
            File nestedPending = new File(target.snapDir, PENDING_RECOVERY_FILE);
            deletePendingMarkerBestEffort(nestedPending);
            if (directPending.exists() || nestedPending.exists()) {
                return recordOutcome(new RestoreOutcome(
                        RestoreOutcome.Status.RECOVERY_REQUIRED,
                        journal.hasSharedPrefs,
                        journal.hasFiles,
                        journal.hasPortableVot,
                        true,
                        true,
                        false,
                        target.snapDir.getAbsolutePath(),
                        "PENDING_MARKER_DELETE_FAILED"));
            }
            boolean terminalCleanupOk = true;
            for (SnapInspection terminal : inspection.terminalSnaps) {
                if (!deleteDirBestEffort(terminal.snapDir)) {
                    terminalCleanupOk = false;
                }
            }

            boolean cleanupOk = deleteDirBestEffort(target.snapDir) && terminalCleanupOk;
            return recordOutcome(new RestoreOutcome(
                    RestoreOutcome.Status.COMPLETE,
                    journal.hasSharedPrefs,
                    journal.hasFiles,
                    journal.hasPortableVot,
                    true,
                    true,
                    cleanupOk,
                    cleanupOk ? null : target.snapDir.getAbsolutePath(),
                    null));
        }
    }

    private File createUniqueSnapshotDir(File recoveryRoot, String txId) {
        File primary = new File(recoveryRoot, "snap_" + txId);
        if (!primary.exists() && primary.mkdir()) {
            return primary;
        }
        for (int attempt = 0; attempt < 4; attempt++) {
            File candidate = new File(recoveryRoot, "snap_" + UUID.randomUUID().toString());
            if (!candidate.exists() && candidate.mkdir()) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean hasAnyNestedPendingMarker(List<SnapInspection> snaps) {
        for (SnapInspection snap : snaps) {
            if (new File(snap.snapDir, PENDING_RECOVERY_FILE).exists()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPendingMarkerMatchedToVerifiedTerminalSnap(File pendingMarker, List<SnapInspection> terminalSnaps) {
        if (pendingMarker == null || terminalSnaps == null || terminalSnaps.isEmpty()) {
            return false;
        }
        for (SnapInspection terminal : terminalSnaps) {
            if (terminal.journal == null || terminal.journal.phase != JournalPhase.ROLLED_BACK) {
                continue;
            }
            File nested = new File(terminal.snapDir, PENDING_RECOVERY_FILE);
            if (pendingMarker.equals(nested)) {
                return true;
            }
        }
        if (terminalSnaps.size() == 1 && terminalSnaps.get(0).journal != null
                && terminalSnaps.get(0).journal.phase == JournalPhase.ROLLED_BACK) {
            try {
                String raw = readUtf8File(pendingMarker, MAX_JOURNAL_FILE_BYTES);
                JSONObject obj = new JSONObject(raw);
                String snapPath = obj.optString("recoverySnapshotPath", "");
                if (snapPath.isEmpty()) {
                    return true;
                }
                return new File(snapPath).getCanonicalPath().equals(terminalSnaps.get(0).snapDir.getCanonicalPath());
            } catch (Exception e) {
                return false;
            }
        }
        return false;
    }

    private void deletePendingMarkerBestEffort(File marker) {
        if (marker == null || !marker.exists()) {
            return;
        }
        try {
            if (marker.isDirectory()) {
                deleteDirRecursiveStrict(marker);
            } else {
                mIoOps.deleteFile(marker);
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed deleting pending recovery marker: " + e.getMessage());
        }
    }

    private static String formatSequenceJournalFileName(int seq, JournalPhase phase) {
        return String.format(Locale.US, "journal_%03d_%s.json", seq, phase.name());
    }

    private int getNextJournalSequence(File snapDir) {
        if (snapDir == null || !snapDir.isDirectory()) {
            return 1;
        }
        File[] children = mIoOps.listDir(snapDir);
        if (children == null) {
            return 1;
        }
        int maxSeq = 0;
        for (File child : children) {
            String name = child.getName();
            if (name == null || name.contains(".tmp.") || name.contains(".prev.") || name.endsWith(".prev")) {
                continue;
            }
            Matcher m = SEQ_JOURNAL_PATTERN.matcher(name);
            if (m.matches()) {
                try {
                    int parsedSeq = Integer.parseInt(m.group(1));
                    if (parsedSeq > maxSeq) {
                        maxSeq = parsedSeq;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return maxSeq + 1;
    }

    private void writeAndVerifyJournalPhase(File snapDir, int seq, String txId, JournalPhase phase, long timestampMs,
                                            boolean hasSharedPrefs, boolean hasFiles, boolean hasPortableVot,
                                            Map<String, String> spHashes, Map<String, String> filesHashes,
                                            VotData.PortableSnapshot portableSnapshot) throws IOException {
        File journalFile = new File(snapDir, formatSequenceJournalFileName(seq, phase));
        String content = serializeJournalJson(seq, txId, phase, timestampMs, hasSharedPrefs, hasFiles, hasPortableVot,
                spHashes, filesHashes, portableSnapshot);
        mJournalIoOps.writeJournalAtomically(journalFile, content);
        String[] errOut = new String[1];
        ParsedJournal verified = parseAndVerifyJournal(journalFile, seq, phase, errOut);
        if (verified == null || verified.phase != phase || verified.seq != seq || !txId.equals(verified.txId)) {
            throw new IOException("Journal verification failed after write: " + errOut[0]);
        }
    }

    private void writeJournalAtomicallyDefault(File targetFile, String jsonContent) throws IOException {
        if (targetFile == null || jsonContent == null) {
            throw new IOException("Null journal target or content");
        }
        if (targetFile.exists()) {
            throw new IOException("Refusing to overwrite existing journal file: " + targetFile.getName());
        }
        File parent = targetFile.getParentFile();
        if (parent == null || (!parent.exists() && !parent.mkdirs())) {
            throw new IOException("Unable to create journal parent dir");
        }
        File tempFile = new File(parent, targetFile.getName() + ".tmp." + UUID.randomUUID().toString());
        boolean renamed = false;
        try {
            try (FileOutputStream out = new FileOutputStream(tempFile)) {
                out.write(jsonContent.getBytes(Charset.forName("UTF-8")));
                out.flush();
                mJournalIoOps.fsync(out);
            }
            if (!tempFile.renameTo(targetFile)) {
                throw new IOException("Failed renaming temp journal into place: " + targetFile.getName());
            }
            renamed = true;
        } finally {
            if (!renamed && tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    private static String serializeJournalJson(int seq, String txId, JournalPhase phase, long timestampMs,
                                               boolean hasSharedPrefs, boolean hasFiles, boolean hasPortableVot,
                                               Map<String, String> spHashes, Map<String, String> filesHashes,
                                               VotData.PortableSnapshot portableSnapshot) throws IOException {
        try {
            JSONObject obj = new JSONObject();
            obj.put("schemaVersion", TRANSACTION_JOURNAL_SCHEMA_VERSION);
            if (seq > 0) {
                obj.put("seq", seq);
            }
            obj.put("txId", txId);
            obj.put("phase", phase.name());
            obj.put("timestampMs", timestampMs);
            obj.put("hasSharedPrefs", hasSharedPrefs);
            obj.put("hasFiles", hasFiles);
            obj.put("hasPortableVot", hasPortableVot);

            JSONObject spObj = new JSONObject();
            if (spHashes != null) {
                for (Map.Entry<String, String> e : spHashes.entrySet()) {
                    spObj.put(e.getKey(), e.getValue());
                }
            }
            obj.put("sharedPrefsFileHashes", spObj);

            JSONObject filesObj = new JSONObject();
            if (filesHashes != null) {
                for (Map.Entry<String, String> e : filesHashes.entrySet()) {
                    filesObj.put(e.getKey(), e.getValue());
                }
            }
            obj.put("filesHashes", filesObj);

            JSONObject portableObj = portableSnapshot != null
                    ? portableSnapshot.toPortableJournalJson()
                    : new JSONObject();
            obj.put("priorPortableSnapshot", portableObj);

            String canonical = canonicalJsonString(obj, "contentSha256");
            String digest = sha256Hex(canonical.getBytes(Charset.forName("UTF-8")));
            obj.put("contentSha256", digest);
            return obj.toString(2);
        } catch (JSONException e) {
            throw new IOException("Failed serializing transaction journal", e);
        }
    }

    private ParsedJournal parseSnapshotJournal(File snapDir, String[] errOut) {
        if (snapDir == null || !snapDir.isDirectory()) {
            if (errOut != null) errOut[0] = "MISSING_TRANSACTION_JOURNAL";
            return null;
        }
        File[] children = mIoOps.listDir(snapDir);
        if (children == null) {
            if (errOut != null) errOut[0] = "UNREADABLE_SNAPSHOT_DIR";
            return null;
        }
        List<File> seqFiles = new ArrayList<>();
        File legacyFile = null;
        for (File child : children) {
            if (!child.isFile()) {
                continue;
            }
            String name = child.getName();
            if (name == null || name.contains(".tmp.") || name.contains(".prev.") || name.endsWith(".prev")) {
                continue;
            }
            if (name.startsWith("journal_") && name.endsWith(".json")) {
                seqFiles.add(child);
            } else if (TRANSACTION_JOURNAL_FILE.equals(name)) {
                legacyFile = child;
            }
        }
        if (seqFiles.isEmpty()) {
            if (legacyFile != null) {
                return parseAndVerifyJournal(legacyFile, 0, null, errOut);
            }
            if (errOut != null) errOut[0] = "MISSING_TRANSACTION_JOURNAL";
            return null;
        }
        Collections.sort(seqFiles, (a, b) -> a.getName().compareTo(b.getName()));
        Set<Integer> seenSeqs = new HashSet<>();
        String commonTxId = null;
        ParsedJournal highest = null;
        for (File f : seqFiles) {
            Matcher m = SEQ_JOURNAL_PATTERN.matcher(f.getName());
            if (!m.matches()) {
                if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                return null;
            }
            int seq;
            JournalPhase expectedPhase;
            try {
                seq = Integer.parseInt(m.group(1));
                expectedPhase = JournalPhase.valueOf(m.group(2));
            } catch (IllegalArgumentException e) {
                if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                return null;
            }
            if (seq < 1 || !seenSeqs.add(seq)) {
                if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                return null;
            }
            ParsedJournal parsed = parseAndVerifyJournal(f, seq, expectedPhase, errOut);
            if (parsed == null) {
                return null;
            }
            if (commonTxId == null) {
                commonTxId = parsed.txId;
            } else if (!commonTxId.equals(parsed.txId)) {
                if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                return null;
            }
            if (highest == null || parsed.seq > highest.seq) {
                highest = parsed;
            }
        }
        return highest;
    }

    private static ParsedJournal parseAndVerifyJournal(File journalFile, int expectedSeq, JournalPhase expectedPhase, String[] errOut) {
        if (journalFile == null || !journalFile.isFile()) {
            if (errOut != null) errOut[0] = "MISSING_TRANSACTION_JOURNAL";
            return null;
        }
        String raw;
        try {
            raw = readUtf8File(journalFile, MAX_JOURNAL_FILE_BYTES);
        } catch (IOException e) {
            if (errOut != null) errOut[0] = "UNREADABLE_TRANSACTION_JOURNAL";
            return null;
        }
        try {
            JSONTokener tokener = new JSONTokener(raw.trim());
            Object rootObj = tokener.nextValue();
            if (!(rootObj instanceof JSONObject) || tokener.nextClean() != 0) {
                if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                return null;
            }
            JSONObject obj = (JSONObject) rootObj;
            Integer schemaVer = VotData.toExactInt(obj.opt("schemaVersion"));
            if (schemaVer == null || schemaVer != TRANSACTION_JOURNAL_SCHEMA_VERSION) {
                if (errOut != null) errOut[0] = "INVALID_JOURNAL_SCHEMA_VERSION";
                return null;
            }
            String txId = obj.optString("txId", "");
            if (txId.isEmpty() || !(obj.opt("txId") instanceof String)) {
                if (errOut != null) errOut[0] = "INVALID_JOURNAL_TX_ID";
                return null;
            }
            Object rawPhase = obj.opt("phase");
            if (!(rawPhase instanceof String)) {
                if (errOut != null) errOut[0] = "INVALID_JOURNAL_PHASE";
                return null;
            }
            JournalPhase phase;
            try {
                phase = JournalPhase.valueOf((String) rawPhase);
            } catch (IllegalArgumentException e) {
                if (errOut != null) errOut[0] = "UNKNOWN_JOURNAL_PHASE";
                return null;
            }
            if (expectedPhase != null && phase != expectedPhase) {
                if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                return null;
            }
            if (expectedSeq > 0 && obj.has("seq")) {
                Integer parsedSeq = VotData.toExactInt(obj.opt("seq"));
                if (parsedSeq == null || parsedSeq != expectedSeq) {
                    if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
                    return null;
                }
            }
            if (!(obj.opt("hasSharedPrefs") instanceof Boolean)
                    || !(obj.opt("hasFiles") instanceof Boolean)
                    || !(obj.opt("hasPortableVot") instanceof Boolean)) {
                if (errOut != null) errOut[0] = "INVALID_JOURNAL_DOMAIN_FLAGS";
                return null;
            }
            boolean hasSharedPrefs = obj.getBoolean("hasSharedPrefs");
            boolean hasFiles = obj.getBoolean("hasFiles");
            boolean hasPortableVot = obj.getBoolean("hasPortableVot");
            long timestampMs = obj.optLong("timestampMs", 0L);

            Object rawSha = obj.opt("contentSha256");
            if (!(rawSha instanceof String) || !isValidSha256Hex((String) rawSha)) {
                if (errOut != null) errOut[0] = "MISSING_OR_INVALID_JOURNAL_CHECKSUM";
                return null;
            }
            String expectedSha = ((String) rawSha).toLowerCase(Locale.US);
            String computedSha = sha256Hex(canonicalJsonString(obj, "contentSha256").getBytes(Charset.forName("UTF-8")));
            if (!MessageDigest.isEqual(
                    expectedSha.getBytes(Charset.forName("UTF-8")),
                    computedSha.getBytes(Charset.forName("UTF-8")))) {
                if (errOut != null) errOut[0] = "JOURNAL_CHECKSUM_MISMATCH";
                return null;
            }

            Map<String, String> spHashes = parseHashMap(obj.opt("sharedPrefsFileHashes"), true);
            Map<String, String> filesHashes = parseHashMap(obj.opt("filesHashes"), false);
            if (spHashes == null || filesHashes == null) {
                if (errOut != null) errOut[0] = "INVALID_JOURNAL_HASH_MAP";
                return null;
            }

            Object rawPortable = obj.opt("priorPortableSnapshot");
            if (!(rawPortable instanceof JSONObject)) {
                if (errOut != null) errOut[0] = "INVALID_JOURNAL_PORTABLE_SNAPSHOT";
                return null;
            }
            JSONObject portableJson = (JSONObject) rawPortable;
            VotData.PortableSnapshot priorPortable = null;
            if (portableJson.length() > 0) {
                priorPortable = VotData.PortableSnapshot.fromPortableJournalJson(portableJson);
                if (priorPortable == null) {
                    if (errOut != null) errOut[0] = "INVALID_JOURNAL_PORTABLE_SNAPSHOT";
                    return null;
                }
            } else if (hasPortableVot) {
                if (errOut != null) errOut[0] = "MISSING_JOURNAL_PORTABLE_SNAPSHOT";
                return null;
            }

            return new ParsedJournal(expectedSeq, txId, phase, timestampMs, hasSharedPrefs, hasFiles, hasPortableVot,
                    spHashes, filesHashes, priorPortable);
        } catch (JSONException | IOException e) {
            if (errOut != null) errOut[0] = "CORRUPT_TRANSACTION_JOURNAL";
            return null;
        }
    }

    private static Map<String, String> parseHashMap(Object raw, boolean checkNonSensitive) {
        if (!(raw instanceof JSONObject)) {
            return null;
        }
        JSONObject obj = (JSONObject) raw;
        Map<String, String> out = new TreeMap<>();
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String rel = keys.next();
            if (!isSafeRelativeJournalPath(rel)) {
                return null;
            }
            if (checkNonSensitive && isExcludedSensitivePrefFile(rel)) {
                return null;
            }
            Object v = obj.opt(rel);
            if (!(v instanceof String) || !isValidSha256Hex((String) v)) {
                return null;
            }
            out.put(rel, ((String) v).toLowerCase(Locale.US));
        }
        return Collections.unmodifiableMap(out);
    }

    private static boolean isSafeRelativeJournalPath(String rel) {
        if (rel == null || rel.isEmpty() || rel.startsWith("/") || rel.contains("\\")
                || rel.contains(":") || rel.indexOf('\0') >= 0) {
            return false;
        }
        String[] parts = rel.split("/", -1);
        for (String p : parts) {
            if (p.isEmpty() || ".".equals(p) || "..".equals(p)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidSha256Hex(String hex) {
        if (hex == null || hex.length() != 64) {
            return false;
        }
        for (int i = 0; i < hex.length(); i++) {
            char c = hex.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String canonicalJsonString(Object value, String excludeTopKey) throws JSONException {
        if (value == null || value == JSONObject.NULL) {
            return "null";
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            List<String> keys = new ArrayList<>();
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (excludeTopKey != null && excludeTopKey.equals(k)) {
                    continue;
                }
                keys.add(k);
            }
            Collections.sort(keys);
            StringBuilder sb = new StringBuilder("{");
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                String k = keys.get(i);
                sb.append(JSONObject.quote(k)).append(':').append(canonicalJsonString(obj.opt(k), null));
            }
            sb.append('}');
            return sb.toString();
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < arr.length(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(canonicalJsonString(arr.opt(i), null));
            }
            sb.append(']');
            return sb.toString();
        }
        if (value instanceof String) {
            return JSONObject.quote((String) value);
        }
        if (value instanceof Boolean) {
            return value.toString();
        }
        if (value instanceof Number) {
            return JSONObject.numberToString((Number) value);
        }
        return JSONObject.quote(value.toString());
    }

    private static Map<String, String> computeDirectorySha256Map(File dir) throws IOException {
        Map<String, String> hashes = new TreeMap<>();
        if (dir == null || !dir.isDirectory()) {
            return hashes;
        }
        Map<String, File> files = new TreeMap<>();
        collectAllFilesNormalized(dir, dir, files);
        for (Map.Entry<String, File> entry : files.entrySet()) {
            hashes.put(entry.getKey(), sha256FileHex(entry.getValue()));
        }
        return hashes;
    }

    private static boolean verifySnapshotFilesAgainstJournal(File snapDir, ParsedJournal journal) {
        try {
            File spDir = new File(snapDir, SHARED_PREFS_SUBDIR);
            Map<String, File> actualSp = new TreeMap<>();
            if (spDir.exists()) {
                if (!spDir.isDirectory() || !isSafeChild(snapDir, spDir)) {
                    return false;
                }
                collectAllFilesNormalized(spDir, spDir, actualSp);
            }
            if (!actualSp.keySet().equals(journal.sharedPrefsFileHashes.keySet())) {
                return false;
            }
            for (Map.Entry<String, String> e : journal.sharedPrefsFileHashes.entrySet()) {
                File f = actualSp.get(e.getKey());
                if (f == null || !isSafeChild(spDir, f)) {
                    return false;
                }
                if (!e.getValue().equalsIgnoreCase(sha256FileHex(f))) {
                    return false;
                }
            }

            File filesDir = new File(snapDir, FILES_SUBDIR);
            Map<String, File> actualFiles = new TreeMap<>();
            if (filesDir.exists()) {
                if (!filesDir.isDirectory() || !isSafeChild(snapDir, filesDir)) {
                    return false;
                }
                collectAllFilesNormalized(filesDir, filesDir, actualFiles);
            }
            if (!actualFiles.keySet().equals(journal.filesHashes.keySet())) {
                return false;
            }
            for (Map.Entry<String, String> e : journal.filesHashes.entrySet()) {
                File f = actualFiles.get(e.getKey());
                if (f == null || !isSafeChild(filesDir, f)) {
                    return false;
                }
                if (!e.getValue().equalsIgnoreCase(sha256FileHex(f))) {
                    return false;
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void collectAllFilesNormalized(File root, File current, Map<String, File> out) throws IOException {
        File[] children = current.listFiles();
        if (children == null) {
            throw new IOException("Unreadable directory: " + current.getName());
        }
        for (File child : children) {
            if (!isSafeChild(root, child)) {
                throw new IOException("Unsafe child in snapshot: " + child.getName());
            }
            if (child.isDirectory()) {
                collectAllFilesNormalized(root, child, out);
            } else if (child.isFile()) {
                String rel = relativePath(root, child);
                if (rel == null) {
                    throw new IOException("Invalid relative path in snapshot: " + child.getName());
                }
                out.put(rel.replace(File.separatorChar, '/'), child);
            }
        }
    }

    private static String sha256FileHex(File file) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        byte[] buf = new byte[8192];
        try (FileInputStream in = new FileInputStream(file)) {
            int len;
            while ((len = in.read(buf)) > 0) {
                md.update(buf, 0, len);
            }
        }
        return bytesToHex(md.digest());
    }

    private static String sha256Hex(byte[] bytes) throws IOException {
        try {
            return bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static String bytesToHex(byte[] digest) {
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private File createUniqueSnapshotDir(File recoveryRoot) {
        for (int attempt = 0; attempt < 4; attempt++) {
            File candidate = new File(recoveryRoot, "snap_" + UUID.randomUUID().toString());
            if (candidate.exists()) {
                continue;
            }
            if (candidate.mkdir()) {
                return candidate;
            }
        }
        return null;
    }

    private void writeRecoveryManifest(File rollbackRoot, boolean hasSharedPrefs, boolean hasFiles,
                                       boolean hasPortableVot, File rollbackSharedPrefs, File rollbackFiles,
                                       VotData.PortableSnapshot portableSnapshot) throws IOException {
        JSONObject manifest = new JSONObject();
        try {
            manifest.put("timestampMs", System.currentTimeMillis());
            manifest.put("hasSharedPrefs", hasSharedPrefs);
            manifest.put("hasFiles", hasFiles);
            manifest.put("hasPortableVot", hasPortableVot);

            JSONArray prefsNames = new JSONArray();
            if (rollbackSharedPrefs.isDirectory()) {
                collectRelativeFileNames(rollbackSharedPrefs, rollbackSharedPrefs, prefsNames);
            }
            manifest.put("sharedPrefsFiles", prefsNames);

            JSONArray filesDirs = new JSONArray();
            if (rollbackFiles.isDirectory()) {
                File[] dirs = rollbackFiles.listFiles();
                if (dirs != null) {
                    for (File d : dirs) {
                        if (d.isDirectory()) {
                            filesDirs.put(d.getName());
                        }
                    }
                }
            }
            manifest.put("filesDirs", filesDirs);

            JSONObject portableFlags = new JSONObject();
            if (portableSnapshot != null) {
                for (Map.Entry<String, String> entry : portableSnapshot.toNonSecretManifestFlags().entrySet()) {
                    portableFlags.put(entry.getKey(), entry.getValue());
                }
            }
            manifest.put("portableKeys", portableFlags);

            writeUtf8File(new File(rollbackRoot, RECOVERY_MANIFEST_FILE), manifest.toString(2));
        } catch (JSONException e) {
            throw new IOException("Failed serializing recovery manifest", e);
        }
    }

    private static void collectRelativeFileNames(File root, File current, JSONArray out) {
        File[] children = current.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectRelativeFileNames(root, child, out);
            } else if (child.isFile()) {
                String rel = relativePath(root, child);
                if (rel != null) {
                    out.put(rel);
                }
            }
        }
    }

    private void writePendingRecoveryMarker(File recoveryRoot, File rollbackRoot, String errorCode,
                                            boolean sharedPrefsRollbackOk, boolean filesRollbackOk,
                                            boolean portableRollbackOk) {
        JSONObject marker = new JSONObject();
        try {
            marker.put("timestampMs", System.currentTimeMillis());
            marker.put("recoverySnapshotPath", rollbackRoot.getAbsolutePath());
            marker.put("errorCode", errorCode != null ? errorCode : "ROLLBACK_FAILED");
            marker.put("sharedPrefsRollbackOk", sharedPrefsRollbackOk);
            marker.put("filesRollbackOk", filesRollbackOk);
            marker.put("portableRollbackOk", portableRollbackOk);
            writeUtf8File(new File(recoveryRoot, PENDING_RECOVERY_FILE), marker.toString(2));
        } catch (Exception ex) {
            Log.w(TAG, "Failed writing pending_recovery.json: " + ex.getMessage());
        }
    }

    private boolean rollbackAndVerifySharedPrefs(File rollbackSharedPrefs) {
        try {
            deleteNonSensitiveFilesStrict(mSharedPrefsDir);
            if (rollbackSharedPrefs.isDirectory()) {
                copyNonSensitivePrefsDirStrict(rollbackSharedPrefs, mSharedPrefsDir);
            }
            return verifyNonSensitiveSharedPrefsMatch(rollbackSharedPrefs, mSharedPrefsDir);
        } catch (Exception ex) {
            Log.w(TAG, "Rollback of shared_prefs failed: " + ex.getMessage());
            return false;
        }
    }

    private boolean rollbackAndVerifyFiles(File rollbackFiles) {
        if (mFilesDir == null) {
            return true;
        }
        try {
            deleteAllowedFilesDirsStrict(mFilesDir);
            if (rollbackFiles.isDirectory()) {
                copyAllowedFilesDirStrict(rollbackFiles, mFilesDir);
            }
            return verifyAllowedFilesMatch(rollbackFiles, mFilesDir);
        } catch (Exception ex) {
            Log.w(TAG, "Rollback of files failed: " + ex.getMessage());
            return false;
        }
    }

    private boolean rollbackAndVerifyPortable(VotData votData, VotData.PortableSnapshot portableSnapshot,
                                              VotData.PortableApplyOutcome portableOutcome) {
        if (votData == null || portableSnapshot == null) {
            return false;
        }
        if (portableOutcome != null && portableOutcome.isRecoveryRequired()) {
            return false;
        }
        if (portableOutcome != null
                && portableOutcome.getStatus() == VotData.PortableApplyOutcome.Status.ROLLED_BACK
                && portableOutcome.isRollbackVerified()) {
            return votData.verifyPortableSnapshot(portableSnapshot);
        }
        return votData.restorePortableSnapshot(portableSnapshot);
    }

    private static boolean verifyNonSensitiveSharedPrefsMatch(File expectedDir, File actualDir) {
        java.util.Map<String, File> expectedFiles = new java.util.LinkedHashMap<>();
        if (expectedDir != null && expectedDir.isDirectory()) {
            collectNonSensitiveFiles(expectedDir, expectedDir, expectedFiles);
        }
        java.util.Map<String, File> actualFiles = new java.util.LinkedHashMap<>();
        if (actualDir != null && actualDir.isDirectory()) {
            collectNonSensitiveFiles(actualDir, actualDir, actualFiles);
        }
        if (!expectedFiles.keySet().equals(actualFiles.keySet())) {
            return false;
        }
        for (Map.Entry<String, File> entry : expectedFiles.entrySet()) {
            File actual = actualFiles.get(entry.getKey());
            if (!filesEqualByteForByte(entry.getValue(), actual)) {
                return false;
            }
        }
        return true;
    }

    private static void collectNonSensitiveFiles(File root, File current, Map<String, File> out) {
        File[] children = current.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (isExcludedSensitivePrefFile(child.getName())) {
                continue;
            }
            if (child.isDirectory()) {
                collectNonSensitiveFiles(root, child, out);
            } else if (child.isFile()) {
                String rel = relativePath(root, child);
                if (rel != null) {
                    out.put(rel, child);
                }
            }
        }
    }

    private static boolean verifyAllowedFilesMatch(File expectedFilesRoot, File actualFilesRoot) {
        for (String allowedDir : Utils.BACKUP_DIRS) {
            File expectedSub = expectedFilesRoot != null ? new File(expectedFilesRoot, allowedDir) : null;
            File actualSub = actualFilesRoot != null ? new File(actualFilesRoot, allowedDir) : null;
            boolean expectedExists = expectedSub != null && expectedSub.exists();
            boolean actualExists = actualSub != null && actualSub.exists();
            if (!expectedExists && !actualExists) {
                continue;
            }
            if (expectedExists != actualExists) {
                return false;
            }
            if (!expectedSub.isDirectory() || !actualSub.isDirectory()) {
                return false;
            }
            Map<String, File> expectedTree = new java.util.LinkedHashMap<>();
            Map<String, File> actualTree = new java.util.LinkedHashMap<>();
            collectAllFiles(expectedSub, expectedSub, expectedTree);
            collectAllFiles(actualSub, actualSub, actualTree);
            if (!expectedTree.keySet().equals(actualTree.keySet())) {
                return false;
            }
            for (Map.Entry<String, File> entry : expectedTree.entrySet()) {
                if (!filesEqualByteForByte(entry.getValue(), actualTree.get(entry.getKey()))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void collectAllFiles(File root, File current, Map<String, File> out) {
        File[] children = current.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                collectAllFiles(root, child, out);
            } else if (child.isFile()) {
                String rel = relativePath(root, child);
                if (rel != null) {
                    out.put(rel, child);
                }
            }
        }
    }

    private static boolean filesEqualByteForByte(File a, File b) {
        if (a == null || b == null || !a.isFile() || !b.isFile()) {
            return false;
        }
        if (a.length() != b.length()) {
            return false;
        }
        byte[] bufA = new byte[4096];
        byte[] bufB = new byte[4096];
        try (FileInputStream inA = new FileInputStream(a);
             FileInputStream inB = new FileInputStream(b)) {
            while (true) {
                int readA = readFullyChunk(inA, bufA);
                int readB = readFullyChunk(inB, bufB);
                if (readA != readB) {
                    return false;
                }
                if (readA <= 0) {
                    return true;
                }
                for (int i = 0; i < readA; i++) {
                    if (bufA[i] != bufB[i]) {
                        return false;
                    }
                }
            }
        } catch (IOException e) {
            return false;
        }
    }

    private static int readFullyChunk(FileInputStream in, byte[] buf) throws IOException {
        int offset = 0;
        while (offset < buf.length) {
            int n = in.read(buf, offset, buf.length - offset);
            if (n < 0) {
                break;
            }
            offset += n;
        }
        return offset;
    }

    private boolean deleteDirBestEffort(File target) {
        if (target == null || !target.exists()) {
            return true;
        }
        try {
            deleteDirRecursiveStrict(target);
            return !target.exists();
        } catch (IOException e) {
            Log.w(TAG, "Cleanup failed for " + target.getName() + ": " + e.getMessage());
            return false;
        }
    }

    private boolean validateBackupSubtree(File srcRoot, File dstRoot, boolean isSharedPrefs) {
        Set<String> seenCanonical = new HashSet<>();
        return validateSubtreeRecursive(srcRoot, srcRoot, dstRoot, seenCanonical, isSharedPrefs);
    }

    private boolean validateSubtreeRecursive(File root, File current, File dstRoot,
                                             Set<String> seenCanonical, boolean isSharedPrefs) {
        if (!isSafeChild(root, current)) {
            return false;
        }
        try {
            String canonical = current.getCanonicalPath();
            if (!seenCanonical.add(canonical)) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }

        if (current.isDirectory()) {
            File[] children = mIoOps.listDir(current);
            if (children == null) {
                return false;
            }
            for (File child : children) {
                if (!validateSubtreeRecursive(root, child, dstRoot, seenCanonical, isSharedPrefs)) {
                    return false;
                }
            }
            return true;
        }

        if (!current.isFile()) {
            return false;
        }
        if (isSharedPrefs && isExcludedSensitivePrefFile(current.getName())) {
            return true;
        }
        if (!current.canRead()) {
            return false;
        }
        if (dstRoot != null) {
            String relPath = relativePath(root, current);
            if (relPath == null) {
                return false;
            }
            File dstTarget = new File(dstRoot, relPath);
            if (!isSafeChild(dstRoot, dstTarget)) {
                return false;
            }
        }
        return true;
    }

    private static String relativePath(File root, File child) {
        try {
            String rootCan = root.getCanonicalPath();
            String childCan = child.getCanonicalPath();
            String prefix = rootCan.endsWith(File.separator) ? rootCan : rootCan + File.separator;
            if (!childCan.startsWith(prefix)) {
                return null;
            }
            return childCan.substring(prefix.length());
        } catch (IOException e) {
            return null;
        }
    }

    private File[] listDirStrict(File dir) throws IOException {
        if (dir == null || !dir.exists()) {
            return null;
        }
        if (!dir.isDirectory()) {
            throw new IOException("Directory unreadable or not a directory: " + dir.getName());
        }
        File[] children = mIoOps.listDir(dir);
        if (children == null) {
            throw new IOException("Directory unreadable or not a directory: " + dir.getName());
        }
        return children;
    }

    private void deleteNonSensitiveFilesStrict(File dir) throws IOException {
        File[] children = listDirStrict(dir);
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                deleteDirRecursiveStrict(child);
            } else if (!isExcludedSensitivePrefFile(child.getName())) {
                mIoOps.deleteFile(child);
            }
        }
    }

    private void deleteAllowedFilesDirsStrict(File dir) throws IOException {
        File[] children = listDirStrict(dir);
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory() && !RECOVERY_ROOT_DIR_NAME.equals(child.getName())
                    && Helpers.equalsAny(child.getName(), Utils.BACKUP_DIRS)) {
                deleteDirRecursiveStrict(child);
            }
        }
    }

    private void deleteDirRecursiveStrict(File target) throws IOException {
        if (target.isDirectory()) {
            File[] children = listDirStrict(target);
            if (children != null) {
                for (File child : children) {
                    deleteDirRecursiveStrict(child);
                }
            }
        }
        if (target.exists()) {
            mIoOps.deleteFile(target);
        }
    }

    private static void deleteStrict(File target) throws IOException {
        if (target.exists() && !target.delete()) {
            throw new IOException("Unable to delete: " + target.getName());
        }
    }

    private void copyNonSensitivePrefsDirStrict(File srcDir, File dstDir) throws IOException {
        File[] children = listDirStrict(srcDir);
        if (children == null) {
            return;
        }
        if (!dstDir.exists() && !dstDir.mkdirs()) {
            throw new IOException("Unable to create dir: " + dstDir.getName());
        }
        for (File child : children) {
            if (!isSafeChild(srcDir, child)) {
                throw new IOException("Unsafe source path: " + child.getName());
            }
            if (isExcludedSensitivePrefFile(child.getName())) {
                continue;
            }
            File target = new File(dstDir, child.getName());
            if (!isSafeChild(dstDir, target)) {
                throw new IOException("Unsafe target path: " + child.getName());
            }
            if (child.isDirectory()) {
                copyNonSensitivePrefsDirStrict(child, target);
            } else if (child.isFile()) {
                mIoOps.copyFile(child, target);
            } else {
                throw new IOException("Unsupported entry type: " + child.getName());
            }
        }
    }

    private void copyAllowedFilesDirStrict(File srcDir, File dstDir) throws IOException {
        File[] children = listDirStrict(srcDir);
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (!isSafeChild(srcDir, child)) {
                throw new IOException("Unsafe source files path: " + child.getName());
            }
            if (child.isDirectory() && !RECOVERY_ROOT_DIR_NAME.equals(child.getName())
                    && Helpers.equalsAny(child.getName(), Utils.BACKUP_DIRS)) {
                File target = new File(dstDir, child.getName());
                if (!isSafeChild(dstDir, target)) {
                    throw new IOException("Unsafe files target path: " + child.getName());
                }
                copyDirStrict(child, target);
            }
        }
    }

    private void copyDirStrict(File srcDir, File dstDir) throws IOException {
        File[] children = listDirStrict(srcDir);
        if (children == null) {
            return;
        }
        if (!dstDir.exists() && !dstDir.mkdirs()) {
            throw new IOException("Unable to create dir: " + dstDir.getName());
        }
        for (File child : children) {
            if (!isSafeChild(srcDir, child)) {
                throw new IOException("Unsafe source path: " + child.getName());
            }
            File target = new File(dstDir, child.getName());
            if (!isSafeChild(dstDir, target)) {
                throw new IOException("Unsafe target path: " + child.getName());
            }
            if (child.isDirectory()) {
                copyDirStrict(child, target);
            } else if (child.isFile()) {
                mIoOps.copyFile(child, target);
            } else {
                throw new IOException("Unsupported entry type: " + child.getName());
            }
        }
    }

    /**
     * Copies a file strictly and syncs its file descriptor via {@link JournalIoOps#fsync}.
     * Note: On JVM/Android this syncs the file descriptor/stream data rather than guaranteeing
     * filesystem directory-entry power-loss durability.
     */
    private void copyFileRawStrict(File src, File dst) throws IOException {
        if (src == null || dst == null || !src.isFile()) {
            throw new IOException("Missing source file in copyFileRawStrict");
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create parent directory: " + parent.getName());
        }
        long expectedLen = src.length();
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
            out.flush();
            mJournalIoOps.fsync(out);
        }
        if (!dst.isFile() || dst.length() != expectedLen) {
            throw new IOException("Copy verification size mismatch: " + dst.getName());
        }
    }

    private static void writeUtf8File(File file, String content) throws IOException {
        if (file == null || content == null) {
            throw new IOException("Null file or content");
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create parent directory");
        }
        try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), Charset.forName("UTF-8"))) {
            writer.write(content);
        }
    }

    private static String readUtf8File(File file, int maxBytes) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("Missing file");
        }
        if (file.length() > maxBytes) {
            throw new IOException("File exceeds maximum allowed size: " + file.length());
        }
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int len;
            while ((len = in.read(buf)) > 0) {
                total += len;
                if (total > maxBytes) {
                    throw new IOException("Stream exceeds maximum allowed size");
                }
                out.write(buf, 0, len);
            }
            return new String(out.toByteArray(), Charset.forName("UTF-8"));
        }
    }

    public static boolean restoreFromZipFile(Context context, File zipFile) {
        return restoreFromZipFileWithOutcome(context, zipFile).isComplete();
    }

    public static RestoreOutcome restoreFromZipFileWithOutcome(Context context, File zipFile) {
        synchronized (RESTORE_LOCK) {
            if (context == null || zipFile == null || !zipFile.isFile()) {
                return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                        false, false, false, false, false, false, null, "INVALID_ZIP_ARGS");
            }

            BackupAndRestoreManager gateManager = new BackupAndRestoreManager(context);
            RestoreOutcome blocked = gateManager.evaluateBlockingOutcome(gateManager.getRecoveryRoot(), true);
            if (blocked != null) {
                return blocked;
            }

            File cacheDir = context.getCacheDir();
            File baseDir = cacheDir != null ? cacheDir : zipFile.getParentFile();
            File stagingDir = new File(baseDir, "restore_zip_staging_" + UUID.randomUUID().toString());
            if (stagingDir.exists() || !stagingDir.mkdirs()) {
                return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                        false, false, false, false, false, false, null, "ZIP_STAGING_CREATE_FAILED");
            }

            try {
                // Pass 1: Inspect EVERY ZipEntry BEFORE extracting
                boolean hasStructuredDirs = false;
                int entryCount = 0;
                Set<String> rawEntries = new HashSet<>();

                try (ZipInputStream zipIn = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
                    ZipEntry entry;
                    while ((entry = zipIn.getNextEntry()) != null) {
                        entryCount++;
                        if (entryCount > MAX_ZIP_ENTRIES) {
                            return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                    false, false, false, false, false, false, null, "ZIP_TOO_MANY_ENTRIES");
                        }
                        String normalized = normalizeAndValidateZipEntryName(entry.getName(), entry.isDirectory());
                        if (normalized == null) {
                            return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                    false, false, false, false, false, false, null, "ZIP_INVALID_ENTRY_NAME");
                        }
                        if (!rawEntries.add(normalized)) {
                            return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                    false, false, false, false, false, false, null, "ZIP_DUPLICATE_ENTRY");
                        }
                        if (normalized.equals(SHARED_PREFS_SUBDIR)
                                || normalized.startsWith(SHARED_PREFS_SUBDIR + "/")
                                || normalized.equals(FILES_SUBDIR)
                                || normalized.startsWith(FILES_SUBDIR + "/")) {
                            hasStructuredDirs = true;
                        }
                        if (isPortableBackupEntry(normalized) && entry.getSize() > MAX_PORTABLE_VOT_FILE_BYTES) {
                            return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                    false, false, false, false, false, false, null, "ZIP_PORTABLE_OVERSIZE");
                        }
                        zipIn.closeEntry();
                    }
                } catch (IOException e) {
                    Log.w(TAG, "Failed inspecting backup ZIP: " + e.getMessage());
                    return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                            false, false, false, false, false, false, null, "ZIP_INSPECT_IO_ERROR");
                }

                if (entryCount == 0) {
                    return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                            false, false, false, false, false, false, null, "ZIP_EMPTY");
                }

                // Verify canonical destination uniqueness BEFORE extracting
                Set<String> seenCanonicalTargets = new HashSet<>();
                for (String normalized : rawEntries) {
                    File dest = resolveZipEntryTarget(stagingDir, normalized, hasStructuredDirs);
                    if (dest == null || !isSafeChild(stagingDir, dest)) {
                        return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                false, false, false, false, false, false, null, "ZIP_UNSAFE_TARGET");
                    }
                    if (!seenCanonicalTargets.add(dest.getCanonicalPath())) {
                        return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                false, false, false, false, false, false, null, "ZIP_CANONICAL_COLLISION");
                    }
                }

                // Pass 2: Extract safely into stagingDir
                long totalExtractedBytes = 0L;
                try (ZipInputStream zipIn = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
                    ZipEntry entry;
                    byte[] buffer = new byte[4096];
                    while ((entry = zipIn.getNextEntry()) != null) {
                        String normalized = normalizeAndValidateZipEntryName(entry.getName(), entry.isDirectory());
                        if (normalized == null) {
                            return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                    false, false, false, false, false, false, null, "ZIP_INVALID_ENTRY_NAME");
                        }
                        File outFile = resolveZipEntryTarget(stagingDir, normalized, hasStructuredDirs);
                        if (outFile == null || !isSafeChild(stagingDir, outFile)) {
                            return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                    false, false, false, false, false, false, null, "ZIP_UNSAFE_TARGET");
                        }
                        if (entry.isDirectory()) {
                            if (!outFile.exists() && !outFile.mkdirs()) {
                                return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                        false, false, false, false, false, false, null, "ZIP_MKDIR_FAILED");
                            }
                        } else {
                            File parent = outFile.getParentFile();
                            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                                return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                        false, false, false, false, false, false, null, "ZIP_MKDIR_FAILED");
                            }
                            if (!isSafeChild(stagingDir, outFile)) {
                                return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                        false, false, false, false, false, false, null, "ZIP_UNSAFE_TARGET");
                            }
                            boolean isPortable = isPortableBackupEntry(normalized);
                            long entryBytes = 0L;
                            try (FileOutputStream out = new FileOutputStream(outFile)) {
                                int len;
                                while ((len = zipIn.read(buffer)) > 0) {
                                    entryBytes += len;
                                    totalExtractedBytes += len;
                                    if (isPortable && entryBytes > MAX_PORTABLE_VOT_FILE_BYTES) {
                                        return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                                false, false, false, false, false, false, null, "ZIP_PORTABLE_OVERSIZE");
                                    }
                                    if (totalExtractedBytes > MAX_ZIP_UNCOMPRESSED_BYTES) {
                                        return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                                                false, false, false, false, false, false, null, "ZIP_TOTAL_OVERSIZE");
                                    }
                                    out.write(buffer, 0, len);
                                }
                            }
                        }
                        zipIn.closeEntry();
                    }
                } catch (IOException e) {
                    Log.w(TAG, "Failed extracting backup ZIP: " + e.getMessage());
                    return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                            false, false, false, false, false, false, null, "ZIP_EXTRACT_IO_ERROR");
                }

                return new BackupAndRestoreManager(context).restoreFromDirWithOutcome(stagingDir);
            } catch (IOException e) {
                Log.w(TAG, "Backup ZIP validation error: " + e.getMessage());
                return new RestoreOutcome(RestoreOutcome.Status.NO_MUTATION,
                        false, false, false, false, false, false, null, "ZIP_VALIDATION_ERROR");
            } finally {
                // Only delete temporary ZIP extraction staging; never touch .vox_restore_recovery
                FileHelpers.delete(stagingDir);
            }
        }
    }

    private static String normalizeAndValidateZipEntryName(String rawName, boolean isDirectory) {
        if (rawName == null || rawName.isEmpty()) {
            return null;
        }
        if (rawName.contains("\\") || rawName.contains(":") || rawName.startsWith("/") || rawName.indexOf('\0') >= 0) {
            return null;
        }
        String trimmed = rawName;
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] segments = trimmed.split("/", -1);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                return null;
            }
        }
        return isDirectory ? trimmed + "/" : trimmed;
    }

    private static boolean isPortableBackupEntry(String normalizedName) {
        return PORTABLE_VOT_BACKUP_FILE.equals(normalizedName);
    }

    private static File resolveZipEntryTarget(File stagingDir, String normalizedName, boolean hasStructuredDirs) {
        String rel = normalizedName.endsWith("/") ? normalizedName.substring(0, normalizedName.length() - 1) : normalizedName;
        if (isPortableBackupEntry(rel)) {
            return new File(stagingDir, PORTABLE_VOT_BACKUP_FILE);
        }
        if (hasStructuredDirs) {
            return new File(stagingDir, rel);
        }
        return new File(new File(stagingDir, SHARED_PREFS_SUBDIR), rel);
    }

    private void restoreData(String backupName) {
        Log.d(TAG, "App just updated. Restoring data...");
        restoreDataFromDir(getBackupCheck(backupName));
    }

    @VisibleForTesting
    public boolean restoreDataFromDir(File currentBackup) {
        RestoreOutcome outcome = restoreFromDirWithOutcome(currentBackup);
        if (!outcome.isComplete()) {
            Log.d(TAG, "Restore failed: " + outcome.getErrorCode());
            if (isRecoveryBlockedError(outcome.getErrorCode())) {
                MessageHelpers.showLongMessage(mContext, formatRecoveryBlockedMessage(mContext, outcome));
            } else if (outcome.isRecoveryRequired()) {
                MessageHelpers.showLongMessage(mContext, formatRecoveryFailedMessage(mContext, outcome));
            } else {
                MessageHelpers.showLongMessage(mContext, "Oops. Backup folder is empty.");
            }
            return false;
        }

        MessageHelpers.showMessage(mContext, R.string.msg_done);

        // NOTE: Don't restart the app, just kill. The reboot will broke the files.
        // To apply settings we need to kill the app
        if (mExitScheduler != null) {
            mExitScheduler.run();
        }
        return true;
    }

    /**
     * Fix file names from other app versions
     */
    private void fixFileNamesStrict(File dataDir) throws IOException {
        Collection<File> files = FileHelpers.listFileTree(dataDir);

        String suffix = "_preferences.xml";
        String targetName = mContext.getPackageName() + suffix;

        for (File file : files) {
            if (file.getName().endsWith(suffix) && !file.getName().endsWith(targetName)) {
                File renamed = new File(file.getParentFile(), targetName);
                mIoOps.copyFile(file, renamed);
                mIoOps.deleteFile(file);
            }
        }
    }

    private void verifyStoragePermissionsAndReturn() {
        if (mContext instanceof MotherActivity) {
            ((MotherActivity) mContext).addOnPermissions(this);

            PermissionHelpers.verifyStoragePermissions(mContext);
        }
    }

    private File getBackup() {
        File currentBackup = null;

        for (File backupDir : getBackupDirs()) {
            currentBackup = backupDir;
            break;
        }

        return currentBackup;
    }

    private File getBackupCheck(String backupName) {
        File currentBackup = null;

        for (File backupDir : getBackupDirs()) {
            File parentFile = backupDir.getParentFile(); // backupDir: /data/<app_id>/Backup

            if (parentFile == null) {
                continue;
            }

            if (backupDir.exists() && Helpers.equals(parentFile.getName(), backupName)) {
                currentBackup = backupDir;
                break;
            }
        }

        return currentBackup;
    }

    private File getBackupCheck() {
        for (File backupDir : getBackupDirs()) {
            if (backupDir.exists()) {
                return backupDir.getParentFile();
            }
        }

        return null;
    }

    @Override
    public void onPermissions(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == PermissionHelpers.REQUEST_EXTERNAL_STORAGE) {
            if (grantResults.length >= 1 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "REQUEST_EXTERNAL_STORAGE permission has been granted");

                if (mPendingHandler != null) {
                    mPendingHandler.run();
                    mPendingHandler = null;
                }
            }
        }
    }

    public String getBackupRootPath() {
        // NOTE: Android 11+ only backup through the file manager (no shared dir)
        if (hasAccessOnlyToAppFolders() && VERSION.SDK_INT > 29) {
            String backupZipName = GeneralData.instance(mContext).getBackupZipName();
            backupZipName = backupZipName != null ? "/" + backupZipName : "";
            return Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS).getAbsolutePath()
                    + "/" + BackupAndRestoreHelper.BACKUP_FOLDER_NAME + backupZipName;
        }

        return getRestoreRootPath();
    }

    public String getRestoreRootPath() {
        // NOTE: Android 11+ only restore through the file manager (no shared dir)
        if (hasAccessOnlyToAppFolders()) {
            return getExternalStorageDirectory().toString();
        }

        return String.format("%s/data", getExternalStorageDirectory());
    }

    public void getBackupNames(OnBackupNames callback) {
        if (FileHelpers.isExternalStorageReadable()) {
            if (hasStoragePermissions(mContext)) {
                if (hasAccessOnlyToAppFolders()) {
                    // Try to restore externally copied backup zip (if any)
                    unpackBackupZip();
                }
                callback.onBackupNames(getBackupNames());
            } else {
                mPendingHandler = () -> callback.onBackupNames(getBackupNames());
                verifyStoragePermissionsAndReturn();
            }
        }
    }

    private List<String> getBackupNames() {
        List<String> names = new ArrayList<>();

        for (File backupDir : getBackupDirs()) {
            File parentFile = backupDir.getParentFile();

            if (parentFile == null) {
                continue;
            }

            if (backupDir.exists()) {
                names.add(parentFile.getName());
            }
        }

        return names;
    }

    private List<File> getBackupDirs() {
        initBackupDirs();

        return mBackupDirs;
    }

    private boolean hasStoragePermissions(Context context) {
        return hasAccessOnlyToAppFolders() || PermissionHelpers.hasStoragePermissions(context);
    }

    public boolean hasBackup() {
        return getBackupCheck() != null;
    }

    // Android 11+: only backup through the file manager (no shared dir)
    private boolean hasAccessOnlyToAppFolders() {
        return AppInfoHelpers.getRealSdkVersion(mContext) > 29 || mForceApi30;
    }

    private void saveDataToZip() {
        File mediaDir = getExternalStorageDirectory();
        File dataDir = new File(mediaDir, "data");
        if (dataDir.exists()) {
            File zipFile = new File(mediaDir,  "SmartTubeBackup.zip");
            ZipHelper2.zipDirectory(dataDir, zipFile);
        }
    }

    private void saveDataToZip(File currentBackup) { // /data/<app_id>/Backup
        if (!FileHelpers.isEmpty(currentBackup)) {
            File source = currentBackup.getParentFile();
            if (source != null) {
                File zipFile = new File(source.getParentFile(), source.getName() + ".zip");
                ZipHelper2.zipDirectory(source, zipFile);
            }
        }
    }

    private void unpackBackupZip() {
        File[] files = FileHelpers.getExternalMediaDirectory(mContext).listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().endsWith(".zip")) {
                    mHelper.unpackTempZip(file);
                    // More than one zip file
                    //break;
                }
            }
        }
    }
}
