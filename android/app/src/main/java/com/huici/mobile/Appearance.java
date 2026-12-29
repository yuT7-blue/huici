package com.huici.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;
import android.widget.TextView;

final class Appearance {
    final Context context;
    final boolean dark;
    final int paper;
    final int surface;
    final int ink;
    final int muted;
    final int card;
    final int accent;
    final int onAccent;
    final int line;
    final int error;
    final int errorSurface;

    Appearance(Context context) {
        this.context = context;
        dark = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        paper = dark ? 0xff17201b : 0xfff7faf7;
        surface = dark ? 0xff202b24 : 0xffffffff;
        ink = dark ? 0xffe4f0e9 : 0xff172822;
        muted = dark ? 0xffacc4b4 : 0xff43584d;
        card = dark ? 0xff26342c : 0xffe8f0e9;
        accent = dark ? 0xffb5dec7 : 0xff25543f;
        onAccent = dark ? 0xff183428 : 0xffffffff;
        line = dark ? 0xff839b8c : 0xff74877a;
        error = dark ? 0xffffbaa9 : 0xff8c362b;
        errorSurface = dark ? 0xff432c27 : 0xfffaeae5;
    }

    int dp(int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    TextView text(CharSequence value, int size, int color, boolean bold) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    GradientDrawable surface(int color, int radius) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    GradientDrawable field(int color, boolean focused) {
        var shape = surface(surface, 12);
        shape.setStroke(dp(focused ? 2 : 1), color);
        return shape;
    }

    Button button(String label, boolean primary) {
        Button button = new Button(context);
        button.setText(label);
        button.setTextSize(16);
        int[][] states = {{-android.R.attr.state_enabled}, {}};
        button.setTextColor(new ColorStateList(states, new int[] {muted, primary ? onAccent : ink}));
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setPadding(dp(16), dp(8), dp(16), dp(8));
        button.setStateListAnimator(null);
        if (primary) button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        int fill = primary ? accent : card;
        var backgrounds = new StateListDrawable();
        backgrounds.addState(states[0], surface(card, 12));
        var focused = surface(fill, 12);
        focused.setStroke(dp(2), primary ? onAccent : accent);
        backgrounds.addState(new int[] {android.R.attr.state_focused}, focused);
        backgrounds.addState(states[1], surface(fill, 12));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30808080),
            backgrounds, null));
        return button;
    }
}
