/*
 * Per-account proxy configuration (SOCKS5 / MTProto) for Telegram Android (v4).
 *
 * Stored in private SharedPreferences("account_proxy_config", MODE_PRIVATE) keyed by account slot.
 * When disabled or unset for a slot, falls back to the app's global "mainconfig" proxy setting.
 * Proxy passwords and secrets are never logged.
 */

package org.telegram.messenger;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tlgen.TLGen_User;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Switch;
import org.telegram.utils.proxy.ProxySettings;
import org.telegram.utils.proxy.WebProxyTransport;

import java.util.concurrent.atomic.AtomicBoolean;

public class AccountProxyConfig {

    private static final String PREFS_NAME = "account_proxy_config";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_TYPE = "type";
    private static final String KEY_ADDRESS = "address";
    private static final String KEY_PORT = "port";
    private static final String KEY_USER = "user";
    private static final String KEY_PASS = "pass";
    private static final String KEY_SECRET = "secret";

    private AccountProxyConfig() {
    }

    private static String key(int account, String field) {
        return "acct_" + account + "_" + field;
    }

    private static SharedPreferences getPrefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static Context resolveContext(Context context) {
        return context != null ? context : ApplicationLoader.applicationContext;
    }

    public static boolean hasSavedConfig(Context context, int account) {
        Context ctx = resolveContext(context);
        if (ctx == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return false;
        }
        String addr = getPrefs(ctx).getString(key(account, KEY_ADDRESS), "");
        return !TextUtils.isEmpty(addr);
    }

    public static boolean isEnabled(Context context, int account) {
        Context ctx = resolveContext(context);
        if (ctx == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return false;
        }
        return getPrefs(ctx).getBoolean(key(account, KEY_ENABLED), false);
    }

    public static ProxySettings getProxySettings(Context context, int account) {
        Context ctx = resolveContext(context);
        if (ctx == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return ProxySettings.EMPTY;
        }
        SharedPreferences prefs = getPrefs(ctx);
        String address = prefs.getString(key(account, KEY_ADDRESS), "");
        int port = prefs.getInt(key(account, KEY_PORT), 1080);
        int typeInt = prefs.getInt(key(account, KEY_TYPE), ProxySettings.typeToInt(ProxySettings.Type.SOCKS5));
        ProxySettings.Type type = typeInt == ProxySettings.typeToInt(ProxySettings.Type.MTPROTO)
                ? ProxySettings.Type.MTPROTO
                : ProxySettings.Type.SOCKS5;
        String user = prefs.getString(key(account, KEY_USER), "");
        String pass = prefs.getString(key(account, KEY_PASS), "");
        String secret = prefs.getString(key(account, KEY_SECRET), "");

        return ProxySettings.builder()
                .setType(type)
                .setAddress(address != null ? address.trim() : "")
                .setPort(port)
                .setUser(user != null ? user : "")
                .setPassword(pass != null ? pass : "")
                .setSecret(secret != null ? secret.trim() : "")
                .build();
    }

    public static boolean hasEnabledCustomProxy(Context context, int account) {
        if (!isEnabled(context, account)) {
            return false;
        }
        ProxySettings settings = getProxySettings(context, account);
        if (!settings.isValid()) {
            return false;
        }
        if (settings.getType() == ProxySettings.Type.MTPROTO && TextUtils.isEmpty(settings.getSecret())) {
            return false;
        }
        return true;
    }

    public static void save(Context context, int account, boolean enabled, ProxySettings settings) {
        Context ctx = resolveContext(context);
        if (ctx == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return;
        }
        SharedPreferences.Editor editor = getPrefs(ctx).edit();
        editor.putBoolean(key(account, KEY_ENABLED), enabled);
        if (settings != null) {
            ProxySettings.Type safeType = settings.getType() == ProxySettings.Type.MTPROTO
                    ? ProxySettings.Type.MTPROTO
                    : ProxySettings.Type.SOCKS5;
            editor.putInt(key(account, KEY_TYPE), ProxySettings.typeToInt(safeType));
            editor.putString(key(account, KEY_ADDRESS), settings.getAddress().trim());
            editor.putInt(key(account, KEY_PORT), settings.getPort());
            if (safeType == ProxySettings.Type.SOCKS5) {
                if (TextUtils.isEmpty(settings.getUser())) {
                    editor.remove(key(account, KEY_USER));
                } else {
                    editor.putString(key(account, KEY_USER), settings.getUser());
                }
                if (TextUtils.isEmpty(settings.getPassword())) {
                    editor.remove(key(account, KEY_PASS));
                } else {
                    editor.putString(key(account, KEY_PASS), settings.getPassword());
                }
                editor.remove(key(account, KEY_SECRET));
            } else {
                editor.putString(key(account, KEY_SECRET), settings.getSecret().trim());
                editor.remove(key(account, KEY_USER));
                editor.remove(key(account, KEY_PASS));
            }
        }
        editor.commit();
    }

