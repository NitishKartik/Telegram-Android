/*
 * Session file manual connection lifecycle manager (v3).
 *
 * - Keeps session-file accounts strictly offline on cold launch until manually connected
 * - Configurable background auto-disconnect delay (default 30s)
 * - Immediate disconnect on Disconnect & Exit or swipe-closing from Recents
 * - Optional single-active-session mode (disconnects other session accounts on switch/connect)
 * - Duplicate auth-key & user-ID lookup helpers
 */

package org.telegram.messenger;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.LaunchActivity;

public class SessionConnectionManager {

    public static final long DEFAULT_DISCONNECT_DELAY_MS = 30_000L;
    private static final String PREFS_NAME = "session_manager_prefs";
    private static final String KEY_AUTO_DISCONNECT_MS = "auto_disconnect_ms";
    private static final String KEY_SINGLE_ACTIVE = "single_active_session";

    private static volatile long backgroundedAtElapsedMs = 0L;
    private static volatile int lastPromptedAccount = -1;

    private static final Runnable backgroundDisconnectRunnable = () -> {
        if (backgroundedAtElapsedMs != 0L) {
            long delay = getAutoDisconnectDelayMs(ApplicationLoader.applicationContext);
            if (delay >= 0L) {
                long elapsed = SystemClock.elapsedRealtime() - backgroundedAtElapsedMs;
                if (elapsed >= delay - 250L) {
                    disconnectAllNow();
                }
            }
        }
    };

    private SessionConnectionManager() {
    }

    private static SharedPreferences getPrefs(Context context) {
        Context ctx = context != null ? context : ApplicationLoader.applicationContext;
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static long getAutoDisconnectDelayMs(Context context) {
        if (context == null && ApplicationLoader.applicationContext == null) {
            return DEFAULT_DISCONNECT_DELAY_MS;
        }
        return getPrefs(context).getLong(KEY_AUTO_DISCONNECT_MS, DEFAULT_DISCONNECT_DELAY_MS);
    }

    public static void setAutoDisconnectDelayMs(Context context, long delayMs) {
        getPrefs(context).edit().putLong(KEY_AUTO_DISCONNECT_MS, delayMs).apply();
    }

    public static String getAutoDisconnectLabel(Context context) {
        long ms = getAutoDisconnectDelayMs(context);
        if (ms < 0L) return "Disabled";
        if (ms == 0L) return "Immediate";
        if (ms < 60_000L) return (ms / 1000L) + "s";
        return (ms / 60_000L) + " min";
    }

    public static boolean isSingleActiveSession(Context context) {
        if (context == null && ApplicationLoader.applicationContext == null) {
            return false;
        }
        return getPrefs(context).getBoolean(KEY_SINGLE_ACTIVE, false);
    }

    public static void setSingleActiveSession(Context context, boolean enabled) {
        getPrefs(context).edit().putBoolean(KEY_SINGLE_ACTIVE, enabled).apply();
    }

    public static boolean isSessionFileAccount(int account) {
        if (account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return false;
        }
        return UserConfig.getInstance(account).isSessionFileAccount;
    }

    public static boolean isConnected(int account) {
        if (!isSessionFileAccount(account)) {
            return true;
        }
        return UserConfig.getInstance(account).sessionFileConnected;
    }

    public static boolean hasAnySessionFileAccount() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isClientActivated() && cfg.isSessionFileAccount) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasAnyConnectedSessionFileAccount() {
        return getConnectedSessionCount() > 0;
    }

