package com.sasakiy84.beryfreader;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ReaderUi {
    static final int PAPER = R.color.beryf_paper;
    static final int CARD = R.color.beryf_surface;
    static final int INK = R.color.beryf_ink;
    static final int MUTED = R.color.beryf_muted;
    static final int GREEN = R.color.beryf_green;
    static final int LIGHT_GREEN = R.color.beryf_tint;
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

    static GradientDrawable surface(Context context, int fill, int stroke, int radius) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(context.getColor(fill));
        result.setCornerRadius(dp(context, radius));
        if (stroke != 0) result.setStroke(dp(context, 1), context.getColor(stroke));
        return result;
    }

    static void clickable(View view, int fill, int stroke, int radius) {
        Context context = view.getContext();
        int ripple = fill == GREEN ? R.color.beryf_ripple_on_green : R.color.beryf_ripple;
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(context.getColor(ripple)),
                surface(context, fill, stroke, radius), surface(context, android.R.color.white, 0, radius)));
    }

    static TextView button(Context context, String value, boolean primary, Runnable action) {
        TextView button = label(context, value, 14, primary ? R.color.beryf_cream : GREEN);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 12), dp(context, 6), dp(context, 12), dp(context, 6));
        clickable(button, primary ? GREEN : LIGHT_GREEN, 0, 12);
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
        clickable(button, LIGHT_GREEN, 0, 12);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    static void gap(LinearLayout column, int height) {
        column.addView(new View(column.getContext()), new LinearLayout.LayoutParams(1, dp(column.getContext(), height)));
    }
}
