package com.huici.mobile;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Display;
import android.view.Gravity;
import android.view.WindowManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ReminderService extends Service {
    private static final String CHANNEL = "unlock_reminders";
    private static final long CHECK_INTERVAL_MS = 750;
    static boolean running;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Runnable poll = this::pollVisible;
    private final Runnable expire = this::dismiss;
    private Peer peer;
    private SharedPreferences history;
    private Context promptContext;
    private WindowManager windows;
    private PromptView prompt;
    private Peer.State shown;
    private boolean registered;
    private boolean waitingForUnlock = true;
    private int generation;
    private int boot;
    private long unlockTime;

    static boolean notificationsEnabled(Context context) {
        var manager = context.getSystemService(NotificationManager.class);
        var channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled() &&
            (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                waitingForUnlock = true;
                dismiss();
            } else if (Intent.ACTION_USER_PRESENT.equals(intent.getAction()) && waitingForUnlock) {
                waitingForUnlock = false;
                onUnlock();
            }
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_NOT_STICKY;
        try {
            peer = Peer.restore(this);
            if (peer == null || !Settings.canDrawOverlays(this) || !notificationsEnabled(this)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            Notification notification = notification();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(1, notification);
            }
            promptContext = this;
            if (Build.VERSION.SDK_INT >= 30) {
                Display display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
                promptContext = createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            }
            windows = promptContext.getSystemService(WindowManager.class);
            history = getSharedPreferences("unlock_history", MODE_PRIVATE);
            boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_PRESENT);
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_EXPORTED);
            else registerReceiver(screen, filter);
            registered = true;
            running = true;
        } catch (Exception error) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification notification() {
        var manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
            CHANNEL, "解锁提醒", NotificationManager.IMPORTANCE_LOW));
        var open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle("回此解锁提醒已开启").setContentText("点此查看连接或暂停提醒")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setOngoing(true).build();
    }

    private boolean canShow() {
        return Settings.canDrawOverlays(this) && notificationsEnabled(this) && getSystemService(PowerManager.class).isInteractive() &&
            !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private void onUnlock() {
        if (!Settings.canDrawOverlays(this) || !notificationsEnabled(this)) {
            stopSelf();
            return;
        }
        long unlockedAt = SystemClock.elapsedRealtime();
        unlockTime = unlockedAt;
        long previous = history.getInt("boot", -2) == boot ? history.getLong("elapsed", 0) : 0;
        if (previous >= unlockedAt) previous = 0;
        history.edit().putInt("boot", boot).putLong("elapsed", unlockedAt)
            .putString("result", "未显示").remove("request_ms").remove("focus_ms").remove("dismiss_ms").apply();
        if (!canShow()) return;
        long previousUnlock = previous;
        int ticket = ++generation;
        fetch(ticket, (state, received, started, offline) -> {
            history.edit().putLong("request_ms", received - started).apply();
            String consumed = history.getString("consumed_round", history.getString("shown_round", ""));
            if (state == null) {
                result(offline ? "电脑不可达或响应无效" : "无可展示任务");
            } else if (!UnlockGate.eligible(state.round(), consumed, state.startedAgoMs(),
                    previousUnlock, unlockedAt, received)) {
                result(state.round().equals(consumed) ? "本轮已检查" : "错过首次解锁或时机不确定");
            } else {
                // Consume the opportunity even if the system refuses the window.
                history.edit().putString("consumed_round", state.round()).apply();
                show(state, started);
            }
        });
    }

    private void result(String status) {
        history.edit().putString("result", status).apply();
    }

    private interface Reply {
        void accept(Peer.State state, long received, long started, boolean offline);
    }

    private void fetch(int ticket, Reply reply) {
        network.execute(() -> {
            long started = SystemClock.elapsedRealtime();
            Peer.State value = null;
            boolean revoked = false;
            boolean failed = false;
            try {
                value = peer.current();
            } catch (Peer.Revoked error) {
                revoked = true;
            } catch (Exception offline) {
                failed = true;
            }
            Peer.State result = value;
            boolean wasRevoked = revoked;
            boolean offline = failed;
            long received = SystemClock.elapsedRealtime();
            ui.post(() -> {
                if (ticket != generation || !running) return;
                if (wasRevoked) {
                    peer.forgetIfCurrent(this);
                    dismiss();
                    stopSelf();
                } else {
                    reply.accept(result, received, started, offline);
                }
            });
        });
    }

    private void show(Peer.State state, long started) {
        PromptView view = new PromptView(promptContext, this::dismiss, () -> {
            if (shown == null || !shown.round().equals(state.round()) || history.contains("focus_ms")) return;
            history.edit().putString("shown_round", state.round()).putString("result", "提示已获得焦点")
                .putLong("focus_ms", SystemClock.elapsedRealtime() - unlockTime).apply();
        });
        view.update(state);
        var params = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_SECURE, PixelFormat.OPAQUE);
        params.gravity = Gravity.TOP;
        params.setTitle("HuiciUnlockPrompt");
        if (!canShow() || !UnlockGate.inTime(unlockTime, started, SystemClock.elapsedRealtime(), state.validForMs())) {
            result("任务过期或无法及时显示");
            return;
        }
        try {
            windows.addView(view, params);
            prompt = view;
            shown = state;
            result("窗口已添加，未获得焦点");
        } catch (WindowManager.BadTokenException | SecurityException denied) {
            result("系统未允许显示");
            return;
        }
        // Keyguard's exit animation can delay focus even after USER_PRESENT has arrived.
        ui.postDelayed(() -> {
            if (prompt == view && !view.hasWindowFocus()) dismiss();
        }, 1200);
        extendVisible(state, started);
    }

    private void extendVisible(Peer.State state, long started) {
        ui.removeCallbacks(expire);
        ui.postDelayed(expire, started + state.validForMs() - SystemClock.elapsedRealtime());
        ui.postDelayed(poll, CHECK_INTERVAL_MS);
    }

    private void pollVisible() {
        if (prompt == null) return;
        fetch(generation, (state, received, started, offline) -> {
            if (prompt == null) return;
            if (state == null || !canShow() || !state.round().equals(shown.round()) ||
                state.version() < shown.version() || state.validForMs() <= SystemClock.elapsedRealtime() - started) {
                dismiss();
                return;
            }
            if (state.version() > shown.version()) prompt.update(state);
            shown = state;
            extendVisible(state, started);
        });
    }

    private void dismiss() {
        generation++;
        ui.removeCallbacks(expire);
        ui.removeCallbacks(poll);
        if (prompt != null) {
            PromptView view = prompt;
            prompt = null;
            shown = null;
            if (view.isAttachedToWindow()) windows.removeViewImmediate(view);
            history.edit().putLong("dismiss_ms", SystemClock.elapsedRealtime() - unlockTime).apply();
        }
    }

    @Override public void onDestroy() {
        running = false;
        dismiss();
        if (registered) unregisterReceiver(screen);
        ui.removeCallbacksAndMessages(null);
        network.shutdownNow();
        super.onDestroy();
    }
}
