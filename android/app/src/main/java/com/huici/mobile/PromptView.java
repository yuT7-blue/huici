package com.huici.mobile;

import android.content.Context;
import android.os.Build;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

final class PromptView extends LinearLayout {
    private final Runnable dismiss;
    private final Runnable onFocused;
    private final TextView title;
    private final TextView thought;
    private final LinearLayout thoughtCard;
    private boolean focused;
    private Object backCallback;

    PromptView(Context context, Runnable dismiss, Runnable onFocused) {
        super(context);
        this.dismiss = dismiss;
        this.onFocused = onFocused;
        Appearance ui = new Appearance(context);
        setBackgroundColor(ui.paper);
        setOrientation(VERTICAL);
        setPadding(ui.dp(22), ui.dp(12), ui.dp(22), ui.dp(16));
        setFocusableInTouchMode(true);
        var scroll = new ScrollView(context);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));
        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(16));
        scroll.addView(content);
        TextView brand = ui.text("回此", 15, ui.accent, true);
        brand.setPadding(0, 0, 0, ui.dp(35));
        content.addView(brand);
        content.addView(ui.text("电脑上的 Codex 正在处理", 14, ui.muted, false));
        title = ui.text("", 27, ui.ink, true);
        title.setPadding(0, ui.dp(6), 0, 0);
        content.addView(title);

        thoughtCard = new LinearLayout(context);
        thoughtCard.setOrientation(LinearLayout.VERTICAL);
        thoughtCard.setPadding(ui.dp(16), ui.dp(13), ui.dp(16), ui.dp(15));
        thoughtCard.setBackground(ui.surface(ui.card, 16));
        var thoughtLayout = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        thoughtLayout.topMargin = ui.dp(24);
        content.addView(thoughtCard, thoughtLayout);
        thoughtCard.addView(ui.text("想一想", 13, ui.muted, false));
        thought = ui.text("", 17, ui.ink, false);
        thought.setPadding(0, ui.dp(6), 0, 0);
        thoughtCard.addView(thought);

        var continueButton = ui.button("继续使用手机", true);
        continueButton.setOnClickListener(view -> dismiss.run());
        addView(continueButton, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    void update(Peer.State state) {
        title.setText(state.title());
        thought.setText(state.thought());
        thoughtCard.setVisibility(state.thought().isEmpty() ? GONE : VISIBLE);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (Build.VERSION.SDK_INT >= 33) {
            OnBackInvokedDispatcher dispatcher = findOnBackInvokedDispatcher();
            if (dispatcher != null) {
                OnBackInvokedCallback callback = dismiss::run;
                backCallback = callback;
                dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            OnBackInvokedDispatcher dispatcher = findOnBackInvokedDispatcher();
            if (dispatcher != null) dispatcher.unregisterOnBackInvokedCallback((OnBackInvokedCallback) backCallback);
        }
        super.onDetachedFromWindow();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) dismiss.run();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!focused && hasFocus && isShown()) onFocused.run();
        if (focused && !hasFocus) postDelayed(() -> {
            if (isAttachedToWindow() && !hasWindowFocus()) dismiss.run();
        }, 150);
        focused = hasFocus;
    }
}
