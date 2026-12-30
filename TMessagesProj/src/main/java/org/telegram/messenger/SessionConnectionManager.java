/*
 * Session file manual connection lifecycle manager.
 *
 * Keeps session-file accounts strictly offline on cold launch until the user
 * explicitly presses Connect, disconnects 30 seconds after the app goes to
 * background, and disconnects immediately when closed from the menu or recents.
 */

package org.telegram.messenger;

import android.app.Activity;
import android.os.SystemClock;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.LaunchActivity;

public class SessionConnectionManager {

    public static final long BACKGROUND_DISCONNECT_DELAY_MS = 30_000L;

    private static volatile long backgroundedAtElapsedMs = 0L;
    private static volatile boolean disconnectRunnablePosted = false;
    private static final Runnable backgroundDisconnectRunnable = () -> {
        disconnectRunnablePosted = false;
        if (backgroundedAtElapsedMs != 0L) {
            long elapsed = SystemClock.elapsedRealtime() - backgroundedAtElapsedMs;
            if (elapsed >= BACKGROUND_DISCONNECT_DELAY_MS - 250L) {
                disconnectAllNow();
            }
        }
    };

    private static volatile int lastPromptedAccount = -1;

    private SessionConnectionManager() {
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
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            UserConfig cfg = UserConfig.getInstance(a);
            if (cfg.isClientActivated() && cfg.isSessionFileAccount && cfg.sessionFileConnected) {
                return true;
            }
        }
        return false;
    }

    public static void connect(int account) {
        if (!isSessionFileAccount(account)) {
            return;
        }
        UserConfig cfg = UserConfig.getInstance(account);
        if (!cfg.isClientActivated()) {
            return;
        }
        cfg.sessionFileConnected = true;
        ConnectionsManager cm = ConnectionsManager.getInstance(account);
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
        disconnectRunnablePosted = false;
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
        backgroundedAtElapsedMs = SystemClock.elapsedRealtime();
        AndroidUtilities.cancelRunOnUIThread(backgroundDisconnectRunnable);
        disconnectRunnablePosted = true;
        AndroidUtilities.runOnUIThread(backgroundDisconnectRunnable, BACKGROUND_DISCONNECT_DELAY_MS);
    }

    public static void onAppResumed() {
        long bgAt = backgroundedAtElapsedMs;
        AndroidUtilities.cancelRunOnUIThread(backgroundDisconnectRunnable);
        disconnectRunnablePosted = false;
        backgroundedAtElapsedMs = 0L;
        if (bgAt != 0L) {
            long elapsed = SystemClock.elapsedRealtime() - bgAt;
            if (elapsed >= BACKGROUND_DISCONNECT_DELAY_MS) {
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
            new AlertDialog.Builder(activity)
                    .setTitle(LocaleController.getString(R.string.SessionFileDisconnectedTitle))
                    .setMessage(LocaleController.getString(R.string.SessionFileDisconnectedMessage))
                    .setPositiveButton(LocaleController.getString(R.string.SessionFileConnect), (d, w) -> connect(account))
                    .setNegativeButton(LocaleController.getString(R.string.SessionFileStayOffline), null)
                    .show();
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    public static void resetPromptState() {
        lastPromptedAccount = -1;
    }

    public static void showStatusBulletin(Activity activity, boolean connected) {
        if (activity instanceof LaunchActivity) {
            String msg = LocaleController.getString(
                    connected ? R.string.SessionFileConnectedNotice : R.string.SessionFileDisconnectedNotice
            );
            BulletinFactory.global().createSimpleBulletin(
                    connected ? R.raw.info : R.raw.ic_delete,
                    msg
            ).show();
        }
    }
}