    public static int getConnectedSessionCount() {
        int count = 0;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isClientActivated() && cfg.isSessionFileAccount && cfg.sessionFileConnected) {
                count++;
            }
        }
        return count;
    }

    public static int findSlotByAuthKeyId(long keyId) {
        if (keyId == 0L) {
            return -1;
        }
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig cfg = UserConfig.getInstance(a);
            if (!cfg.isClientActivated()) {
                continue;
            }
            if (cfg.sessionKeyFingerprint == keyId) {
                return a;
            }
            try {
                long liveKeyId = ConnectionsManager.getInstance(a).getCurrentAuthKeyId();
                if (liveKeyId != 0L && liveKeyId == keyId) {
                    cfg.sessionKeyFingerprint = liveKeyId;
                    return a;
                }
            } catch (Throwable ignore) {
            }
        }
        return -1;
    }

    public static int findSlotByUserId(long userId, int excludeSlot) {
        if (userId == 0L) {
            return -1;
        }
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (a == excludeSlot) {
                continue;
            }
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isClientActivated() && cfg.getClientUserId() == userId) {
                return a;
            }
        }
        return -1;
    }

    public static void disconnectOthers(int keepAccount) {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (a == keepAccount) {
                continue;
            }
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isClientActivated() && cfg.isSessionFileAccount && cfg.sessionFileConnected) {
                disconnect(a);
            }
        }
    }

    public static void connect(int account) {
        if (!isSessionFileAccount(account)) {
            return;
        }
        UserConfig cfg = UserConfig.getInstance(account);
        if (!cfg.isClientActivated()) {
            return;
        }
        if (isSingleActiveSession(ApplicationLoader.applicationContext)) {
            disconnectOthers(account);
        }
        cfg.sessionFileConnected = true;
        ConnectionsManager cm = ConnectionsManager.getInstance(account);
        AccountProxyConfig.applyToAccount(account, true);
        cm.setManualDisconnect(false);
        cm.setPushConnectionEnabled(false);
        cm.checkConnection();
        cm.updateDcSettings();
        lastPromptedAccount = -1;
        AndroidUtilities.runOnUIThread(() -> {
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.didUpdateConnectionState);
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.mainUserInfoChanged);
        });
    }

    public static void disconnect(int account) {
        if (!isSessionFileAccount(account)) {
            return;
        }
        UserConfig cfg = UserConfig.getInstance(account);
        cfg.sessionFileConnected = false;
        ConnectionsManager.getInstance(account).setManualDisconnect(true);
        if (lastPromptedAccount == account) {
            lastPromptedAccount = -1;
        }
        AndroidUtilities.runOnUIThread(() -> {
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.didUpdateConnectionState);
            NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.mainUserInfoChanged);
        });
    }

    public static void disconnectAllNow() {
        AndroidUtilities.cancelRunOnUIThread(backgroundDisconnectRunnable);
        backgroundedAtElapsedMs = 0L;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isSessionFileAccount && (cfg.sessionFileConnected || ConnectionsManager.getInstance(a).isManualDisconnectRequested())) {
                cfg.sessionFileConnected = false;
                ConnectionsManager.getInstance(a).setManualDisconnect(true);
                final int acc = a;
                AndroidUtilities.runOnUIThread(() -> {
                    NotificationCenter.getInstance(acc).postNotificationName(NotificationCenter.didUpdateConnectionState);
                    NotificationCenter.getInstance(acc).postNotificationName(NotificationCenter.mainUserInfoChanged);
                });
            }
        }
        lastPromptedAccount = -1;
    }

    public static void disconnectAndExit(Activity activity) {
        disconnectAllNow();
        if (activity != null) {
            AndroidUtilities.runOnUIThread(() -> {
                try {
                    activity.finishAffinity();
                } catch (Throwable ignore) {
                    activity.finish();
                }
            }, 80L);
        }
    }

    public static void onAppBackgrounded() {
        if (!hasAnyConnectedSessionFileAccount()) {
            return;
        }
        long delay = getAutoDisconnectDelayMs(ApplicationLoader.applicationContext);
        if (delay < 0L) {
            // Auto-disconnect disabled (manual only)
            return;
        }
        if (delay == 0L) {
            disconnectAllNow();
            return;
        }
        backgroundedAtElapsedMs = SystemClock.elapsedRealtime();
        AndroidUtilities.cancelRunOnUIThread(backgroundDisconnectRunnable);
        AndroidUtilities.runOnUIThread(backgroundDisconnectRunnable, delay);
    }

    public static void onAppResumed() {
        long bgAt = backgroundedAtElapsedMs;
        AndroidUtilities.cancelRunOnUIThread(backgroundDisconnectRunnable);
        backgroundedAtElapsedMs = 0L;
        long delay = getAutoDisconnectDelayMs(ApplicationLoader.applicationContext);
        if (bgAt != 0L && delay >= 0L) {
            long elapsed = SystemClock.elapsedRealtime() - bgAt;
            if (elapsed >= delay) {
                disconnectAllNow();
            }
        }
    }

    public static void maybeShowDisconnectedPrompt(Activity activity, int account) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        UserConfig cfg = UserConfig.getInstance(account);
        if (!cfg.isClientActivated() || !cfg.isSessionFileAccount || cfg.sessionFileConnected) {
            return;
        }
        if (lastPromptedAccount == account) {
            return;
        }
        lastPromptedAccount = account;
        try {
            SessionUiHelper.showDisconnectedDialog(activity, account);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    public static void resetPromptState() {
        lastPromptedAccount = -1;
    }

    public static ArrayList<Integer> getAllActivatedAccountsSorted() {
        ArrayList<Integer> accountNumbers = new ArrayList<>();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (UserConfig.getInstance(a).isClientActivated()) {
                accountNumbers.add(a);
            }
        }
        Collections.sort(accountNumbers, (o1, o2) -> {
            long l1 = UserConfig.getInstance(o1).loginTime;
            long l2 = UserConfig.getInstance(o2).loginTime;
            return Long.compare(l1, l2);
        });
        return accountNumbers;
    }

    public static int getOnlineAccountsCount() {
        int count = 0;
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isClientActivated() && (!cfg.isSessionFileAccount || cfg.sessionFileConnected)) {
                count++;
            }
        }
        return count;
    }

    public static String getSessionDetailsSummary(int account) {
        UserConfig cfg = UserConfig.getInstance(account);
        String fmt = cfg.sessionFormat != null && !cfg.sessionFormat.isEmpty() ? cfg.sessionFormat : "Session File";
        String dc = cfg.sessionDcId > 0 ? "DC " + cfg.sessionDcId : "DC ?";
        String state = cfg.sessionFileConnected ? "Online" : "Offline";
        return fmt + "  •  " + dc + "  •  " + state;
    }

    public static void showStatusBulletin(Activity activity, boolean connected) {
        if (activity instanceof LaunchActivity) {
            String msg = LocaleController.getString(
                    connected ? R.string.SessionFileConnectedNotice : R.string.SessionFileDisconnectedNotice
            );
            BulletinFactory.global().createSimpleBulletin(
                    connected ? R.raw.info : R.raw.passcode_lock_close,
                    msg
            ).show();
        }
    }
}
