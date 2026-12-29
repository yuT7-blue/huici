package com.huici.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int NOTIFICATION_REQUEST = 1;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private Appearance ui;
    private EditText code;
    private TextView codeLabel;
    private LinearLayout codeActions;
    private Button paste;
    private Button clear;
    private TextView title;
    private TextView detail;
    private TextView status;
    private LinearLayout feedback;
    private TextView feedbackTitle;
    private TextView feedbackDetail;
    private Button permissions;
    private Button notificationSettings;
    private Button check;
    private Button toggle;
    private Button pair;
    private Button rename;
    private Button unpair;
    private Peer peer;
    private boolean pairingVisible;
    private boolean busy;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Appearance(this);
        var page = new ScrollView(this);
        page.setFillViewport(true);
        page.setBackgroundColor(ui.paper);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(ui.dp(22), ui.dp(20), ui.dp(22), ui.dp(24));
        content.setFocusableInTouchMode(true);
        page.addView(content);
        if (Build.VERSION.SDK_INT >= 35) {
            page.setOnApplyWindowInsetsListener((view, insets) -> {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() |
                    WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                page.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(page);
        page.post(this::styleSystemBars);
        content.requestFocus();

        add(content, ui.text("回此", 15, ui.accent, true), 0);
        title = ui.text("", 28, ui.ink, true);
        detail = ui.text("", 15, ui.muted, false);
        add(content, title, 9);
        add(content, detail, 5);

        status = ui.text("", 15, ui.ink, true);
        add(content, status, 18);
        code = new EditText(this);
        code.setId(View.generateViewId());
        codeLabel = ui.text("配对码", 15, ui.ink, true);
        codeLabel.setLabelFor(code.getId());
        add(content, codeLabel, 18);
        code.setHint("huici1.…");
        code.setTextColor(ui.ink);
        code.setHintTextColor(ui.muted);
        code.setTextSize(15);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        code.setGravity(Gravity.TOP | Gravity.START);
        code.setMinLines(2);
        code.setMaxLines(3);
        code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        code.setBackground(ui.field(ui.line, false));
        code.setOnFocusChangeListener((view, focused) ->
            code.setBackground(ui.field(focused ? ui.accent : ui.line, focused)));
        code.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        add(content, code, 6);
        codeActions = new LinearLayout(this);
        paste = ui.button("粘贴", false);
        paste.setOnClickListener(view -> pastePairing());
        codeActions.addView(paste, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        clear = ui.button("清空", false);
        clear.setOnClickListener(view -> {
            code.getText().clear();
            clearFeedback();
        });
        var clearLayout = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        clearLayout.setMarginStart(ui.dp(8));
        codeActions.addView(clear, clearLayout);
        add(content, codeActions, 8);
        feedback = new LinearLayout(this);
        feedback.setOrientation(LinearLayout.VERTICAL);
        feedback.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedbackTitle = ui.text("", 14, ui.ink, true);
        feedbackDetail = ui.text("", 14, ui.muted, false);
        feedback.addView(feedbackTitle);
        add(feedback, feedbackDetail, 2);
        add(content, feedback, 8);
        clearFeedback();
        code.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                clearFeedback();
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        pair = addButton(content, "连接 Windows", true, this::pair);
        permissions = addButton(content, "允许显示解锁提示", true, this::requestOverlay);
        notificationSettings = addButton(content, "打开通知设置", false, () ->
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));
        toggle = addButton(content, "开启解锁提醒", true, this::toggle);
        check = addButton(content, "检查电脑连接", false, this::checkConnection);
        rename = addButton(content, "重新配对", false, () -> {
            pairingVisible = !pairingVisible;
            code.getText().clear();
            clearFeedback();
            updateControls();
        });
        unpair = addButton(content, "解除配对", false, this::unpair);
    }

    @Override protected void onResume() {
        super.onResume();
        try {
            peer = Peer.restore(this);
        } catch (Exception invalid) {
            peer = null;
            Peer.forget(this);
        }
        if (ReminderService.running && (!Settings.canDrawOverlays(this) || !ReminderService.notificationsEnabled(this))) {
            stopReminder();
            toggle.postDelayed(this::updateControls, 250);
        }
        updateControls();
    }

    private void add(LinearLayout parent, View view, int margin) {
        var layout = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        layout.topMargin = ui.dp(margin);
        parent.addView(view, layout);
    }

    private Button addButton(LinearLayout parent, String label, boolean primary, Runnable action) {
        Button button = ui.button(label, primary);
        button.setOnClickListener(view -> action.run());
        add(parent, button, 10);
        return button;
    }

    private void styleSystemBars() {
        var window = getWindow();
        if (Build.VERSION.SDK_INT < 35) {
            window.setStatusBarColor(ui.paper);
            window.setNavigationBarColor(ui.paper);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            int lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            window.getInsetsController().setSystemBarsAppearance(ui.dark ? 0 : lightBars, lightBars);
        } else {
            int lightBars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            window.getDecorView().setSystemUiVisibility(ui.dark ? 0 : lightBars);
        }
    }

    private void showFeedback(String heading, String message, boolean error) {
        feedbackTitle.setText(heading);
        feedbackDetail.setText(message);
        feedbackDetail.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        feedbackTitle.setTextColor(error ? ui.error : ui.ink);
        feedbackDetail.setTextColor(error ? ui.error : ui.muted);
        feedback.setBackground(ui.surface(error ? ui.errorSurface : ui.card, 10));
        feedback.setVisibility(View.VISIBLE);
    }

    private void clearFeedback() {
        feedback.setVisibility(View.GONE);
    }

    private void updateControls() {
        boolean connected = peer != null;
        boolean allowed = Settings.canDrawOverlays(this);
        boolean showPairing = !connected || pairingVisible;
        title.setText(showPairing ? "连接电脑" : "安卓解锁提醒");
        detail.setText(showPairing ? "同一 Wi-Fi 不会同步剪贴板。请把 Windows 小窗的配对码传到此手机再粘贴。连接后可读取任务简称、所选核对项、轮次、版本和有效时间。" :
            "首次解锁时看一眼当前 Codex 任务。");
        status.setVisibility(showPairing ? View.GONE : View.VISIBLE);
        codeLabel.setVisibility(showPairing ? View.VISIBLE : View.GONE);
        code.setVisibility(showPairing ? View.VISIBLE : View.GONE);
        codeActions.setVisibility(showPairing ? View.VISIBLE : View.GONE);
        pair.setVisibility(showPairing ? View.VISIBLE : View.GONE);
        permissions.setVisibility(!showPairing && !allowed ? View.VISIBLE : View.GONE);
        notificationSettings.setVisibility(!showPairing && !ReminderService.notificationsEnabled(this) ? View.VISIBLE : View.GONE);
        check.setVisibility(showPairing ? View.GONE : View.VISIBLE);
        check.setEnabled(!busy);
        toggle.setVisibility(!showPairing && allowed ? View.VISIBLE : View.GONE);
        rename.setVisibility(connected ? View.VISIBLE : View.GONE);
        unpair.setVisibility(showPairing ? View.GONE : View.VISIBLE);
        code.setEnabled(!busy);
        paste.setEnabled(!busy);
        clear.setEnabled(!busy);
        pair.setEnabled(!busy);
        toggle.setEnabled(!busy);
        rename.setEnabled(!busy);
        unpair.setEnabled(!busy);
        pair.setText(busy ? "正在连接…" : "连接 Windows");
        rename.setText(showPairing ? "取消重新配对" : "重新配对");
        toggle.setText(ReminderService.running ? "暂停解锁提醒" : "开启解锁提醒");
        status.setText(connected ? "已配对 · " + peer.address() +
            (ReminderService.running ? " · 提醒已开启" : " · 提醒已暂停") + lastUnlock() : "");
    }

    private String lastUnlock() {
        var history = getSharedPreferences("unlock_history", MODE_PRIVATE);
        if (!history.contains("result")) return "";
        String last = "\n上次解锁 · " + history.getString("result", "");
        if (history.contains("request_ms")) last += "\n请求耗时 " + history.getLong("request_ms", 0) + " ms";
        if (history.contains("focus_ms")) last += "  获焦 +" + history.getLong("focus_ms", 0) + " ms";
        if (history.contains("dismiss_ms")) last += "  关闭 +" + history.getLong("dismiss_ms", 0) + " ms";
        return last;
    }

    private void checkConnection() {
        Peer connection = peer;
        busy = true;
        updateControls();
        showFeedback("正在检查电脑连接…", "", false);
        network.execute(() -> {
            String message;
            boolean success = false;
            try {
                message = connection.current() == null ? "本轮无可展示内容。" : "电脑有有效任务，检查不会触发提醒。";
                success = true;
            } catch (Peer.Revoked revoked) {
                connection.forgetIfCurrent(getApplicationContext());
                message = "配对已失效，请重新配对。";
            } catch (Exception offline) {
                message = "检查电脑是否已启动联动、地址是否变化，以及两台设备能否在局域网互访。";
            }
            boolean online = success;
            String detail = message;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy = false;
                if (!getSharedPreferences("connection", MODE_PRIVATE).contains("token")) {
                    peer = null;
                    stopReminder();
                }
                showFeedback(online ? "电脑可达" : "无法确认连接", detail, !online);
                updateControls();
            });
        });
    }

    private void pastePairing() {
        var clip = getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence copied = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).getText() : null;
        if (copied == null || !copied.toString().contains("huici1.")) {
            showFeedback("剪贴板里没有回此配对码", "在 Windows 小窗点「复制配对码」，再点这里的「粘贴」。", true);
            return;
        }
        code.setText(copied);
        code.setSelection(code.length());
        clearFeedback();
    }

    private void pair() {
        String pairing = code.getText().toString();
        if (pairing.trim().isEmpty()) {
            showFeedback("还没有输入配对码", "在 Windows 小窗复制配对码，再回到这里粘贴。", true);
            return;
        }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(code.getWindowToken(), 0);
        stopReminder();
        busy = true;
        clearFeedback();
        updateControls();
        network.execute(() -> {
            Peer connection = null;
            Peer.PairingFailure problem = null;
            try {
                connection = Peer.pair(pairing);
                connection.save(getApplicationContext());
                // Re-pairing doesn't create a new unlock or a new Codex turn.
            } catch (Peer.PairingFailure error) {
                problem = error;
            }
            Peer result = connection;
            Peer.PairingFailure failure = problem;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy = false;
                if (result != null) {
                    peer = result;
                    code.setText("");
                    pairingVisible = false;
                    clearFeedback();
                } else {
                    showFeedback(failure.getMessage(), failure.nextStep, true);
                }
                updateControls();
            });
        });
    }

    private void requestOverlay() {
        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + getPackageName())));
    }

    private void toggle() {
        if (ReminderService.running) {
            stopReminder();
            clearFeedback();
            toggle.postDelayed(this::updateControls, 250);
        } else if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, NOTIFICATION_REQUEST);
        } else {
            startReminder();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != NOTIFICATION_REQUEST) return;
        if (results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startReminder();
        } else {
            showFeedback("提醒未开启", "未授权通知。可在通知设置中允许回此，再回来开启解锁提醒。", true);
            updateControls();
        }
    }

    private void startReminder() {
        if (peer == null || !Settings.canDrawOverlays(this)) return;
        if (!ReminderService.notificationsEnabled(this)) {
            showFeedback("提醒未开启", "请允许回此的解锁提醒通知，以便随时返回这里暂停提醒。", true);
            updateControls();
            return;
        }
        startForegroundService(new Intent(this, ReminderService.class));
        toggle.postDelayed(() -> {
            if (ReminderService.running) clearFeedback();
            else showFeedback("提醒未开启", "检查回此的显示权限，再点「开启解锁提醒」。", true);
            updateControls();
        }, 300);
    }

    private void stopReminder() {
        stopService(new Intent(this, ReminderService.class));
    }

    private void unpair() {
        Peer connection = peer;
        if (connection == null) return;
        stopReminder();
        busy = true;
        updateControls();
        network.execute(() -> {
            boolean revoked;
            try {
                connection.unpair();
                connection.forgetIfCurrent(getApplicationContext());
                revoked = true;
            } catch (Exception unavailable) {
                revoked = false;
            }
            boolean done = revoked;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                busy = false;
                if (done) {
                    peer = null;
                    pairingVisible = false;
                    code.setText("");
                    showFeedback("已解除配对", "", false);
                } else {
                    showFeedback("手机端提醒已暂停", "让 Windows 小窗重新联动后再解绑，也可以在电脑上直接解除配对。", true);
                }
                updateControls();
            });
        });
    }

    @Override protected void onDestroy() {
        network.shutdownNow();
        super.onDestroy();
    }
}
