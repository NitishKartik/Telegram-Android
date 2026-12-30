/*
 * User-configurable Telegram API credentials (API ID & API Hash).
 *
 * Stored locally in app-private SharedPreferences so any user can supply
 * their own credentials from https://my.telegram.org without rebuilding the APK.
 * Credentials are never logged.
 */

package org.telegram.messenger;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LaunchActivity;

import java.util.regex.Pattern;

public class CustomApiConfig {

    private static final String PREFS_NAME = "custom_api_config";
    private static final String KEY_API_ID = "api_id";
    private static final String KEY_API_HASH = "api_hash";
    private static final Pattern HEX_HASH_PATTERN = Pattern.compile("^[0-9a-fA-F]{16,64}$");

    private static volatile boolean applied = false;
    private static volatile int defaultAppId = 0;
    private static volatile String defaultAppHash = null;

    private CustomApiConfig() {
    }

    public static void apply(Context context) {
        if (context == null) {
            return;
        }
        synchronized (CustomApiConfig.class) {
            if (!applied) {
                defaultAppId = BuildVars.APP_ID;
                defaultAppHash = BuildVars.APP_HASH;
                applied = true;
            }
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int savedId = prefs.getInt(KEY_API_ID, 0);
            String savedHash = prefs.getString(KEY_API_HASH, null);
            if (isValidApiId(savedId) && isValidApiHash(savedHash)) {
                BuildVars.APP_ID = savedId;
                BuildVars.APP_HASH = savedHash.trim().toLowerCase();
            } else {
                BuildVars.APP_ID = defaultAppId;
                BuildVars.APP_HASH = defaultAppHash;
            }
        }
    }

    public static boolean hasCustomApi(Context context) {
        if (context == null) {
            return false;
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return isValidApiId(prefs.getInt(KEY_API_ID, 0)) && isValidApiHash(prefs.getString(KEY_API_HASH, null));
    }

    public static int getSavedApiId(Context context) {
        if (context == null) {
            return 0;
        }
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getInt(KEY_API_ID, 0);
    }

    public static String getSavedApiHash(Context context) {
        if (context == null) {
            return "";
        }
        String val = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_API_HASH, "");
        return val != null ? val : "";
    }

    public static String getSummary(Context context) {
        if (hasCustomApi(context)) {
            return "Custom (ID: " + getSavedApiId(context) + ")";
        }
        return "Default (ID: " + BuildVars.APP_ID + ")";
    }

    public static boolean isValidApiId(int apiId) {
        return apiId > 0;
    }

    public static boolean isValidApiHash(String hash) {
        return hash != null && HEX_HASH_PATTERN.matcher(hash.trim()).matches();
    }

    public static void save(Context context, int apiId, String apiHash) {
        String cleanHash = apiHash.trim().toLowerCase();
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_API_ID, apiId)
                .putString(KEY_API_HASH, cleanHash)
                .commit();
        BuildVars.APP_ID = apiId;
        BuildVars.APP_HASH = cleanHash;
    }

    public static void clear(Context context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
        if (applied) {
            BuildVars.APP_ID = defaultAppId;
            BuildVars.APP_HASH = defaultAppHash;
        }
    }

    public static void showConfigDialog(Activity activity, Runnable onSaved) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final Context ctx = activity;

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(4), AndroidUtilities.dp(24), AndroidUtilities.dp(4));

        TextView subtitle = new TextView(ctx);
        subtitle.setText(LocaleController.getString(R.string.ApiConfigSubtitle));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        subtitle.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        subtitle.setLineSpacing(AndroidUtilities.dp(2), 1f);
        container.addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        TextView idLabel = new TextView(ctx);
        idLabel.setText(LocaleController.getString(R.string.ApiConfigIdLabel));
        idLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        idLabel.setTypeface(AndroidUtilities.bold());
        idLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
        container.addView(idLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        final EditText apiIdField = createInputField(ctx, "e.g. 12345678");
        apiIdField.setInputType(InputType.TYPE_CLASS_NUMBER);
        apiIdField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        int existingId = getSavedApiId(ctx);
        if (existingId > 0) {
            apiIdField.setText(String.valueOf(existingId));
        }
        container.addView(apiIdField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 12));

        TextView hashLabel = new TextView(ctx);
        hashLabel.setText(LocaleController.getString(R.string.ApiConfigHashLabel));
        hashLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        hashLabel.setTypeface(AndroidUtilities.bold());
        hashLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
        container.addView(hashLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        final EditText apiHashField = createInputField(ctx, "32-character hex hash");
        apiHashField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        apiHashField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        String existingHash = getSavedApiHash(ctx);
        if (!TextUtils.isEmpty(existingHash)) {
            apiHashField.setText(existingHash);
        }
        container.addView(apiHashField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 8));

        TextView errorView = new TextView(ctx);
        errorView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        errorView.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
        errorView.setVisibility(android.view.View.GONE);
        container.addView(errorView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx);
        builder.setTopAnimation(
                R.raw.passkey,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.ApiConfigTitle));
        builder.setView(container);
        builder.setPositiveButton(LocaleController.getString(R.string.ApiConfigSaveRestart), null);
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        if (hasCustomApi(ctx)) {
            builder.setNeutralButton(LocaleController.getString(R.string.ApiConfigReset), (d, w) -> {
                clear(ctx);
                if (onSaved != null) {
                    onSaved.run();
                }
                restartApp(activity);
            });
        }

        final AlertDialog dialog = builder.create();
        dialog.show();

        android.view.View posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                String idStr = apiIdField.getText() != null ? apiIdField.getText().toString().trim() : "";
                String hashStr = apiHashField.getText() != null ? apiHashField.getText().toString().trim() : "";
                int parsedId;
                try {
                    parsedId = Integer.parseInt(idStr);
                } catch (NumberFormatException e) {
                    parsedId = 0;
                }
                if (!isValidApiId(parsedId)) {
                    errorView.setText(LocaleController.getString(R.string.ApiConfigInvalidId));
                    errorView.setVisibility(android.view.View.VISIBLE);
                    return;
                }
                if (!isValidApiHash(hashStr)) {
                    errorView.setText(LocaleController.getString(R.string.ApiConfigInvalidHash));
                    errorView.setVisibility(android.view.View.VISIBLE);
                    return;
                }
                save(ctx, parsedId, hashStr);
                dialog.dismiss();
                if (onSaved != null) {
                    onSaved.run();
                }
                restartApp(activity);
            });
        }
    }

    private static EditText createInputField(Context ctx, String hint) {
        EditText field = new EditText(ctx);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        field.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        field.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        field.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        field.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT);
        field.setBackground(Theme.createRoundRectDrawable(
                AndroidUtilities.dp(8),
                Color.argb(24, 128, 128, 128)
        ));
        return field;
    }

    public static void restartApp(Activity activity) {
        try {
            SessionConnectionManager.disconnectAllNow();
            Context ctx = activity.getApplicationContext();
            Intent restartIntent = new Intent(ctx, LaunchActivity.class);
            restartIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            PendingIntent pending = PendingIntent.getActivity(
                    ctx,
                    90210,
                    restartIntent,
                    PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.set(AlarmManager.RTC, System.currentTimeMillis() + 300, pending);
            }
            activity.finishAffinity();
            AndroidUtilities.runOnUIThread(() -> System.exit(0), 120);
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }
}