    public static void clear(int account) {
        clear(ApplicationLoader.applicationContext, account);
    }

    public static void clear(Context context, int account) {
        Context ctx = resolveContext(context);
        if (ctx == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return;
        }
        getPrefs(ctx).edit()
                .remove(key(account, KEY_ENABLED))
                .remove(key(account, KEY_TYPE))
                .remove(key(account, KEY_ADDRESS))
                .remove(key(account, KEY_PORT))
                .remove(key(account, KEY_USER))
                .remove(key(account, KEY_PASS))
                .remove(key(account, KEY_SECRET))
                .apply();
    }

    public static void applyToAccount(int account) {
        applyToAccount(account, true);
    }

    public static void applyToAccount(int account, boolean clearIfDirect) {
        Context ctx = ApplicationLoader.applicationContext;
        if (ctx == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
            return;
        }
        if (hasEnabledCustomProxy(ctx, account)) {
            ProxySettings custom = getProxySettings(ctx, account);
            ConnectionsManager.native_setProxySettings(
                    account,
                    custom.getAddress(),
                    custom.getPort(),
                    custom.getUser(),
                    custom.getPassword(),
                    custom.getSecret()
            );
            return;
        }
        // Fallback to global proxy from "mainconfig"
        SharedPreferences globalPrefs = ctx.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE);
        ProxySettings globalSettings = ProxySettings.fromSharedPreferences(globalPrefs);
        if (globalPrefs.getBoolean("proxy_enabled", false) && globalSettings.isValid()) {
            if (globalSettings.getType() == ProxySettings.Type.WEB) {
                int localPort = WebProxyTransport.start(globalSettings.getAddress(), globalSettings.getSecret());
                ConnectionsManager.native_setProxySettings(
                        account,
                        "127.0.0.1",
                        localPort != 0 ? localPort : 9,
                        "",
                        "",
                        globalSettings.getSecret()
                );
            } else {
                ConnectionsManager.native_setProxySettings(
                        account,
                        globalSettings.getAddress(),
                        globalSettings.getPort(),
                        globalSettings.getUser(),
                        globalSettings.getPassword(),
                        globalSettings.getSecret()
                );
            }
        } else if (clearIfDirect) {
            ConnectionsManager.native_setProxySettings(account, "", 1080, "", "", "");
        }
    }

    public static String getSummary(Context context, int account) {
        Context ctx = resolveContext(context);
        if (hasEnabledCustomProxy(ctx, account)) {
            ProxySettings s = getProxySettings(ctx, account);
            String typeLabel = s.getType() == ProxySettings.Type.MTPROTO ? "MTProto" : "SOCKS5";
            return typeLabel + " • " + s.getAddress() + ":" + s.getPort();
        }
        if (ctx != null) {
            SharedPreferences globalPrefs = ctx.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE);
            ProxySettings globalSettings = ProxySettings.fromSharedPreferences(globalPrefs);
            if (globalPrefs.getBoolean("proxy_enabled", false) && globalSettings.isValid()) {
                String typeLabel;
                if (globalSettings.getType() == ProxySettings.Type.MTPROTO) {
                    typeLabel = "MTProto";
                } else if (globalSettings.getType() == ProxySettings.Type.WEB) {
                    typeLabel = "Web";
                } else {
                    typeLabel = "SOCKS5";
                }
                return "Global (" + typeLabel + ")";
            }
        }
        return "Global / Direct";
    }

    public static String getShortBadge(Context context, int account) {
        Context ctx = resolveContext(context);
        if (hasEnabledCustomProxy(ctx, account)) {
            ProxySettings s = getProxySettings(ctx, account);
            return s.getType() == ProxySettings.Type.MTPROTO ? "MTProto" : "SOCKS5";
        }
        if (ctx != null) {
            SharedPreferences globalPrefs = ctx.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE);
            ProxySettings globalSettings = ProxySettings.fromSharedPreferences(globalPrefs);
            if (globalPrefs.getBoolean("proxy_enabled", false) && globalSettings.isValid()) {
                return "Global Proxy";
            }
        }
        return "Direct";
    }

    public static void showProxyDialog(Activity activity, int account, Runnable onChanged) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final Context ctx = activity;
        final boolean hadSaved = hasSavedConfig(ctx, account);
        final ProxySettings existing = getProxySettings(ctx, account);
        final boolean initialEnabled = hadSaved ? isEnabled(ctx, account) : true;
        final AtomicBoolean isMtproto = new AtomicBoolean(existing.getType() == ProxySettings.Type.MTPROTO);

        ScrollView scrollView = new ScrollView(ctx);
        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(4), AndroidUtilities.dp(24), AndroidUtilities.dp(4));
        scrollView.addView(container);

        TLGen_User user = UserConfig.getInstance(account).getCurrentUser();
        String accountLabel = user != null ? UserObject.getUserName(user) : ("Account " + (account + 1));

        TextView subtitle = new TextView(ctx);
        subtitle.setText(LocaleController.formatString(
                "AccountProxySubtitle",
                R.string.AccountProxySubtitle,
                accountLabel,
                account + 1
        ));
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        subtitle.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        subtitle.setLineSpacing(AndroidUtilities.dp(2), 1f);
        container.addView(subtitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // Enable switch row
        LinearLayout enableRow = new LinearLayout(ctx);
        enableRow.setOrientation(LinearLayout.HORIZONTAL);
        enableRow.setGravity(Gravity.CENTER_VERTICAL);
        enableRow.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(8), AndroidUtilities.dp(12), AndroidUtilities.dp(8));
        enableRow.setBackground(Theme.createRoundRectDrawable(AndroidUtilities.dp(10), Color.argb(20, 128, 128, 128)));

        TextView enableLabel = new TextView(ctx);
        enableLabel.setText(LocaleController.getString(R.string.AccountProxyEnableLabel));
        enableLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        enableLabel.setTypeface(AndroidUtilities.bold());
        enableLabel.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        enableRow.addView(enableLabel, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        final Switch enableSwitch = new Switch(ctx);
        enableSwitch.setChecked(initialEnabled, false);
        enableRow.addView(enableSwitch, LayoutHelper.createLinear(37, 20));
        enableRow.setOnClickListener(v -> enableSwitch.setChecked(!enableSwitch.isChecked(), true));
        container.addView(enableRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // Segmented type selector: SOCKS5 / MTProto
        LinearLayout typeRow = new LinearLayout(ctx);
        typeRow.setOrientation(LinearLayout.HORIZONTAL);
        final TextView socksBtn = createSegmentButton(ctx, "SOCKS5");
        final TextView mtprotoBtn = createSegmentButton(ctx, "MTProto");
        typeRow.addView(socksBtn, LayoutHelper.createLinear(0, 38, 1f, 0, 0, 4, 0));
        typeRow.addView(mtprotoBtn, LayoutHelper.createLinear(0, 38, 1f, 4, 0, 0, 0));
        container.addView(typeRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // Address + Port row
        LinearLayout hostLabelRow = new LinearLayout(ctx);
        hostLabelRow.setOrientation(LinearLayout.HORIZONTAL);
        hostLabelRow.addView(createFieldLabel(ctx, LocaleController.getString(R.string.AccountProxyHostLabel)),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 4));
        hostLabelRow.addView(createFieldLabel(ctx, LocaleController.getString(R.string.AccountProxyPortLabel)),
                LayoutHelper.createLinear(92, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));
        container.addView(hostLabelRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout hostRow = new LinearLayout(ctx);
        hostRow.setOrientation(LinearLayout.HORIZONTAL);
        final EditText hostField = createInputField(ctx, "e.g. 127.0.0.1");
        hostField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        if (!TextUtils.isEmpty(existing.getAddress())) {
            hostField.setText(existing.getAddress());
        }
        final EditText portField = createInputField(ctx, "1080");
        portField.setInputType(InputType.TYPE_CLASS_NUMBER);
        portField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        if (existing.getPort() > 0 && hadSaved) {
            portField.setText(String.valueOf(existing.getPort()));
        } else if (hadSaved && existing.getPort() > 0) {
            portField.setText(String.valueOf(existing.getPort()));
        }
        hostRow.addView(hostField, LayoutHelper.createLinear(0, 44, 1f, 0, 0, 8, 12));
        hostRow.addView(portField, LayoutHelper.createLinear(92, 44, 0, 0, 0, 12));
        container.addView(hostRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // SOCKS5 auth container
        final LinearLayout socksAuthGroup = new LinearLayout(ctx);
        socksAuthGroup.setOrientation(LinearLayout.VERTICAL);
        socksAuthGroup.addView(createFieldLabel(ctx, LocaleController.getString(R.string.AccountProxyUserLabel)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));
        final EditText userField = createInputField(ctx, "Optional username");
        userField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (!TextUtils.isEmpty(existing.getUser())) {
            userField.setText(existing.getUser());
        }
        socksAuthGroup.addView(userField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 10));

        socksAuthGroup.addView(createFieldLabel(ctx, LocaleController.getString(R.string.AccountProxyPassLabel)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));
        final EditText passField = createInputField(ctx, "Optional password");
        passField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (!TextUtils.isEmpty(existing.getPassword())) {
            passField.setText(existing.getPassword());
        }
        socksAuthGroup.addView(passField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 10));
        container.addView(socksAuthGroup, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // MTProto secret container
        final LinearLayout mtprotoGroup = new LinearLayout(ctx);
        mtprotoGroup.setOrientation(LinearLayout.VERTICAL);
        mtprotoGroup.addView(createFieldLabel(ctx, LocaleController.getString(R.string.AccountProxySecretLabel)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));
        final EditText secretField = createInputField(ctx, "Hex or ee... secret");
        secretField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        if (!TextUtils.isEmpty(existing.getSecret())) {
            secretField.setText(existing.getSecret());
        }
        mtprotoGroup.addView(secretField, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 10));
        container.addView(mtprotoGroup, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Inline Test button + status text
        LinearLayout testRow = new LinearLayout(ctx);
        testRow.setOrientation(LinearLayout.HORIZONTAL);
        testRow.setGravity(Gravity.CENTER_VERTICAL);

        final TextView testBtn = new TextView(ctx);
        testBtn.setText(LocaleController.getString(R.string.AccountProxyTestButton));
        testBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        testBtn.setTypeface(AndroidUtilities.bold());
        int accentColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
        testBtn.setTextColor(accentColor);
        testBtn.setGravity(Gravity.CENTER);
        testBtn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(7), AndroidUtilities.dp(14), AndroidUtilities.dp(7));
        GradientDrawable testBg = new GradientDrawable();
        testBg.setCornerRadius(AndroidUtilities.dp(8));
        testBg.setColor(Color.argb(26, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
        testBtn.setBackground(testBg);
        testRow.addView(testBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 12, 0));

        final TextView statusView = new TextView(ctx);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        statusView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
        statusView.setText(hadSaved ? getSummary(ctx, account) : "Using global / direct");
        testRow.addView(statusView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        container.addView(testRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 6));

        final Runnable refreshTypeUI = () -> {
            boolean mtp = isMtproto.get();
            styleSegmentButton(socksBtn, !mtp);
            styleSegmentButton(mtprotoBtn, mtp);
            socksAuthGroup.setVisibility(mtp ? View.GONE : View.VISIBLE);
            mtprotoGroup.setVisibility(mtp ? View.VISIBLE : View.GONE);
            portField.setHint(mtp ? "443" : "1080");
        };
        refreshTypeUI.run();

        socksBtn.setOnClickListener(v -> {
            if (isMtproto.get()) {
                isMtproto.set(false);
                refreshTypeUI.run();
            }
        });
        mtprotoBtn.setOnClickListener(v -> {
            if (!isMtproto.get()) {
                isMtproto.set(true);
                refreshTypeUI.run();
            }
        });

        final AtomicBoolean testActive = new AtomicBoolean(false);
        testBtn.setOnClickListener(v -> {
            String[] errorHolder = new String[1];
            ProxySettings built = buildFromFields(isMtproto.get(), hostField, portField, userField, passField, secretField, errorHolder);
            if (built == null) {
                statusView.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
                statusView.setText(errorHolder[0]);
                return;
            }
            if (testActive.get()) {
                return;
            }
            testActive.set(true);
            testBtn.setAlpha(0.5f);
            statusView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3));
            statusView.setText(LocaleController.getString(R.string.AccountProxyTesting));

            final AtomicBoolean finished = new AtomicBoolean(false);
            final Runnable timeoutTask = () -> {
                if (finished.compareAndSet(false, true)) {
                    testActive.set(false);
                    testBtn.setAlpha(1f);
                    statusView.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
                    statusView.setText(LocaleController.getString(R.string.AccountProxyTestTimeout));
                }
            };
            AndroidUtilities.runOnUIThread(timeoutTask, 12_000L);

            ConnectionsManager.getInstance(account).checkProxy(built, time -> AndroidUtilities.runOnUIThread(() -> {
                AndroidUtilities.cancelRunOnUIThread(timeoutTask);
                if (!finished.compareAndSet(false, true)) {
                    return;
                }
                testActive.set(false);
                testBtn.setAlpha(1f);
                if (time == -1) {
                    statusView.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
                    statusView.setText(LocaleController.getString(R.string.AccountProxyTestFailed));
                } else {
                    statusView.setTextColor(SessionUiHelper.COLOR_ONLINE);
                    statusView.setText(LocaleController.formatString(
                            "AccountProxyTestSuccess",
                            R.string.AccountProxyTestSuccess,
                            String.valueOf(time)
                    ));
                }
            }));
        });

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx);
        builder.setTopAnimation(
                R.raw.passkey,
                AlertsCreator.PERMISSIONS_REQUEST_TOP_ICON_SIZE,
                false,
                Theme.getColor(Theme.key_dialogTopBackground)
        );
        builder.setTopBackgroundColorKey(Theme.key_dialogTopBackground, null);
        builder.setTitle(LocaleController.getString(R.string.AccountProxyTitle));
        builder.setView(scrollView);
        builder.setPositiveButton(LocaleController.getString(R.string.Save), null);
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        if (hadSaved) {
            builder.setNeutralButton(LocaleController.getString(R.string.AccountProxyClearButton), (d, w) -> {
                clear(ctx, account);
                applyToAccount(account, true);
                if (onChanged != null) {
                    onChanged.run();
                }
            });
        }

        final AlertDialog dialog = builder.create();
        dialog.show();

        View posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (posBtn != null) {
            posBtn.setOnClickListener(v -> {
                boolean enabled = enableSwitch.isChecked();
                String hostRaw = hostField.getText() != null ? hostField.getText().toString().trim() : "";
                if (!enabled && TextUtils.isEmpty(hostRaw)) {
                    clear(ctx, account);
                    applyToAccount(account, true);
                    dialog.dismiss();
                    if (onChanged != null) {
                        onChanged.run();
                    }
                    return;
                }
                String[] errorHolder = new String[1];
                ProxySettings built = buildFromFields(isMtproto.get(), hostField, portField, userField, passField, secretField, errorHolder);
                if (built == null) {
                    statusView.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
                    statusView.setText(errorHolder[0]);
                    return;
                }
                save(ctx, account, enabled, built);
                applyToAccount(account, true);
                dialog.dismiss();
                if (onChanged != null) {
                    onChanged.run();
                }
            });
        }
    }

    private static ProxySettings buildFromFields(boolean mtproto,
                                                 EditText hostField,
                                                 EditText portField,
                                                 EditText userField,
                                                 EditText passField,
                                                 EditText secretField,
                                                 String[] errorOut) {
        String host = hostField.getText() != null ? hostField.getText().toString().trim() : "";
        String portStr = portField.getText() != null ? portField.getText().toString().trim() : "";
        if (TextUtils.isEmpty(host)) {
            errorOut[0] = LocaleController.getString(R.string.AccountProxyInvalidHost);
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            port = 0;
        }
        if (port < 1 || port > 65535) {
            errorOut[0] = LocaleController.getString(R.string.AccountProxyInvalidPort);
            return null;
        }
        if (mtproto) {
            String secret = secretField.getText() != null ? secretField.getText().toString().trim() : "";
            if (TextUtils.isEmpty(secret)) {
                errorOut[0] = LocaleController.getString(R.string.AccountProxyInvalidSecret);
                return null;
            }
            return ProxySettings.builder()
                    .setType(ProxySettings.Type.MTPROTO)
                    .setAddress(host)
                    .setPort(port)
                    .setSecret(secret)
                    .build();
        } else {
            String user = userField.getText() != null ? userField.getText().toString() : "";
            String pass = passField.getText() != null ? passField.getText().toString() : "";
            return ProxySettings.builder()
                    .setType(ProxySettings.Type.SOCKS5)
                    .setAddress(host)
                    .setPort(port)
                    .setUser(user)
                    .setPassword(pass)
                    .build();
        }
    }

    private static TextView createFieldLabel(Context ctx, String text) {
        TextView label = new TextView(ctx);
        label.setText(text);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        label.setTypeface(AndroidUtilities.bold());
        label.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
        return label;
    }

    private static EditText createInputField(Context ctx, String hint) {
        EditText field = new EditText(ctx);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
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

    private static TextView createSegmentButton(Context ctx, String label) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setGravity(Gravity.CENTER);
        return tv;
    }

    private static void styleSegmentButton(TextView btn, boolean selected) {
        int accent = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(8));
        if (selected) {
            bg.setColor(accent);
            btn.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Color.argb(22, 128, 128, 128));
            btn.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        }
        btn.setBackground(bg);
    }
}
