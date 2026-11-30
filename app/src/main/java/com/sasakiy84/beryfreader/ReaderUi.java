package com.sasakiy84.beryfreader;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ReaderUi {
    static final int PAPER = R.color.beryf_paper;
    static final int SURFACE = R.color.beryf_surface;
    static final int INK = R.color.beryf_ink;
    static final int MUTED = R.color.beryf_muted;
    static final int STROKE = R.color.beryf_outline;

    private ReaderUi() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context context, CharSequence value, int size, int color) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(context.getColor(color));
        return text;
    }

    static TextView label(Context context, CharSequence value, int size, int color) {
        TextView text = text(context, value, size, color);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    static GradientDrawable surface(Context context, int fill, int stroke) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(context.getColor(fill));
        result.setStroke(dp(context, 1), context.getColor(stroke));
        return result;
    }

    static void clickable(View view, int fill) {
        setRipple(view, new ColorDrawable(view.getContext().getColor(fill)), fill == INK);
    }

    private static void setRipple(View view, Drawable background, boolean dark) {
        Context context = view.getContext();
        int ripple = dark ? R.color.beryf_ripple_on_dark : R.color.beryf_ripple;
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(context.getColor(ripple)),
                background, new ColorDrawable(Color.WHITE)));
    }

    static TextView button(Context context, String value, boolean primary, Runnable action) {
        TextView button = label(context, value, 14, primary ? SURFACE : INK);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6));
        if (primary) clickable(button, INK);
        else setRipple(button, surface(context, PAPER, R.color.beryf_button_outline), false);
        button.setFocusable(true);
        button.setOnClickListener(view -> action.run());
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        return button;
    }

    static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    static ImageButton iconButton(Context context, int icon, String description, Runnable action) {
        ImageButton button = new ImageButton(context);
        button.setImageResource(icon);
        button.setContentDescription(description);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)));
        clickable(button, android.R.color.transparent);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    static void gap(LinearLayout column, int height) {
        column.addView(new View(column.getContext()), new LinearLayout.LayoutParams(1, dp(column.getContext(), height)));
    }

    static View divider(Context context) {
        View divider = new View(context);
        divider.setBackgroundResource(STROKE);
        divider.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(context, 1)));
        return divider;
    }
}
