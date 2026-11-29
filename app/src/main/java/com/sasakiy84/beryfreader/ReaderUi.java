package com.sasakiy84.beryfreader;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ReaderUi {
    static final int PAPER = 0xfffbf8f0;
    static final int CARD = 0xfff4f1e7;
    static final int INK = 0xff232b25;
    static final int MUTED = 0xff4c5a50;
    static final int GREEN = 0xff21594f;
    static final int LIGHT_GREEN = 0xffdce9df;
    static final int STROKE = 0xffc0c9bc;

    private ReaderUi() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static TextView text(Context context, CharSequence value, int size, int color) {
        TextView text = new TextView(context);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    static TextView label(Context context, CharSequence value, int size, int color) {
        TextView text = text(context, value, size, color);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    static GradientDrawable surface(Context context, int fill, int stroke, int radius) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(fill);
        result.setCornerRadius(dp(context, radius));
        if (stroke != 0) result.setStroke(dp(context, 1), stroke);
        return result;
    }

    static void clickable(View view, int fill, int stroke, int radius) {
        Context context = view.getContext();
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x330d6254),
                surface(context, fill, stroke, radius), surface(context, -1, 0, radius)));
    }

    static TextView button(Context context, String value, boolean primary, Runnable action) {
        TextView button = label(context, value, 14, primary ? 0xffffffff : GREEN);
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

    static void gap(LinearLayout column, int height) {
        column.addView(new View(column.getContext()), new LinearLayout.LayoutParams(1, dp(column.getContext(), height)));
    }
}
