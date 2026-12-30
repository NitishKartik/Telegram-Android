/*
 * Session file importer for Telegram Android.
 *
 * Supported formats:
 *  - Telethon .session (SQLite: sessions table)
 *  - Pyrogram v2 .session (SQLite: sessions table)
 *  - Telegram Android tgnet.dat (native binary configVersion <= 13)
 *
 * Security rules:
 *  - Reads strictly via Android Storage Access Framework (ACTION_OPEN_DOCUMENT)
 *  - Enforces a 20 MB maximum file size cap
 *  - Deletes temporary cache copy in finally
 *  - Zeroes sensitive key byte arrays after import
 *  - Never logs auth keys, session data, or credentials
 */

package org.telegram.messenger;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
        public final int accountSlot;
        public final TLGen_User user;
        public final String formatName;
        public final String errorMessage;

        private ImportResult(boolean success, int accountSlot, TLGen_User user,
                             String formatName, String errorMessage) {
            this.success = success;
            this.accountSlot = accountSlot;
            this.user = user;
            this.formatName = formatName;
            this.errorMessage = errorMessage;
        }

        static ImportResult ok(int accountSlot, TLGen_User user, String formatName) {
            return new ImportResult(true, accountSlot, user, formatName, null);
        }

        static ImportResult fail(String errorMessage) {
            return new ImportResult(false, -1, null, null, errorMessage);
        }
    }

    public interface ImportCallback {
        void onResult(ImportResult result);
    }

    public static void openFilePicker(BaseFragment fragment) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/octet-stream",
                "application/x-sqlite3",
                "application/vnd.sqlite3",
                "*/*"
        });
        fragment.startActivityForResult(intent, REQUEST_CODE_SESSION_FILE);
    }

    public static int findFreeAccountSlot() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (!UserConfig.getInstance(a).isClientActivated()) {
                return a;
            }
        }
        return -1;
    }

    public static void importFromUriAsync(Context context, Uri uri, int preferredSlot, ImportCallback callback) {
        Utilities.globalQueue.postRunnable(() -> {
            ImportResult result = importFromUriBlocking(context, uri, preferredSlot);
            AndroidUtilities.runOnUIThread(() -> {
                if (callback != null) {
                    callback.onResult(result);
                }
            });
        });
    }

    private static ImportResult importFromUriBlocking(Context context, Uri uri, int preferredSlot) {
        if (context == null || uri == null) {
            return ImportResult.fail("No session file was selected.");
        }

        File tempFile = null;
        ParsedSession parsed = null;
        int targetSlot = -1;
        boolean staged = false;

        try {
            tempFile = copyToTempFile(context.getContentResolver(), uri, context.getCacheDir());
            if (tempFile == null || tempFile.length() == 0) {
                return ImportResult.fail("The selected file is empty or unreadable.");
            }

            if (isSqliteFile(tempFile)) {
                parsed = parseSqliteSession(tempFile);
            } else {
                parsed = parseTgnetDat(tempFile);
            }

            if (parsed == null) {
                return ImportResult.fail(
                        "Unsupported or invalid session file. Supported formats: Telethon .session, Pyrogram v2 .session, or Telegram Android tgnet.dat."
                );
            }
            if (parsed.isBot) {
                return ImportResult.fail("Bot session files are not supported by Telegram Android user login.");
            }
            if (parsed.dcId < 1 || parsed.dcId > 5) {
                return ImportResult.fail("Session file contains an invalid datacenter ID (" + parsed.dcId + ").");
            }
            if (parsed.authKey == null || parsed.authKey.length != AUTH_KEY_LENGTH) {
                return ImportResult.fail("Session file authorization key must be exactly 256 bytes.");
            }

            targetSlot = selectAccountSlot(preferredSlot);
            if (targetSlot < 0) {
                return ImportResult.fail(
                        "All " + UserConfig.MAX_ACCOUNT_COUNT + " account slots are occupied. Log out of an existing account first."
                );
            }

            ConnectionsManager cm = ConnectionsManager.getInstance(targetSlot);
            UserConfig cfg = UserConfig.getInstance(targetSlot);
            cfg.isSessionFileAccount = true;
            cfg.sessionFileConnected = true;

            staged = true;
            final String importedFormat = parsed.formatName;
            boolean nativeOk = cm.importSession(
                    parsed.dcId,
                    parsed.serverAddress,
                    parsed.port,
                    parsed.authKey,
                    parsed.isTestBackend
            );
            parsed.wipe();
            parsed = null;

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
                return ImportResult.fail("Timed out waiting for Telegram servers. Check your internet connection and try again.");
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

            return ImportResult.ok(targetSlot, user, importedFormat);
        } catch (IllegalArgumentException e) {
            if (staged && targetSlot >= 0) {
                rollbackSlot(targetSlot);
            }
            return ImportResult.fail(e.getMessage() != null ? e.getMessage() : "Invalid session file.");
        } catch (Throwable t) {
            if (staged && targetSlot >= 0) {
                rollbackSlot(targetSlot);
            }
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
            return "AUTH_KEY_DUPLICATED: This session key was invalidated because it was used by two clients at the same time.";
        }
        if (upper.contains("USER_DEACTIVATED")) {
            return "This Telegram account has been deactivated or banned.";
        }
        if (upper.contains("BOT_METHOD_INVALID")) {
            return "Bot session files are not supported by Telegram Android user login.";
        }
        if (text != null && !text.isEmpty()) {
            return "Telegram rejected the session (" + code + ": " + text + ").";
        }
        return "Telegram rejected the session (" + code + ").";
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

            // Pyrogram v2 schema has test_mode / is_bot / user_id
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
                return new ParsedSession("Pyrogram v2", dcId, "", 443, authKey, isTest, isBot);
            }

            // Telethon schema: dc_id, server_address, port, auth_key, takeout_id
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
                return new ParsedSession("Telethon", dcId, serverAddress, port, authKey, isTest, false);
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

    /**
     * Parses native Telegram Android tgnet.dat (configVersion <= 13).
     * Mirrors tgnet/ConnectionsManager::loadConfig and tgnet/Datacenter constructor.
     */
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
            if (version >= 3) {
                readTlBool(buf); // clientBlocked
            }
            if (version >= 4) {
                readTlString(buf); // lastInitSystemLangcode
            }
            boolean hasCurrent = readTlBool(buf);
            if (!hasCurrent) {
                throw new IllegalArgumentException("tgnet.dat does not contain an active datacenter.");
            }
            int currentDcId = buf.getInt();
            buf.getInt(); // timeDifference
            buf.getInt(); // lastDcUpdateTime
            buf.getLong(); // pushSessionId
            if (version >= 2) {
                readTlBool(buf); // registeredForInternalPush
            }
            if (version >= 5) {
                buf.getInt(); // lastServerTime
            }
            int sessionsCount = buf.getInt();
            if (sessionsCount < 0 || sessionsCount > 10000) {
                throw new IllegalArgumentException("Corrupted tgnet.dat session list.");
            }
            for (int i = 0; i < sessionsCount; i++) {
                buf.getLong();
            }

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
                if (dcVersion >= 3) {
                    buf.getInt(); // init version
                }
                if (dcVersion >= 10) {
                    buf.getInt(); // media init version
                }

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
                        if (dcVersion >= 7) {
                            buf.getInt(); // flags
                        }
                        if (dcVersion >= 11) {
                            readTlString(buf); // secret
                        }
                        if (b == 0 && firstIp.isEmpty() && addr != null && !addr.isEmpty() && port > 0) {
                            firstIp = addr;
                            firstPort = port;
                        }
                    }
                }
                if (dcVersion >= 6) {
                    readTlBool(buf); // isCdnDatacenter
                }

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
                    buf.getLong(); // authKeyPermId
                } else {
                    int idLen = buf.getInt();
                    if (idLen != 0) {
                        buf.getLong();
                    }
                }

                // Skip temporary keys (versions 8 and 12)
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

                buf.getInt(); // authorized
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
            return new ParsedSession("Telegram Android tgnet.dat", currentDcId, matchedIp, matchedPort, matchedKey, testBackend, false);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable t) {
            return null;
        } finally {
            Arrays.fill(all, (byte) 0);
        }
    }

    private static boolean readTlBool(ByteBuffer buf) {
        int val = buf.getInt();
        return val == 0x997275b5; // TLRPC boolTrue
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
        if (padding > 0) {
            buf.position(buf.position() + padding);
        }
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
