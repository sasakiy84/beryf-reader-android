package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

// The reader constructs this view with its page-loading callback.
@SuppressLint("ViewConstructor")
final class PdfDrawer extends LinearLayout {
    private final int handleHeight;
    private final Runnable load;
    private final DrawerHandle handle;
    private final FrameLayout viewport;
    private final OriginalPageView page;
    private final ProgressBar progress;
    private boolean requested;
    private boolean expanded;

    PdfDrawer(Context context, Runnable load) {
        super(context);
        this.load = load;
        setOrientation(VERTICAL);
        setBackground(surface(context, CARD, STROKE, 16));
        setClipToOutline(true);
        setElevation(dp(context, 6));
        handleHeight = dp(context, 48);
        handle = new DrawerHandle(context);
        View grip = new View(context);
        grip.setBackground(surface(context, MUTED, 0, 3));
        handle.addView(grip, new FrameLayout.LayoutParams(dp(context, 40), dp(context, 5), Gravity.CENTER));
        addView(handle, new LinearLayout.LayoutParams(-1, handleHeight));

        viewport = new FrameLayout(context);
        page = new OriginalPageView(context);
        viewport.addView(page, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(context);
        progress.setContentDescription("PDF ページを読み込み中");
        viewport.addView(progress, new FrameLayout.LayoutParams(dp(context, 32), dp(context, 32), Gravity.CENTER));
        viewport.setVisibility(GONE);
        addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        setLayoutParams(new LinearLayout.LayoutParams(-1, handleHeight));
        handle.setContentDescription("PDF パネルを開く");
    }

    boolean isExpanded() { return expanded; }

    void expand() {
        if (!expanded) resize(openHeight());
    }

    void collapse() { resize(handleHeight); }

    void setPage(Bitmap bitmap, RectF highlight) {
        progress.setVisibility(GONE);
        if (bitmap != null) {
            page.setPage(bitmap, highlight);
        } else {
            TextView error = text(getContext(), "PDF ページを表示できませんでした。", 14, MUTED);
            error.setGravity(Gravity.CENTER);
            viewport.addView(error, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    void setHighlight(RectF highlight) {
        if (page.hasPage()) page.setHighlight(highlight);
    }

    void dispose() { page.setPage(null, null); }

    private int openHeight() {
        return Math.max(handleHeight + dp(getContext(), 96), Math.round(((View) getParent()).getHeight() * 0.46f));
    }

    private void resize(int height) {
        int max = Math.max(handleHeight, Math.round(((View) getParent()).getHeight() * 0.87f));
        var layout = getLayoutParams();
        layout.height = Math.max(handleHeight, Math.min(max, height));
        setLayoutParams(layout);
        expanded = layout.height > handleHeight;
        viewport.setVisibility(expanded ? VISIBLE : GONE);
        handle.setContentDescription(expanded ? "PDF パネルを閉じる" : "PDF パネルを開く");
        if (expanded && !requested) {
            requested = true;
            load.run();
        }
    }

    private final class DrawerHandle extends FrameLayout {
        private final int slop;
        private float startY;
        private int startHeight;
        private boolean dragging;

        DrawerHandle(Context context) {
            super(context);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            setFocusable(true);
            setOnClickListener(view -> {
                if (expanded) collapse();
                else expand();
            });
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Button.class.getName();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    startY = event.getRawY();
                    startHeight = PdfDrawer.this.getLayoutParams().height;
                    dragging = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    int delta = Math.round(startY - event.getRawY());
                    dragging |= Math.abs(delta) > slop;
                    if (dragging) resize(startHeight + delta);
                }
                case MotionEvent.ACTION_UP -> {
                    int delta = Math.round(startY - event.getRawY());
                    int target = startHeight + delta;
                    if (!dragging && Math.abs(delta) <= slop) performClick();
                    else if (target < handleHeight + dp(getContext(), 52)) collapse();
                    else resize(startHeight == handleHeight ? Math.max(openHeight(), target) : target);
                }
                case MotionEvent.ACTION_CANCEL -> resize(startHeight);
                default -> { }
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }
}
