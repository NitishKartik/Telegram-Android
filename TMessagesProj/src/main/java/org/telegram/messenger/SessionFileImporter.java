/*
 * Session file & string importer for Telegram Android (v3).
 *
 * Supported formats:
 *  - Telethon .session (SQLite: sessions table)
 *  - Pyrogram v2 .session (SQLite: sessions table)
 *  - Telegram Android tgnet.dat (native binary configVersion <= 13)
 *  - Telethon StringSession (pasted or inside a .txt file)
 *  - Pyrogram v2 session_string (pasted or inside a .txt file)
 *
 * Duplicate protection:
 *  - Blocks identical auth_key before connecting (prevents AUTH_KEY_DUPLICATED)
 *  - Warns if a different session key belongs to an already-added user.id
 */

package org.telegram.messenger;

import android.content.ContentResolver;
import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tlgen.TLGen_InputUser_inputUserSelf;
import org.telegram.tlgen.TLGen_User;
import org.telegram.tlgen.TLGen_users_UserFull;
import org.telegram.tlgen.TLMethod_users_getFullUser;
import org.telegram.ui.ActionBar.BaseFragment;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class SessionFileImporter {

    public static final int REQUEST_CODE_SESSION_FILE = 49123;

    private static final long MAX_SESSION_FILE_BYTES = 20L * 1024L * 1024L;
    private static final int AUTH_KEY_LENGTH = 256;
    private static final int VERIFY_TIMEOUT_SECONDS = 20;
    private static final byte[] SQLITE_MAGIC = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

    private static final Set<String> KNOWN_TEST_IPS = new HashSet<>(Arrays.asList(
            "149.154.175.10",
            "149.154.167.40",
            "149.154.175.117",
            "2001:b28:f23d:f001::e",
            "2001:b28:f23d:f001::a",
            "2001:b28:f23d:f003::c"
    ));

    public static final class ParsedSession {
        public final String formatName;
        public final int dcId;
        public final String serverAddress;
        public final int port;
        public final byte[] authKey;
        public final boolean isTestBackend;
        public final boolean isBot;

        ParsedSession(String formatName, int dcId, String serverAddress, int port,
                      byte[] authKey, boolean isTestBackend, boolean isBot) {
            this.formatName = formatName;
            this.dcId = dcId;
            this.serverAddress = serverAddress != null ? serverAddress : "";
            this.port = port;
            this.authKey = authKey;
            this.isTestBackend = isTestBackend;
            this.isBot = isBot;
        }

        void wipe() {
            if (authKey != null) {
                Arrays.fill(authKey, (byte) 0);
            }
        }
    }

    public static final class ImportResult {
        public final boolean success;
        public final boolean duplicateKey;
        public final boolean duplicateUser;
        public final int existingSlot;
        public final int accountSlot;
        public final TLGen_User user;
        public final String formatName;
        public final int dcId;
        public final long keyFingerprint;
        public final String errorMessage;

        private ImportResult(boolean success, boolean duplicateKey, boolean duplicateUser,
                             int existingSlot, int accountSlot, TLGen_User user,
                             String formatName, int dcId, long keyFingerprint, String errorMessage) {
            this.success = success;
            this.duplicateKey = duplicateKey;
            this.duplicateUser = duplicateUser;
            this.existingSlot = existingSlot;
            this.accountSlot = accountSlot;
            this.user = user;
            this.formatName = formatName;
            this.dcId = dcId;
            this.keyFingerprint = keyFingerprint;
            this.errorMessage = errorMessage;
        }

        static ImportResult ok(int accountSlot, TLGen_User user, String formatName, int dcId, long keyFingerprint) {
            return new ImportResult(true, false, false, -1, accountSlot, user, formatName, dcId, keyFingerprint, null);
        }

        static ImportResult duplicateKey(int existingSlot, String existingName) {
            String msg = "This session key is already added as \"" + existingName + "\".\n\n"
                    + "Importing the same session key twice can cause Telegram to revoke it (AUTH_KEY_DUPLICATED).";
            return new ImportResult(false, true, false, existingSlot, -1, null, null, 0, 0L, msg);
        }

        static ImportResult duplicateUser(int existingSlot, String existingName) {
            return new ImportResult(false, false, true, existingSlot, -1, null, null, 0, 0L, existingName);
        }

        static ImportResult fail(String errorMessage) {
            return new ImportResult(false, false, false, -1, -1, null, null, 0, 0L, errorMessage);
        }
    }

    public interface ImportCallback {
        void onResult(ImportResult result);
    }

    public interface BatchProgressCallback {
        void onProgress(int current, int total, String fileName);
    }

    public interface BatchCallback {
        void onComplete(BatchImportResult result);
    }

    public static final class BatchItemResult {
        public static final int STATUS_IMPORTED = 0;
        public static final int STATUS_DUPLICATE_KEY = 1;
        public static final int STATUS_DUPLICATE_USER = 2;
        public static final int STATUS_FAILED = 3;

        public final String fileName;
        public final int status;
        public final String detail;
        public final int accountSlot;

        BatchItemResult(String fileName, int status, String detail, int accountSlot) {
            this.fileName = fileName != null ? fileName : "session";
            this.status = status;
            this.detail = detail != null ? detail : "";
            this.accountSlot = accountSlot;
        }
    }

    public static final class BatchImportResult {
        public final int totalCount;
        public final int importedCount;
        public final int skippedDuplicateCount;
        public final int failedCount;
        public final int firstImportedSlot;
        public final List<BatchItemResult> items;

        BatchImportResult(int totalCount, int importedCount, int skippedDuplicateCount,
                          int failedCount, int firstImportedSlot, List<BatchItemResult> items) {
            this.totalCount = totalCount;
            this.importedCount = importedCount;
            this.skippedDuplicateCount = skippedDuplicateCount;
            this.failedCount = failedCount;
            this.firstImportedSlot = firstImportedSlot;
            this.items = items;
        }
    }

    public static void openFilePicker(BaseFragment fragment) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/octet-stream",
                "application/x-sqlite3",
                "application/vnd.sqlite3",
                "text/plain",
                "*/*"
        });
        fragment.startActivityForResult(intent, REQUEST_CODE_SESSION_FILE);
    }

    public static List<Uri> extractUrisFromIntent(Intent data) {
        List<Uri> uris = new ArrayList<>();
        if (data == null) {
            return uris;
        }
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                ClipData.Item item = clip.getItemAt(i);
                if (item != null && item.getUri() != null) {
                    uris.add(item.getUri());
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        return uris;
    }

    public static String resolveDisplayName(Context context, Uri uri) {
        if (uri == null) {
            return "session";
        }
        if (context != null) {
            Cursor c = null;
            try {
                c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) {
                    String name = c.getString(0);
                    if (name != null && !name.trim().isEmpty()) {
                        return name.trim();
                    }
                }
            } catch (Throwable ignore) {
            } finally {
                if (c != null) {
                    try { c.close(); } catch (Throwable ignore) {}
                }
            }
        }
        String last = uri.getLastPathSegment();
        if (last != null && !last.trim().isEmpty()) {
            int slash = last.lastIndexOf('/');
            return slash >= 0 ? last.substring(slash + 1) : last;
        }
        return "session";
    }

    public static void finalizeImportedAccount(int slot, TLGen_User user, String formatName,
                                               int dcId, long keyFingerprint, boolean keepConnected) {
        MessagesController.getInstance(slot).cleanup();
        ConnectionsManager.getInstance(slot).setUserId(user.id);
        UserConfig cfg = UserConfig.getInstance(slot);
        cfg.clearConfig();
        cfg.isSessionFileAccount = true;
        cfg.sessionFileConnected = keepConnected;
        cfg.sessionKeyFingerprint = keyFingerprint;
        cfg.sessionFormat = formatName;
        cfg.sessionDcId = dcId;
        cfg.syncContacts = false;
        cfg.setCurrentUser(user);
        cfg.saveConfig(true);
        MessagesStorage.getInstance(slot).cleanup(true);
        ArrayList<TLGen_User> users = new ArrayList<>();
        users.add(user);
        MessagesStorage.getInstance(slot).putUsersAndChats(users, null, true, true);
        MessagesController.getInstance(slot).putUser(user, false);
        ContactsController.getInstance(slot).checkAppAccount();
        if (keepConnected) {
            MessagesController.getInstance(slot).checkPromoInfo(true);
            ConnectionsManager.getInstance(slot).updateDcSettings();
            MessagesController.getInstance(slot).loadAppConfig();
            MessagesController.getInstance(slot).loadWebBrowserConfig();
            MessagesController.getInstance(slot).checkPeerColors(false);
        } else {
            ConnectionsManager.getInstance(slot).setManualDisconnect(true);
            NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.didUpdateConnectionState);
            NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.mainUserInfoChanged);
        }
        SessionConnectionManager.resetPromptState();
    }

    public static void importMultipleFromUrisAsync(Context context, List<Uri> uris,
                                                   boolean allowDuplicateUser,
                                                   BatchProgressCallback progressCallback,
                                                   BatchCallback batchCallback) {
        final List<Uri> safeUris = uris != null ? new ArrayList<>(uris) : new ArrayList<>();
        Utilities.globalQueue.postRunnable(() -> {
            List<BatchItemResult> items = new ArrayList<>();
            int imported = 0;
            int skippedDup = 0;
            int failed = 0;
            int firstSlot = -1;
            int total = safeUris.size();

            for (int i = 0; i < total; i++) {
                final Uri uri = safeUris.get(i);
                final int index = i + 1;
                final String fileName = resolveDisplayName(context, uri);

                if (progressCallback != null) {
                    AndroidUtilities.runOnUIThread(() -> progressCallback.onProgress(index, total, fileName));
                }

                ImportResult res = importFromUriBlocking(context, uri, -1, allowDuplicateUser);
                if (res.success && res.user != null) {
                    final CountDownLatch commitLatch = new CountDownLatch(1);
                    final int slot = res.accountSlot;
                    final TLGen_User user = res.user;
                    final String fmt = res.formatName;
                    final int dc = res.dcId;
                    final long fp = res.keyFingerprint;
                    AndroidUtilities.runOnUIThread(() -> {
                        try {
                            finalizeImportedAccount(slot, user, fmt, dc, fp, false);
                        } catch (Throwable t) {
                            FileLog.e(t);
                        } finally {
                            commitLatch.countDown();
                        }
                    });
                    try {
                        commitLatch.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException ignore) {
                    }
                    imported++;
                    if (firstSlot < 0) {
                        firstSlot = slot;
                    }
                    String userLabel = UserObject.getUserName(user);
                    String detail = (userLabel != null && !userLabel.isEmpty() ? userLabel : ("Slot " + (slot + 1)))
                            + " • " + fmt + " (DC " + dc + ")";
                    items.add(new BatchItemResult(fileName, BatchItemResult.STATUS_IMPORTED, detail, slot));
                } else if (res.duplicateKey) {
                    skippedDup++;
                    items.add(new BatchItemResult(fileName, BatchItemResult.STATUS_DUPLICATE_KEY,
                            "Duplicate session key (already in slot " + (res.existingSlot + 1) + ")", res.existingSlot));
                } else if (res.duplicateUser) {
                    skippedDup++;
                    items.add(new BatchItemResult(fileName, BatchItemResult.STATUS_DUPLICATE_USER,
                            "Account \"" + res.errorMessage + "\" already logged in", res.existingSlot));
                } else {
                    failed++;
                    items.add(new BatchItemResult(fileName, BatchItemResult.STATUS_FAILED,
                            res.errorMessage != null ? res.errorMessage : "Import failed", -1));
                }
            }

            final BatchImportResult batchResult = new BatchImportResult(total, imported, skippedDup, failed, firstSlot, items);
            AndroidUtilities.runOnUIThread(() -> {
                if (batchCallback != null) {
                    batchCallback.onComplete(batchResult);
                }
            });
        });
    }

    public static int findFreeAccountSlot() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (!UserConfig.getInstance(a).isClientActivated()) {
                return a;
            }
        }
        return -1;
    }

    public static void importFromUriAsync(Context context, Uri uri, int preferredSlot,
                                          boolean allowDuplicateUser, ImportCallback callback) {
        Utilities.globalQueue.postRunnable(() -> {
            ImportResult result = importFromUriBlocking(context, uri, preferredSlot, allowDuplicateUser);
            AndroidUtilities.runOnUIThread(() -> {
                if (callback != null) {
                    callback.onResult(result);
                }
            });
        });
    }

    public static void importFromStringAsync(String rawSession, int preferredSlot,
                                             boolean allowDuplicateUser, ImportCallback callback) {
        Utilities.globalQueue.postRunnable(() -> {
            ParsedSession parsed = null;
            try {
                parsed = parseStringSession(rawSession);
                if (parsed == null) {
                    deliverFail(callback, "Unrecognized session string. Supported: Telethon StringSession and Pyrogram v2 session string.");
                    return;
                }
                ImportResult res = importParsedSession(parsed, preferredSlot, allowDuplicateUser);
                parsed = null; // wiped inside importParsedSession
                AndroidUtilities.runOnUIThread(() -> {
                    if (callback != null) {
                        callback.onResult(res);
                    }
                });
            } catch (IllegalArgumentException e) {
                deliverFail(callback, e.getMessage() != null ? e.getMessage() : "Invalid session string.");
            } catch (Throwable t) {
                deliverFail(callback, "Failed to parse session string: " + t.getClass().getSimpleName());
            } finally {
                if (parsed != null) {
                    parsed.wipe();
                }
            }
        });
    }

    private static void deliverFail(ImportCallback cb, String msg) {
        AndroidUtilities.runOnUIThread(() -> {
            if (cb != null) {
                cb.onResult(ImportResult.fail(msg));
            }
        });
    }

    private static ImportResult importFromUriBlocking(Context context, Uri uri, int preferredSlot,
                                                      boolean allowDuplicateUser) {
        if (context == null || uri == null) {
            return ImportResult.fail("No session file was selected.");
        }

        File tempFile = null;
        ParsedSession parsed = null;
        try {
            tempFile = copyToTempFile(context.getContentResolver(), uri, context.getCacheDir());
            if (tempFile == null || tempFile.length() == 0) {
                return ImportResult.fail("The selected file is empty or unreadable.");
            }

            if (isSqliteFile(tempFile)) {
                parsed = parseSqliteSession(tempFile);
            } else {
                parsed = parseTgnetDat(tempFile);
                if (parsed == null && tempFile.length() <= 4096) {
                    byte[] raw = readAllBytes(tempFile);
                    try {
                        String text = new String(raw, StandardCharsets.UTF_8).trim();
                        parsed = parseStringSession(text);
                    } finally {
                        Arrays.fill(raw, (byte) 0);
                    }
                }
            }

            if (parsed == null) {
                return ImportResult.fail(
                        "Unsupported or invalid session file. Supported formats: Telethon .session, Pyrogram v2 .session, Android tgnet.dat, or StringSession."
                );
            }
            ImportResult res = importParsedSession(parsed, preferredSlot, allowDuplicateUser);
            parsed = null;
            return res;
        } catch (IllegalArgumentException e) {
            return ImportResult.fail(e.getMessage() != null ? e.getMessage() : "Invalid session file.");
        } catch (Throwable t) {
            return ImportResult.fail("Failed to read session file: " + t.getClass().getSimpleName());
        } finally {
            if (parsed != null) {
                parsed.wipe();
            }
            if (tempFile != null && tempFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
            }
        }
    }

    private static ImportResult importParsedSession(ParsedSession parsed, int preferredSlot,
                                                    boolean allowDuplicateUser) {
        int targetSlot = -1;
        boolean staged = false;
        try {
            if (parsed.isBot) {
                return ImportResult.fail("Bot session files are not supported by Telegram Android user login.");
            }
            if (parsed.dcId < 1 || parsed.dcId > 5) {
                return ImportResult.fail("Session contains an invalid datacenter ID (" + parsed.dcId + ").");
            }
            if (parsed.authKey == null || parsed.authKey.length != AUTH_KEY_LENGTH) {
                return ImportResult.fail("Session authorization key must be exactly 256 bytes.");
            }

            // Layer 1 duplicate check: exact same auth_key fingerprint (before touching Telegram servers!)
            final long keyFingerprint = computeAuthKeyId(parsed.authKey);
            int existingKeySlot = SessionConnectionManager.findSlotByAuthKeyId(keyFingerprint);
            if (existingKeySlot >= 0) {
                String existingName = getAccountLabel(existingKeySlot);
                return ImportResult.duplicateKey(existingKeySlot, existingName);
            }

            targetSlot = selectAccountSlot(preferredSlot);
            if (targetSlot < 0) {
                return ImportResult.fail(
                        "All " + UserConfig.MAX_ACCOUNT_COUNT + " account slots are occupied. Log out of an existing account first."
                );
            }

            final String importedFormat = parsed.formatName;
            final int importedDc = parsed.dcId;

            if (SessionConnectionManager.isSingleActiveSession(ApplicationLoader.applicationContext)) {
                SessionConnectionManager.disconnectOthers(targetSlot);
            }

            ConnectionsManager cm = ConnectionsManager.getInstance(targetSlot);
            UserConfig cfg = UserConfig.getInstance(targetSlot);
            cfg.isSessionFileAccount = true;
            cfg.sessionFileConnected = true;
            cfg.syncContacts = false;

            staged = true;
            boolean nativeOk = cm.importSession(
                    parsed.dcId,
                    parsed.serverAddress,
                    parsed.port,
                    parsed.authKey,
                    parsed.isTestBackend
            );
            parsed.wipe();

            if (!nativeOk) {
                rollbackSlot(targetSlot);
                return ImportResult.fail("Failed to initialize native session state.");
            }

            cm.setManualDisconnect(false);
            cm.setPushConnectionEnabled(false);
            cm.checkConnection();
            cm.updateDcSettings();

            final AtomicReference<TLGen_User> verifiedUser = new AtomicReference<>();
            final AtomicReference<String> rpcError = new AtomicReference<>();
            final CountDownLatch latch = new CountDownLatch(1);

            TLMethod_users_getFullUser req = new TLMethod_users_getFullUser();
            req.id = new TLGen_InputUser_inputUserSelf();

            int reqId = cm.sendRequest(
                    req,
                    (response, error) -> {
                        if (error != null) {
                            rpcError.set(mapRpcError(error.code, error.text));
                        } else if (response instanceof TLGen_users_UserFull) {
                            TLGen_users_UserFull userFull = (TLGen_users_UserFull) response;
                            TLGen_User self = findSelfUser(userFull);
                            if (self == null) {
                                rpcError.set("Telegram did not return an account profile for this session.");
                            } else if (self.bot) {
                                rpcError.set("Bot session files are not supported by Telegram Android user login.");
                            } else {
                                verifiedUser.set(self);
                            }
                        } else {
                            rpcError.set("Unexpected response from Telegram while verifying the session.");
                        }
                        latch.countDown();
                    },
                    ConnectionsManager.RequestFlagFailOnServerErrors
                            | ConnectionsManager.RequestFlagWithoutLogin
                            | ConnectionsManager.RequestFlagEnableUnauthorized
            );

            boolean completed = latch.await(VERIFY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!completed) {
                cm.cancelRequest(reqId, false);
                rollbackSlot(targetSlot);
                return ImportResult.fail("Timed out waiting for Telegram servers. Check your internet connection and API settings.");
            }

            if (rpcError.get() != null) {
                rollbackSlot(targetSlot);
                return ImportResult.fail(rpcError.get());
            }

            TLGen_User user = verifiedUser.get();
            if (user == null) {
                rollbackSlot(targetSlot);
                return ImportResult.fail("Could not verify the session account.");
            }

            // Layer 2 duplicate check: same user.id via a different auth_key
            if (!allowDuplicateUser) {
                int existingUserSlot = SessionConnectionManager.findSlotByUserId(user.id, targetSlot);
                if (existingUserSlot >= 0) {
                    rollbackSlot(targetSlot);
                    return ImportResult.duplicateUser(existingUserSlot, UserObject.getUserName(user));
                }
            }

            return ImportResult.ok(targetSlot, user, importedFormat, importedDc, keyFingerprint);
        } catch (Throwable t) {
            if (staged && targetSlot >= 0) {
                rollbackSlot(targetSlot);
            }
            return ImportResult.fail("Failed to import session: " + t.getClass().getSimpleName());
        } finally {
            parsed.wipe();
        }
    }

    /** Computes standard MTProto auth_key_id (last 8 bytes of SHA-1(authKey), little-endian). */
    public static long computeAuthKeyId(byte[] authKey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] hash = md.digest(authKey);
            return ByteBuffer.wrap(hash, 12, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String getAccountLabel(int slot) {
        try {
            TLGen_User u = UserConfig.getInstance(slot).getCurrentUser();
            String name = u != null ? UserObject.getUserName(u) : null;
            return (name != null && !name.isEmpty()) ? name : ("Account " + (slot + 1));
        } catch (Throwable ignore) {
            return "Account " + (slot + 1);
        }
    }

    private static int selectAccountSlot(int preferredSlot) {
        if (preferredSlot >= 0 && preferredSlot < UserConfig.MAX_ACCOUNT_COUNT
                && !UserConfig.getInstance(preferredSlot).isClientActivated()) {
            return preferredSlot;
        }
        return findFreeAccountSlot();
    }

    private static void rollbackSlot(int slot) {
        try {
            ConnectionsManager cm = ConnectionsManager.getInstance(slot);
            cm.setManualDisconnect(true);
            cm.cleanup(true);
        } catch (Throwable ignore) {
        }
        try {
            UserConfig cfg = UserConfig.getInstance(slot);
            cfg.isSessionFileAccount = false;
            cfg.sessionFileConnected = false;
            cfg.sessionKeyFingerprint = 0L;
            cfg.sessionFormat = null;
            cfg.sessionDcId = 0;
            cfg.clearConfig();
        } catch (Throwable ignore) {
        }
    }

    private static TLGen_User findSelfUser(TLGen_users_UserFull userFull) {
        if (userFull == null || userFull.users == null) {
            return null;
        }
        long targetId = userFull.full_user != null ? userFull.full_user.id : 0;
        for (int i = 0; i < userFull.users.size(); i++) {
            TLGen_User u = userFull.users.get(i);
            if (u != null && (u.self || (targetId != 0 && u.id == targetId))) {
                return u;
            }
        }
        return userFull.users.isEmpty() ? null : userFull.users.get(0);
    }

    private static String mapRpcError(int code, String text) {
        String upper = text != null ? text.toUpperCase() : "";
        if (upper.contains("AUTH_KEY_UNREGISTERED") || upper.contains("SESSION_REVOKED")) {
            return "This session has been revoked or logged out on Telegram.";
        }
        if (upper.contains("AUTH_KEY_DUPLICATED")) {
            return "AUTH_KEY_DUPLICATED: This session key was invalidated because it was used simultaneously by two clients.";
        }
        if (upper.contains("USER_DEACTIVATED")) {
            return "This Telegram account has been deactivated or banned.";
        }
        if (upper.contains("BOT_METHOD_INVALID")) {
            return "Bot session files are not supported by Telegram Android user login.";
        }
        if (upper.contains("API_ID_PUBLISHED_FLOOD")) {
            return "The current API ID is rate-limited by Telegram. Tap API Settings and enter your own API ID & Hash from my.telegram.org.";
        }
        if (text != null && !text.isEmpty()) {
            return "Telegram rejected the session (" + code + ": " + text + ").";
        }
        return "Telegram rejected the session (" + code + ").";
    }

    /**
     * Parses Telethon StringSession (version '1') or Pyrogram v2 session_string.
     */
    public static ParsedSession parseStringSession(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().replaceAll("\\s+", "");
        if (s.length() < 100) {
            return null;
        }

        // Try Telethon StringSession (starts with version char '1')
        if (s.charAt(0) == '1') {
            byte[] data = null;
            try {
                data = Base64.decode(s.substring(1), Base64.URL_SAFE | Base64.NO_WRAP);
                // IPv4: 1 (dc) + 4 (ip) + 2 (port) + 256 (key) = 263 bytes
                // IPv6: 1 (dc) + 16 (ip) + 2 (port) + 256 (key) = 275 bytes
                if (data.length == 263 || data.length == 275) {
                    ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
                    int dcId = bb.get() & 0xFF;
                    int ipLen = data.length == 263 ? 4 : 16;
                    byte[] ipBytes = new byte[ipLen];
                    bb.get(ipBytes);
                    int port = bb.getShort() & 0xFFFF;
                    byte[] authKey = new byte[AUTH_KEY_LENGTH];
                    bb.get(authKey);
                    String ip = InetAddress.getByAddress(ipBytes).getHostAddress();
                    boolean isTest = ip != null && KNOWN_TEST_IPS.contains(ip.trim());
                    if (port <= 0) port = 443;
                    return new ParsedSession("Telethon StringSession", dcId, ip, port, authKey, isTest, false);
                }
            } catch (Throwable ignore) {
            } finally {
                if (data != null) Arrays.fill(data, (byte) 0);
            }
        }

        // Try Pyrogram v2 session_string: >BI?256sQ? (271 bytes) or old >B?256sI? (267 bytes)
        byte[] pyro = null;
        try {
            String padded = s;
            int mod = padded.length() % 4;
            if (mod != 0) {
                padded += "====".substring(mod);
            }
            pyro = Base64.decode(padded, Base64.URL_SAFE | Base64.NO_WRAP);
            if (pyro.length == 271) {
                ByteBuffer bb = ByteBuffer.wrap(pyro).order(ByteOrder.BIG_ENDIAN);
                int dcId = bb.get() & 0xFF;
                bb.getInt(); // api_id
                boolean isTest = bb.get() != 0;
                byte[] authKey = new byte[AUTH_KEY_LENGTH];
                bb.get(authKey);
                bb.getLong(); // user_id
                boolean isBot = bb.get() != 0;
                return new ParsedSession("Pyrogram v2 String", dcId, "", 443, authKey, isTest, isBot);
            } else if (pyro.length == 267) {
                ByteBuffer bb = ByteBuffer.wrap(pyro).order(ByteOrder.BIG_ENDIAN);
                int dcId = bb.get() & 0xFF;
                boolean isTest = bb.get() != 0;
                byte[] authKey = new byte[AUTH_KEY_LENGTH];
                bb.get(authKey);
                bb.getInt(); // user_id (32-bit legacy)
                boolean isBot = bb.get() != 0;
                return new ParsedSession("Pyrogram String", dcId, "", 443, authKey, isTest, isBot);
            }
        } catch (Throwable ignore) {
        } finally {
            if (pyro != null) Arrays.fill(pyro, (byte) 0);
        }

        return null;
    }

    private static File copyToTempFile(ContentResolver resolver, Uri uri, File cacheDir) throws Exception {
        File out = File.createTempFile("tg_session_import_", ".tmp", cacheDir);
        long total = 0;
        byte[] buf = new byte[16 * 1024];
        try (InputStream in = resolver.openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out)) {
            if (in == null) {
                throw new IllegalArgumentException("Could not open the selected file.");
            }
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > MAX_SESSION_FILE_BYTES) {
                    throw new IllegalArgumentException("Session file is too large (max 20 MB).");
                }
                fos.write(buf, 0, read);
            }
            fos.flush();
        } finally {
            Arrays.fill(buf, (byte) 0);
        }
        return out;
    }

    private static boolean isSqliteFile(File file) {
        if (file.length() < SQLITE_MAGIC.length) {
            return false;
        }
        byte[] header = new byte[SQLITE_MAGIC.length];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read = fis.read(header);
            return read == SQLITE_MAGIC.length && Arrays.equals(header, SQLITE_MAGIC);
        } catch (Throwable ignore) {
            return false;
        }
    }

    private static ParsedSession parseSqliteSession(File file) {
        SQLiteDatabase db = null;
        Cursor cursor = null;
        try {
            db = SQLiteDatabase.openDatabase(
                    file.getAbsolutePath(),
                    null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS
            );
            Set<String> cols = getTableColumns(db, "sessions");
            if (cols.isEmpty()) {
                throw new IllegalArgumentException("SQLite database does not contain a 'sessions' table.");
            }

            if (cols.contains("test_mode") && cols.contains("auth_key") && cols.contains("dc_id")) {
                String query = "SELECT dc_id, test_mode, auth_key"
                        + (cols.contains("is_bot") ? ", is_bot" : ", 0")
                        + " FROM sessions LIMIT 1";
                cursor = db.rawQuery(query, null);
                if (!cursor.moveToFirst()) {
                    throw new IllegalArgumentException("Pyrogram session table is empty.");
                }
                int dcId = cursor.getInt(0);
                boolean isTest = cursor.getInt(1) != 0;
                byte[] authKey = cursor.getBlob(2);
                boolean isBot = cursor.getInt(3) != 0;
                if (authKey == null || authKey.length != AUTH_KEY_LENGTH) {
                    throw new IllegalArgumentException("Pyrogram session does not contain a 256-byte auth_key.");
                }
                return new ParsedSession("Pyrogram v2 .session", dcId, "", 443, authKey, isTest, isBot);
            }

            if (cols.contains("dc_id") && cols.contains("auth_key") && cols.contains("server_address")) {
                String query = "SELECT dc_id, server_address, "
                        + (cols.contains("port") ? "port" : "443")
                        + ", auth_key FROM sessions LIMIT 1";
                cursor = db.rawQuery(query, null);
                if (!cursor.moveToFirst()) {
                    throw new IllegalArgumentException("Telethon session table is empty.");
                }
                int dcId = cursor.getInt(0);
                String serverAddress = cursor.getString(1);
                int port = cursor.getInt(2);
                byte[] authKey = cursor.getBlob(3);
                if (authKey == null || authKey.length != AUTH_KEY_LENGTH) {
                    throw new IllegalArgumentException("Telethon session does not contain a 256-byte auth_key.");
                }
                boolean isTest = serverAddress != null && KNOWN_TEST_IPS.contains(serverAddress.trim());
                if (port <= 0 || port > 65535) {
                    port = 443;
                }
                return new ParsedSession("Telethon .session", dcId, serverAddress, port, authKey, isTest, false);
            }

            throw new IllegalArgumentException("Unrecognized SQLite session schema.");
        } finally {
            if (cursor != null) {
                try { cursor.close(); } catch (Throwable ignore) {}
            }
            if (db != null) {
                try { db.close(); } catch (Throwable ignore) {}
            }
        }
    }

    private static Set<String> getTableColumns(SQLiteDatabase db, String table) {
        Set<String> columns = new HashSet<>();
        Cursor c = null;
        try {
            c = db.rawQuery("PRAGMA table_info(" + table + ")", null);
            int nameIdx = c.getColumnIndex("name");
            while (c.moveToNext()) {
                if (nameIdx >= 0) {
                    columns.add(c.getString(nameIdx).toLowerCase());
                }
            }
        } catch (Throwable ignore) {
        } finally {
            if (c != null) {
                try { c.close(); } catch (Throwable ignore) {}
            }
        }
        return columns;
    }

    private static ParsedSession parseTgnetDat(File file) {
        byte[] all = readAllBytes(file);
        if (all.length < 8) {
            return null;
        }
        ByteBuffer buf = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        try {
            int payloadSize = buf.getInt();
            if (payloadSize <= 0 || payloadSize > all.length - 4) {
                return null;
            }
            int endLimit = 4 + payloadSize;
            buf.limit(endLimit);

            int version = buf.getInt();
            if (version < 2 || version > 13) {
                return null;
            }
            boolean testBackend = readTlBool(buf);
            if (version >= 3) readTlBool(buf);
            if (version >= 4) readTlString(buf);
            boolean hasCurrent = readTlBool(buf);
            if (!hasCurrent) {
                throw new IllegalArgumentException("tgnet.dat does not contain an active datacenter.");
            }
            int currentDcId = buf.getInt();
            buf.getInt();
            buf.getInt();
            buf.getLong();
            if (version >= 2) readTlBool(buf);
            if (version >= 5) buf.getInt();
            int sessionsCount = buf.getInt();
            if (sessionsCount < 0 || sessionsCount > 10000) {
                throw new IllegalArgumentException("Corrupted tgnet.dat session list.");
            }
            for (int i = 0; i < sessionsCount; i++) buf.getLong();

            int dcCount = buf.getInt();
            if (dcCount <= 0 || dcCount > 64) {
                throw new IllegalArgumentException("Corrupted tgnet.dat datacenter table.");
            }

            byte[] matchedKey = null;
            String matchedIp = "";
            int matchedPort = 443;

            for (int i = 0; i < dcCount; i++) {
                int dcVersion = buf.getInt();
                if (dcVersion < 2 || dcVersion > 13) {
                    throw new IllegalArgumentException("Unsupported datacenter record version in tgnet.dat.");
                }
                int dcId = buf.getInt();
                if (dcVersion >= 3) buf.getInt();
                if (dcVersion >= 10) buf.getInt();

                String firstIp = "";
                int firstPort = 443;
                int addrLists = dcVersion >= 5 ? 4 : 2;
                for (int b = 0; b < addrLists; b++) {
                    int count = buf.getInt();
                    if (count < 0 || count > 256) {
                        throw new IllegalArgumentException("Corrupted address list in tgnet.dat.");
                    }
                    for (int a = 0; a < count; a++) {
                        String addr = readTlString(buf);
                        int port = buf.getInt();
                        if (dcVersion >= 7) buf.getInt();
                        if (dcVersion >= 11) readTlString(buf);
                        if (b == 0 && firstIp.isEmpty() && addr != null && !addr.isEmpty() && port > 0) {
                            firstIp = addr;
                            firstPort = port;
                        }
                    }
                }
                if (dcVersion >= 6) readTlBool(buf);

                int keyLen = buf.getInt();
                byte[] key = null;
                if (keyLen > 0) {
                    if (keyLen > 4096 || buf.remaining() < keyLen) {
                        throw new IllegalArgumentException("Corrupted authKeyPerm in tgnet.dat.");
                    }
                    key = new byte[keyLen];
                    buf.get(key);
                }

                if (dcVersion >= 4) {
                    buf.getLong();
                } else {
                    int idLen = buf.getInt();
                    if (idLen != 0) buf.getLong();
                }

                int[] tempVersions = new int[]{8, 12};
                for (int tv : tempVersions) {
                    if (dcVersion >= tv) {
                        int tLen = buf.getInt();
                        if (tLen > 0) {
                            if (tLen > 4096 || buf.remaining() < tLen) {
                                throw new IllegalArgumentException("Corrupted temp key in tgnet.dat.");
                            }
                            buf.position(buf.position() + tLen);
                        }
                        buf.getLong();
                    }
                }

                buf.getInt();
                int saltLists = dcVersion >= 13 ? 2 : 1;
                for (int sl = 0; sl < saltLists; sl++) {
                    int sCount = buf.getInt();
                    if (sCount < 0 || sCount > 4096) {
                        throw new IllegalArgumentException("Corrupted salt list in tgnet.dat.");
                    }
                    for (int s = 0; s < sCount; s++) {
                        buf.getInt();
                        buf.getInt();
                        buf.getLong();
                    }
                }

                if (dcId == currentDcId && key != null && key.length == AUTH_KEY_LENGTH) {
                    matchedKey = key;
                    matchedIp = firstIp;
                    matchedPort = firstPort;
                } else if (key != null) {
                    Arrays.fill(key, (byte) 0);
                }
            }

            if (matchedKey == null) {
                throw new IllegalArgumentException("tgnet.dat does not contain a 256-byte permanent key for DC " + currentDcId + ".");
            }
            return new ParsedSession("Android tgnet.dat", currentDcId, matchedIp, matchedPort, matchedKey, testBackend, false);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable t) {
            return null;
        } finally {
            Arrays.fill(all, (byte) 0);
        }
    }

    private static boolean readTlBool(ByteBuffer buf) {
        return buf.getInt() == 0x997275b5;
    }

    private static String readTlString(ByteBuffer buf) {
        int l = buf.get() & 0xFF;
        int padding;
        if (l >= 254) {
            int b1 = buf.get() & 0xFF;
            int b2 = buf.get() & 0xFF;
            int b3 = buf.get() & 0xFF;
            l = b1 | (b2 << 8) | (b3 << 16);
            padding = (4 - (l % 4)) % 4;
        } else {
            padding = (4 - ((l + 1) % 4)) % 4;
        }
        if (l < 0 || l > 65536 || buf.remaining() < l + padding) {
            throw new IllegalArgumentException("Invalid TL string length in tgnet.dat.");
        }
        byte[] strBytes = new byte[l];
        buf.get(strBytes);
        if (padding > 0) buf.position(buf.position() + padding);
        return new String(strBytes, StandardCharsets.UTF_8);
    }

    private static byte[] readAllBytes(File file) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(file.length(), MAX_SESSION_FILE_BYTES));
        byte[] tmp = new byte[8192];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read;
            while ((read = fis.read(tmp)) != -1) {
                bos.write(tmp, 0, read);
            }
        } catch (Throwable ignore) {
        } finally {
            Arrays.fill(tmp, (byte) 0);
        }
        return bos.toByteArray();
    }
}
