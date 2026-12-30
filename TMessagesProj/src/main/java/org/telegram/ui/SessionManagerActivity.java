/*
 * Dedicated in-app Session Manager screen (v4).
 *
 * Uses native Telegram ActionBar, theme colors, and list cells to manage:
 *  - Active accounts summary (slots used, online count)
 *  - Single & Bulk session import + Paste StringSession
 *  - Global Disconnect All / Disconnect & Exit
 *  - Auto-Disconnect timer, Single Active Session toggle, API Credentials
 *  - Per-account quick actions: Connect/Disconnect, Switch, Proxy, Log Out
 */

package org.telegram.ui;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AccountProxyConfig;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.CustomApiConfig;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SessionConnectionManager;
import org.telegram.messenger.SessionFileImporter;
import org.telegram.messenger.SessionUiHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tlgen.TLGen_User;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;

public class SessionManagerActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private LinearLayout contentContainer;
    private AlertDialog progressDialog;
    private final ArrayList<Integer> observedAccounts = new ArrayList<>();

    @Override
    public boolean onFragmentCreate() {
        registerObservers();
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        unregisterObservers();
        dismissProgress();
        super.onFragmentDestroy();
    }

    private void registerObservers() {
        unregisterObservers();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            NotificationCenter nc = NotificationCenter.getInstance(a);
            nc.addObserver(this, NotificationCenter.didUpdateConnectionState);
            nc.addObserver(this, NotificationCenter.mainUserInfoChanged);
            observedAccounts.add(a);
        }
    }

    private void unregisterObservers() {
        for (int i = 0; i < observedAccounts.size(); i++) {
            int a = observedAccounts.get(i);
            NotificationCenter nc = NotificationCenter.getInstance(a);
            nc.removeObserver(this, NotificationCenter.didUpdateConnectionState);
            nc.removeObserver(this, NotificationCenter.mainUserInfoChanged);
        }
        observedAccounts.clear();
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.SessionManagerTitle));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        ScrollView scrollView = new ScrollView(context);
        scrollView.setVerticalScrollBarEnabled(true);
        contentContainer = new LinearLayout(context);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(contentContainer, LayoutHelper.createScroll(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        fragmentView = root;
        rebuildContent();
        return fragmentView;
    }

    @Override
    public void onResume() {
        super.onResume();
        rebuildContent();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.didUpdateConnectionState || id == NotificationCenter.mainUserInfoChanged) {
            AndroidUtilities.runOnUIThread(this::rebuildContent);
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == SessionFileImporter.REQUEST_CODE_SESSION_FILE) {
            if (resultCode == Activity.RESULT_OK && data != null && getParentActivity() != null) {
                List<Uri> uris = SessionFileImporter.extractUrisFromIntent(data);
                if (uris.size() == 1) {
                    startSingleFileImport(uris.get(0), false);
                } else if (uris.size() > 1) {
                    startBulkImport(uris);
                }
            }
            return;
        }
        super.onActivityResultFragment(requestCode, resultCode, data);
    }

    private void rebuildContent() {
        Context context = getContext();
        if (context == null || contentContainer == null) {
            return;
        }
        contentContainer.removeAllViews();

        ArrayList<Integer> accounts = SessionConnectionManager.getAllActivatedAccountsSorted();
        int totalUsed = accounts.size();
        int sessionCount = 0;
        int onlineCount = 0;
        int sessionOnlineCount = 0;
        for (int i = 0; i < accounts.size(); i++) {
            int acc = accounts.get(i);
            boolean isSess = SessionConnectionManager.isSessionFileAccount(acc);
            boolean isOnline = SessionConnectionManager.isConnected(acc);
            if (isSess) {
                sessionCount++;
                if (isOnline) sessionOnlineCount++;
            }
            if (isOnline) onlineCount++;
        }

        if (actionBar != null) {
            actionBar.setSubtitle(LocaleController.formatString(
                    "SessionManagerSummaryCounts",
                    R.string.SessionManagerSummaryCounts,
                    totalUsed,
                    UserConfig.MAX_ACCOUNT_COUNT,
                    onlineCount
            ));
        }

        // Top summary card + quick actions
        LinearLayout actionsBlock = new LinearLayout(context);
        actionsBlock.setOrientation(LinearLayout.VERTICAL);
        actionsBlock.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        LinearLayout summaryCard = new LinearLayout(context);
        summaryCard.setOrientation(LinearLayout.HORIZONTAL);
        summaryCard.setGravity(Gravity.CENTER_VERTICAL);
        summaryCard.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));

        summaryCard.addView(createStatBadge(
                context,
                totalUsed + " / " + UserConfig.MAX_ACCOUNT_COUNT,
                LocaleController.getString(R.string.SessionManagerSlotsLabel),
                Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4)
        ), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));

        summaryCard.addView(createStatBadge(
                context,
                String.valueOf(onlineCount),
                LocaleController.getString(R.string.SessionManagerOnlineLabel),
                SessionUiHelper.COLOR_ONLINE
        ), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 3, 0, 3, 0));

        summaryCard.addView(createStatBadge(
                context,
                String.valueOf(sessionCount),
                LocaleController.getString(R.string.SessionManagerSessionsLabel),
                Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2)
        ), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 6, 0, 0, 0));

        actionsBlock.addView(summaryCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View topDivider = new View(context);
        topDivider.setBackgroundColor(Theme.getColor(Theme.key_divider));
        actionsBlock.addView(topDivider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 16, 0, 16, 0));

        boolean hasDisconnectAll = sessionOnlineCount >= 2;
        boolean hasExit = sessionCount > 0;

        TextSettingsCell importCell = new TextSettingsCell(context);
        importCell.setBackground(Theme.getSelectorDrawable(true));
        importCell.setText(
                LocaleController.getString(R.string.SessionManagerImportAction),
                hasDisconnectAll || hasExit
        );
        importCell.setIcon(R.drawable.files_folder);
        importCell.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
        importCell.setOnClickListener(v -> showImportDialog());
        actionsBlock.addView(importCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (hasDisconnectAll) {
            TextSettingsCell disconnectAllCell = new TextSettingsCell(context);
            disconnectAllCell.setBackground(Theme.getSelectorDrawable(true));
            disconnectAllCell.setText(
                    LocaleController.getString(R.string.SessionFileDisconnectAll),
                    hasExit
            );
            disconnectAllCell.setIcon(R.drawable.msg_clear);
            disconnectAllCell.setOnClickListener(v -> {
                SessionConnectionManager.disconnectAllNow();
                SessionConnectionManager.showStatusBulletin(getParentActivity(), false);
                rebuildContent();
            });
            actionsBlock.addView(disconnectAllCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        if (hasExit) {
            TextSettingsCell exitCell = new TextSettingsCell(context);
            exitCell.setBackground(Theme.getSelectorDrawable(true));
            exitCell.setText(
                    LocaleController.getString(R.string.SessionFileDisconnectAndExit),
                    false
            );
            exitCell.setIcon(R.drawable.msg_leave);
            exitCell.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
            exitCell.setOnClickListener(v -> SessionConnectionManager.disconnectAndExit(getParentActivity()));
            actionsBlock.addView(exitCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        contentContainer.addView(actionsBlock, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        contentContainer.addView(new ShadowSectionCell(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Settings section
        LinearLayout settingsBlock = new LinearLayout(context);
        settingsBlock.setOrientation(LinearLayout.VERTICAL);
        settingsBlock.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        HeaderCell settingsHeader = new HeaderCell(context);
        settingsHeader.setText(LocaleController.getString(R.string.SessionManagerSettingsHeader));
        settingsBlock.addView(settingsHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextSettingsCell timerCell = new TextSettingsCell(context);
        timerCell.setBackground(Theme.getSelectorDrawable(true));
        timerCell.setTextAndValue(
                LocaleController.getString(R.string.SessionFileAutoDisconnectTitle),
                SessionConnectionManager.getAutoDisconnectLabel(context),
                true
        );
        timerCell.setOnClickListener(v -> SessionUiHelper.showAutoDisconnectPicker(getParentActivity(), this::rebuildContent));
        settingsBlock.addView(timerCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextCheckCell singleCell = new TextCheckCell(context);
        singleCell.setBackground(Theme.getSelectorDrawable(true));
        boolean singleActive = SessionConnectionManager.isSingleActiveSession(context);
        singleCell.setTextAndCheck(
                LocaleController.getString(R.string.SessionFileSingleActiveTitle),
                singleActive,
                true
        );
        singleCell.setOnClickListener(v -> {
            boolean next = !SessionConnectionManager.isSingleActiveSession(context);
            SessionConnectionManager.setSingleActiveSession(context, next);
            if (next) {
                SessionConnectionManager.disconnectOthers(UserConfig.selectedAccount);
            }
            rebuildContent();
        });
        settingsBlock.addView(singleCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextSettingsCell apiCell = new TextSettingsCell(context);
        apiCell.setBackground(Theme.getSelectorDrawable(true));
        apiCell.setTextAndValue(
                LocaleController.getString(R.string.ApiConfigButton),
                CustomApiConfig.getSummary(context),
                false
        );
        apiCell.setOnClickListener(v -> CustomApiConfig.showConfigDialog(getParentActivity(), this::rebuildContent));
        settingsBlock.addView(apiCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        contentContainer.addView(settingsBlock, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        contentContainer.addView(new ShadowSectionCell(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Accounts section
        LinearLayout accountsBlock = new LinearLayout(context);
        accountsBlock.setOrientation(LinearLayout.VERTICAL);
        accountsBlock.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        HeaderCell accountsHeader = new HeaderCell(context);
        accountsHeader.setText(LocaleController.formatString(
                "SessionManagerAccountsHeader",
                R.string.SessionManagerAccountsHeader,
                totalUsed
        ));
        accountsBlock.addView(accountsHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (accounts.isEmpty()) {
            TextView emptyText = new TextView(context);
            emptyText.setText(LocaleController.getString(R.string.SessionManagerNoAccounts));
            emptyText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            emptyText.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
            emptyText.setGravity(Gravity.CENTER);
            emptyText.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(20), AndroidUtilities.dp(24), AndroidUtilities.dp(24));
            accountsBlock.addView(emptyText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        } else {
            for (int i = 0; i < accounts.size(); i++) {
                final int acc = accounts.get(i);
                accountsBlock.addView(buildAccountRow(context, acc, i < accounts.size() - 1),
                        LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            }
        }

        contentContainer.addView(accountsBlock, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        contentContainer.addView(new ShadowSectionCell(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView footer = new TextView(context);
        footer.setText(LocaleController.getString(R.string.SessionManagerScreenFooter));
        footer.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        footer.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText4));
        footer.setLineSpacing(AndroidUtilities.dp(2), 1f);
        footer.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(6), AndroidUtilities.dp(20), AndroidUtilities.dp(24));
        contentContainer.addView(footer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
    }

    private LinearLayout createStatBadge(Context ctx, String value, String label, int accentColor) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(10));
        bg.setColor(Color.argb(20, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)));
        card.setBackground(bg);

        TextView valView = new TextView(ctx);
        valView.setText(value);
        valView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        valView.setTypeface(AndroidUtilities.bold());
        valView.setTextColor(accentColor);
        card.addView(valView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        TextView lblView = new TextView(ctx);
        lblView.setText(label);
        lblView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        lblView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        card.addView(lblView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        return card;
    }

    private LinearLayout buildAccountRow(Context ctx, int account, boolean showDivider) {
        final UserConfig cfg = UserConfig.getInstance(account);
        final TLGen_User user = cfg.getCurrentUser();
        final boolean isSessionAcc = cfg.isSessionFileAccount;
        final boolean isOnline = SessionConnectionManager.isConnected(account);
        final boolean isCurrent = (account == UserConfig.selectedAccount);
        final boolean hasCustomProxy = AccountProxyConfig.hasEnabledCustomProxy(ctx, account);

        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(12), AndroidUtilities.dp(16), AndroidUtilities.dp(10));

        // Top line: avatar + name + subtitle
        LinearLayout infoRow = new LinearLayout(ctx);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);

        AvatarDrawable avatarDrawable = new AvatarDrawable();
        avatarDrawable.setInfo(user);

        FrameLayout avatarContainer = new FrameLayout(ctx) {
            private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void dispatchDraw(Canvas canvas) {
                if (isCurrent) {
                    dotPaint.setStyle(Paint.Style.STROKE);
                    dotPaint.setStrokeWidth(AndroidUtilities.dp(1.5f));
                    dotPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
                    canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, AndroidUtilities.dp(20.5f), dotPaint);
                }
                super.dispatchDraw(canvas);
                dotPaint.setStyle(Paint.Style.FILL);
                float cx = getWidth() - AndroidUtilities.dp(5.5f);
                float cy = getHeight() - AndroidUtilities.dp(5.5f);
                dotPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
                canvas.drawCircle(cx, cy, AndroidUtilities.dp(6f), dotPaint);
                dotPaint.setColor(isOnline ? SessionUiHelper.COLOR_ONLINE : SessionUiHelper.COLOR_OFFLINE);
                canvas.drawCircle(cx, cy, AndroidUtilities.dp(4.2f), dotPaint);
            }
        };

        BackupImageView avatarView = new BackupImageView(ctx);
        avatarView.setRoundRadius(AndroidUtilities.dp(19));
        avatarView.getImageReceiver().setCurrentAccount(account);
        avatarView.setForUserOrChat(user, avatarDrawable);
        if (isCurrent) {
            avatarView.setScaleX(0.88f);
            avatarView.setScaleY(0.88f);
        }
        avatarContainer.addView(avatarView, LayoutHelper.createFrame(38, 38, Gravity.CENTER));
        infoRow.addView(avatarContainer, LayoutHelper.createLinear(44, 44, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);

        LinearLayout nameLine = new LinearLayout(ctx);
        nameLine.setOrientation(LinearLayout.HORIZONTAL);
        nameLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameView = new TextView(ctx);
        nameView.setText(user != null ? UserObject.getUserName(user) : ("Account " + (account + 1)));
        nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        nameView.setTypeface(AndroidUtilities.bold());
        nameView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.END);
        nameLine.addView(nameView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 6, 0));

        if (isCurrent) {
            TextView activeBadge = new TextView(ctx);
            activeBadge.setText(LocaleController.getString(R.string.SessionManagerActiveBadge));
            activeBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
            activeBadge.setTypeface(AndroidUtilities.bold());
            int accent = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
            activeBadge.setTextColor(accent);
            activeBadge.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(2), AndroidUtilities.dp(6), AndroidUtilities.dp(2));
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setCornerRadius(AndroidUtilities.dp(6));
            badgeBg.setColor(Color.argb(26, Color.red(accent), Color.green(accent), Color.blue(accent)));
            activeBadge.setBackground(badgeBg);
            nameLine.addView(activeBadge, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        }

        texts.addView(nameLine, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        String fmt = isSessionAcc
                ? ((cfg.sessionFormat != null && !cfg.sessionFormat.isEmpty()) ? cfg.sessionFormat : "Session File")
                : "Phone Login";
        String dc = (isSessionAcc && cfg.sessionDcId > 0) ? ("DC " + cfg.sessionDcId) : ("Slot " + (account + 1));
        String proxyBadge = AccountProxyConfig.getShortBadge(ctx, account);
        String meta = fmt + "  •  " + dc + "  •  " + proxyBadge;

        TextView metaView = new TextView(ctx);
        metaView.setText(meta);
        metaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        metaView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(metaView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

        infoRow.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        row.addView(infoRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Action pills row
        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        int accentBlue = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
        int redColor = Theme.getColor(Theme.key_text_RedRegular);
        int grayColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2);

        if (isSessionAcc) {
            View toggleChip = createActionChip(
                    ctx,
                    isOnline ? R.drawable.msg_leave : R.drawable.msg_retry,
                    LocaleController.getString(isOnline ? R.string.SessionFileDisconnect : R.string.SessionFileConnect),
                    isOnline ? SessionUiHelper.COLOR_OFFLINE : SessionUiHelper.COLOR_ONLINE
            );
            toggleChip.setOnClickListener(v -> {
                if (SessionConnectionManager.isConnected(account)) {
                    SessionConnectionManager.disconnect(account);
                    SessionConnectionManager.showStatusBulletin(getParentActivity(), false);
                } else {
                    SessionConnectionManager.connect(account);
                    SessionConnectionManager.showStatusBulletin(getParentActivity(), true);
                }
                rebuildContent();
            });
            btnRow.addView(toggleChip, LayoutHelper.createLinear(0, 34, 1f, 0, 0, 4, 0));
        }

        View switchChip = createActionChip(
                ctx,
                R.drawable.msg_openin,
                LocaleController.getString(isCurrent ? R.string.SessionManagerCurrentAction : R.string.SessionManagerSwitchAction),
                isCurrent ? grayColor : accentBlue
        );
        switchChip.setAlpha(isCurrent ? 0.55f : 1f);
        switchChip.setOnClickListener(v -> {
            if (!isCurrent && getParentActivity() instanceof LaunchActivity) {
                ((LaunchActivity) getParentActivity()).switchToAccount(account, true);
            }
        });
        btnRow.addView(switchChip, LayoutHelper.createLinear(0, 34, 1f, isSessionAcc ? 2 : 0, 0, 4, 0));

        View proxyChip = createActionChip(
                ctx,
                R.drawable.outline_shield_check,
                LocaleController.getString(R.string.AccountProxyShortAction),
                hasCustomProxy ? SessionUiHelper.COLOR_ONLINE : accentBlue
        );
        proxyChip.setOnClickListener(v -> AccountProxyConfig.showProxyDialog(getParentActivity(), account, this::rebuildContent));
        btnRow.addView(proxyChip, LayoutHelper.createLinear(0, 34, 0.85f, 2, 0, 4, 0));

        View logoutChip = createActionChip(
                ctx,
                R.drawable.msg_delete,
                LocaleController.getString(R.string.SessionManagerLogoutShort),
                redColor
        );
        logoutChip.setOnClickListener(v -> confirmLogout(account, user != null ? UserObject.getUserName(user) : ("Account " + (account + 1))));
        btnRow.addView(logoutChip, LayoutHelper.createLinear(0, 34, 0.85f, 2, 0, 0, 0));

        row.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 10, 0, 0));
        wrapper.addView(row, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (showDivider) {
            View divider = new View(ctx);
            divider.setBackgroundColor(Theme.getColor(Theme.key_divider));
            wrapper.addView(divider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 72, 0, 16, 0));
        }

        return wrapper;
    }

    private LinearLayout createActionChip(Context ctx, int iconRes, String label, int color) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(8));
        bg.setColor(Color.argb(22, Color.red(color), Color.green(color), Color.blue(color)));
        chip.setBackground(bg);

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(iconRes);
        icon.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.MULTIPLY));
        icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        chip.addView(icon, LayoutHelper.createLinear(15, 15, Gravity.CENTER_VERTICAL, 0, 0, 4, 0));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(color);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        chip.addView(tv, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        return chip;
    }

    private void confirmLogout(int account, String accountName) {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(LocaleController.getString(R.string.LogOut));
        builder.setMessage(LocaleController.formatString(
                "SessionManagerLogoutConfirm",
                R.string.SessionManagerLogoutConfirm,
                accountName
        ));
        builder.setPositiveButton(LocaleController.getString(R.string.LogOut), (d, w) -> {
            AccountProxyConfig.clear(getParentActivity(), account);
            MessagesController.getInstance(account).performLogout(1);
            AndroidUtilities.runOnUIThread(this::rebuildContent, 250);
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.makeRed(DialogInterface.BUTTON_POSITIVE);
        builder.show();
    }

    private void showImportDialog() {
        if (getParentActivity() == null) {
            return;
        }
        SessionUiHelper.showImportSessionDialog(
                getParentActivity(),
                () -> SessionFileImporter.openFilePicker(this),
                () -> SessionUiHelper.showPasteStringDialog(getParentActivity(), raw -> startStringImport(raw, false)),
                () -> CustomApiConfig.showConfigDialog(getParentActivity(), this::rebuildContent)
        );
    }

    private void showProgress(String message) {
        if (getParentActivity() == null) {
            return;
        }
        if (progressDialog == null) {
            progressDialog = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
            progressDialog.setCanCancel(false);
        }
        progressDialog.setMessage(message);
        try {
            if (!progressDialog.isShowing()) {
                progressDialog.show();
            }
        } catch (Throwable ignore) {
        }
    }

    private void dismissProgress() {
        if (progressDialog != null) {
            try {
                progressDialog.dismiss();
            } catch (Throwable ignore) {
            }
            progressDialog = null;
        }
    }

    private void startSingleFileImport(Uri uri, boolean allowDuplicateUser) {
        if (getParentActivity() == null) {
            return;
        }
        showProgress(LocaleController.getString(R.string.SessionFileImporting));
        SessionFileImporter.importFromUriAsync(
                getParentActivity().getApplicationContext(),
                uri,
                -1,
                allowDuplicateUser,
                result -> handleSingleResult(result, () -> startSingleFileImport(uri, true))
        );
    }

    private void startStringImport(String raw, boolean allowDuplicateUser) {
        if (getParentActivity() == null) {
            return;
        }
        showProgress(LocaleController.getString(R.string.SessionFileImporting));
        SessionFileImporter.importFromStringAsync(
                raw,
                -1,
                allowDuplicateUser,
                result -> handleSingleResult(result, () -> startStringImport(raw, true))
        );
    }

    private void handleSingleResult(SessionFileImporter.ImportResult result, Runnable retryAllowDuplicate) {
        dismissProgress();
        if (getParentActivity() == null) {
            return;
        }
        if (result.duplicateKey) {
            SessionUiHelper.showDuplicateSessionDialog(getParentActivity(), result.errorMessage, result.existingSlot);
            return;
        }
        if (result.duplicateUser) {
            SessionUiHelper.showDuplicateUserDialog(getParentActivity(), result.errorMessage, retryAllowDuplicate);
            return;
        }
        if (!result.success) {
            AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
            builder.setTitle(LocaleController.getString(R.string.SessionFileLoginTitle));
            builder.setMessage(result.errorMessage);
            builder.setPositiveButton(LocaleController.getString(R.string.OK), null);
            builder.show();
            return;
        }
        SessionFileImporter.finalizeImportedAccount(
                result.accountSlot,
                result.user,
                result.formatName,
                result.dcId,
                result.keyFingerprint,
                true
        );
        rebuildContent();
        SessionConnectionManager.showStatusBulletin(getParentActivity(), true);
    }

    private void startBulkImport(List<Uri> uris) {
        if (getParentActivity() == null) {
            return;
        }
        showProgress(LocaleController.formatString(
                "SessionBulkProgress",
                R.string.SessionBulkProgress,
                1,
                uris.size(),
                SessionFileImporter.resolveDisplayName(getParentActivity(), uris.get(0))
        ));
        SessionFileImporter.importMultipleFromUrisAsync(
                getParentActivity().getApplicationContext(),
                uris,
                false,
                (current, total, fileName) -> showProgress(LocaleController.formatString(
                        "SessionBulkProgress",
                        R.string.SessionBulkProgress,
                        current,
                        total,
                        fileName
                )),
                batchResult -> {
                    dismissProgress();
                    rebuildContent();
                    if (getParentActivity() != null) {
                        SessionUiHelper.showBatchImportSummaryDialog(getParentActivity(), batchResult);
                    }
                }
        );
    }
}
