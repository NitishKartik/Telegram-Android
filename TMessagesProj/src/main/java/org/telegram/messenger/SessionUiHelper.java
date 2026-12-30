/*
 * Polished native-Telegram-styled dialogs and UI helpers for session-file features.
 */

package org.telegram.messenger;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LaunchActivity;

public class SessionUiHelper {

    public static final int COLOR_ONLINE = 0xFF2ECC71;
    public static final int COLOR_OFFLINE = 0xFFE53935;

    private SessionUiHelper() {
    }

    public static void showDisconnectedDialog(Activity activity, int account) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final Context ctx = activity;

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(2), AndroidUtilities.dp(24), AndroidUtilities.dp(4));

        content.addView(createSubtitle(ctx, LocaleController.getString(R.string.SessionFileDisconnectedSubtitle)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        content.addView(createBulletRow(ctx, R.drawable.msg_secret,
                LocaleController.getString(R.string.SessionFileBulletSavedTitle),
                LocaleController.getString(R.string.SessionFileBulletSavedDesc),
                COLOR_ONLINE),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        content.addView(createBulletRow(ctx, R.drawable.msg_retry,
                LocaleController.getString(R.string.SessionFileBulletManualTitle),
                LocaleController.getString(R.string.SessionFileBulletManualDesc),
                Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        String timerDesc = LocaleController.formatString(
                "SessionFileBulletAutoDesc",
                R.string.SessionFileBulletAutoDesc,
                SessionConnectionManager.getAutoDisconnectLabel(ctx)
        );
        content.addView(createBulletRow(ctx, R.drawable.msg_info,
                LocaleController.getString(R.string.SessionFileBulletAutoTitle),
                timerDesc,
                Theme.getColor(Theme.key_dialogTextGray3)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx);
        builder.setTopAnimation(
                R.raw.passcode_lock_close,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.SessionFileDisconnectedTitle));
        builder.setView(content);
        builder.setPositiveButton(LocaleController.getString(R.string.SessionFileConnect), (d, w) -> {
            SessionConnectionManager.connect(account);
            SessionConnectionManager.showStatusBulletin(activity, true);
        });
        builder.setNegativeButton(LocaleController.getString(R.string.SessionFileStayOffline), null);
        builder.show();
    }

    public static void showImportSessionDialog(Activity activity,
                                               Runnable onChooseFile,
                                               Runnable onPasteString,
                                               Runnable onOpenApiSettings) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final Context ctx = activity;

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(2), AndroidUtilities.dp(24), AndroidUtilities.dp(4));

        content.addView(createSubtitle(ctx, LocaleController.getString(R.string.SessionFileLoginSubtitle)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        content.addView(createBulletRow(ctx, R.drawable.files_folder,
                LocaleController.getString(R.string.SessionFileFormatsTitle),
                LocaleController.getString(R.string.SessionFileFormatsDesc),
                Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        content.addView(createBulletRow(ctx, R.drawable.msg_secret,
                LocaleController.getString(R.string.SessionFileSafeTitle),
                LocaleController.getString(R.string.SessionFileSafeDesc),
                COLOR_ONLINE),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // Subtle warning banner about AUTH_KEY_DUPLICATED
        LinearLayout warningBox = new LinearLayout(ctx);
        warningBox.setOrientation(LinearLayout.HORIZONTAL);
        warningBox.setGravity(Gravity.CENTER_VERTICAL);
        warningBox.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        GradientDrawable warnBg = new GradientDrawable();
        warnBg.setCornerRadius(AndroidUtilities.dp(10));
        warnBg.setColor(Color.argb(28, 229, 57, 53));
        warningBox.setBackground(warnBg);

        ImageView warnIcon = new ImageView(ctx);
        warnIcon.setImageResource(R.drawable.msg_info);
        warnIcon.setColorFilter(new PorterDuffColorFilter(COLOR_OFFLINE, PorterDuff.Mode.MULTIPLY));
        warningBox.addView(warnIcon, LayoutHelper.createLinear(20, 20, Gravity.TOP, 0, 1, 10, 0));

        TextView warnText = new TextView(ctx);
        warnText.setText(LocaleController.getString(R.string.SessionFileDuplicateWarningShort));
        warnText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        warnText.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        warnText.setLineSpacing(AndroidUtilities.dp(2), 1f);
        warningBox.addView(warnText, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        content.addView(warningBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

        // Inline API config status chip
        if (onOpenApiSettings != null) {
            TextView apiLink = new TextView(ctx);
            apiLink.setText("API: " + CustomApiConfig.getSummary(ctx) + "  •  Tap to configure");
            apiLink.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            apiLink.setTypeface(AndroidUtilities.bold());
            apiLink.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
            apiLink.setGravity(Gravity.CENTER);
            apiLink.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(2));
            apiLink.setOnClickListener(v -> onOpenApiSettings.run());
            content.addView(apiLink, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx);
        builder.setTopAnimation(
                R.raw.folder_in,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.SessionFileLoginTitle));
        builder.setView(content);
        builder.setPositiveButton(LocaleController.getString(R.string.SessionFileChooseButton), (d, w) -> {
            if (onChooseFile != null) {
                onChooseFile.run();
            }
        });
        builder.setNeutralButton(LocaleController.getString(R.string.SessionFilePasteString), (d, w) -> {
            if (onPasteString != null) {
                onPasteString.run();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }

    public static void showPasteStringDialog(Activity activity, Utilities.Callback<String> onSubmit) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final Context ctx = activity;

        LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(2), AndroidUtilities.dp(24), AndroidUtilities.dp(4));

        content.addView(createSubtitle(ctx, LocaleController.getString(R.string.SessionStringSubtitle)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        final EditText input = new EditText(ctx);
        input.setHint(LocaleController.getString(R.string.SessionStringHint));
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMinLines(3);
        input.setMaxLines(6);
        input.setGravity(Gravity.TOP | Gravity.LEFT);
        input.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(10));
        input.setBackground(Theme.createRoundRectDrawable(
                AndroidUtilities.dp(10),
                Color.argb(24, 128, 128, 128)
        ));
        content.addView(input, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx);
        builder.setTopAnimation(
                R.raw.folder_in,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.SessionFilePasteString));
        builder.setView(content);
        builder.setPositiveButton(LocaleController.getString(R.string.SessionStringImport), (d, w) -> {
            String value = input.getText() != null ? input.getText().toString().trim() : "";
            if (onSubmit != null) {
                onSubmit.run(value);
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }

    public static void showDuplicateSessionDialog(Activity activity, String message, int existingSlot) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTopAnimation(
                R.raw.error,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.SessionFileDuplicateTitle));
        builder.setMessage(message);
        if (existingSlot >= 0 && existingSlot != UserConfig.selectedAccount && activity instanceof LaunchActivity) {
            builder.setPositiveButton(LocaleController.getString(R.string.SessionFileSwitchAccount), (d, w) -> {
                ((LaunchActivity) activity).switchToAccount(existingSlot, true);
            });
            builder.setNegativeButton(LocaleController.getString(R.string.Close), null);
        } else {
            builder.setPositiveButton(LocaleController.getString(R.string.OK), null);
        }
        builder.show();
    }

    public static void showDuplicateUserDialog(Activity activity, String accountName, Runnable onAddAnyway) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTopAnimation(
                R.raw.info,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.SessionFileDuplicateUserTitle));
        builder.setMessage(LocaleController.formatString(
                "SessionFileDuplicateUserMessage",
                R.string.SessionFileDuplicateUserMessage,
                accountName
        ));
        builder.setPositiveButton(LocaleController.getString(R.string.SessionFileAddAnyway), (d, w) -> {
            if (onAddAnyway != null) {
                onAddAnyway.run();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }

    public static void showAutoDisconnectPicker(Activity activity, Runnable onChanged) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final String[] labels = new String[]{
                "Immediately (0s)",
                "15 seconds",
                "30 seconds (Default)",
                "60 seconds",
                "5 minutes",
                "Disabled (Manual only)"
        };
        final long[] values = new long[]{
                0L,
                15_000L,
                30_000L,
                60_000L,
                300_000L,
                -1L
        };
        long current = SessionConnectionManager.getAutoDisconnectDelayMs(activity);
        int selected = 2;
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) {
                selected = i;
                break;
            }
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(LocaleController.getString(R.string.SessionFileAutoDisconnectTitle));
        builder.setItems(labels, (d, which) -> {
            SessionConnectionManager.setAutoDisconnectDelayMs(activity, values[which]);
            if (onChanged != null) {
                onChanged.run();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.show();
    }

    public static void showBatchImportSummaryDialog(Activity activity, SessionFileImporter.BatchImportResult result) {
        if (activity == null || activity.isFinishing() || result == null) {
            return;
        }
        final Context ctx = activity;

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(2), AndroidUtilities.dp(24), AndroidUtilities.dp(4));

        // Summary counters row
        LinearLayout statsRow = new LinearLayout(ctx);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        statsRow.addView(createMiniStat(ctx, String.valueOf(result.importedCount),
                LocaleController.getString(R.string.SessionBulkStatImported), COLOR_ONLINE),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 4, 0));
        statsRow.addView(createMiniStat(ctx, String.valueOf(result.skippedDuplicateCount),
                LocaleController.getString(R.string.SessionBulkStatDuplicates), 0xFFF39C12),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 2, 0, 2, 0));
        statsRow.addView(createMiniStat(ctx, String.valueOf(result.failedCount),
                LocaleController.getString(R.string.SessionBulkStatFailed), COLOR_OFFLINE),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 4, 0, 0, 0));
        root.addView(statsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        if (result.importedCount > 0) {
            root.addView(createSubtitle(ctx, LocaleController.getString(R.string.SessionBulkOfflineHint)),
                    LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));
        }

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < result.items.size(); i++) {
            SessionFileImporter.BatchItemResult item = result.items.get(i);
            int color;
            int iconRes;
            String prefix;
            if (item.status == SessionFileImporter.BatchItemResult.STATUS_IMPORTED) {
                color = COLOR_ONLINE;
                iconRes = R.drawable.account_check;
                prefix = "Imported";
            } else if (item.status == SessionFileImporter.BatchItemResult.STATUS_DUPLICATE_KEY
                    || item.status == SessionFileImporter.BatchItemResult.STATUS_DUPLICATE_USER) {
                color = 0xFFF39C12;
                iconRes = R.drawable.msg_info;
                prefix = "Skipped";
            } else {
                color = COLOR_OFFLINE;
                iconRes = R.drawable.msg_clear;
                prefix = "Failed";
            }
            list.addView(createBulletRow(ctx, iconRes, item.fileName, prefix + " — " + item.detail, color),
                    LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        }
        scroll.addView(list);
        root.addView(scroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, AndroidUtilities.dp(240)));

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx);
        builder.setTopAnimation(
                result.importedCount > 0 ? R.raw.info : R.raw.error,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.SessionBulkSummaryTitle));
        builder.setView(root);
        builder.setPositiveButton(LocaleController.getString(R.string.OK), null);
        builder.show();
    }

    private static LinearLayout createMiniStat(Context ctx, String count, String label, int color) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(10));
        bg.setColor(Color.argb(24, Color.red(color), Color.green(color), Color.blue(color)));
        box.setBackground(bg);

        TextView num = new TextView(ctx);
        num.setText(count);
        num.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        num.setTypeface(AndroidUtilities.bold());
        num.setTextColor(color);
        box.addView(num, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        TextView lbl = new TextView(ctx);
        lbl.setText(label);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        lbl.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        box.addView(lbl, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));
        return box;
    }

    private static TextView createSubtitle(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        tv.setLineSpacing(AndroidUtilities.dp(2), 1f);
        return tv;
    }

    private static LinearLayout createBulletRow(Context ctx, int iconRes, String title, String desc, int iconColor) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        View badgeBg = null;
        ImageView icon = new ImageView(ctx);
        icon.setImageResource(iconRes);
        icon.setColorFilter(new PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.argb(26, Color.red(iconColor), Color.green(iconColor), Color.blue(iconColor)));
        icon.setBackground(circle);
        icon.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7), AndroidUtilities.dp(7));
        row.addView(icon, LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(ctx);
        titleView.setText(title);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        texts.addView(titleView);

        TextView descView = new TextView(ctx);
        descView.setText(desc);
        descView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        descView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        descView.setLineSpacing(AndroidUtilities.dp(1), 1f);
        texts.addView(descView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));

        row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        return row;
    }
}
