package com.sasakiy84.beryfreader;

import static com.sasakiy84.beryfreader.ReaderUi.*;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

// The reader constructs this view with its page-loading callback.
@SuppressLint("ViewConstructor")
final class PdfDrawer extends LinearLayout {
    private final int handleHeight;
    private final int closeThreshold;
    private final Runnable load;
    private final DrawerHandle handle;
    private final FrameLayout viewport;
    private final OriginalPageView page;
    private final ProgressBar progress;
    private final TextView error;
    private ValueAnimator closing;
    private boolean requested;
    private boolean expanded;

    PdfDrawer(Context context, Runnable load) {
        super(context);
        this.load = load;
        setOrientation(VERTICAL);
        setBackground(surface(context, SURFACE, STROKE));
        handleHeight = dp(context, 48);
        closeThreshold = handleHeight + dp(context, 52);
        handle = new DrawerHandle(context);
        View grip = new View(context);
        grip.setBackgroundResource(MUTED);
        handle.addView(grip, new FrameLayout.LayoutParams(dp(context, 40), dp(context, 4), Gravity.CENTER));
        addView(handle, new LinearLayout.LayoutParams(-1, handleHeight));

        viewport = new FrameLayout(context);
        page = new OriginalPageView(context);
        page.setBackgroundResource(R.color.beryf_original_backdrop);
        viewport.addView(page, new FrameLayout.LayoutParams(-1, -1));
        progress = new ProgressBar(context);
        progress.setContentDescription("PDF ページを読み込み中");
        viewport.addView(progress, new FrameLayout.LayoutParams(dp(context, 32), dp(context, 32), Gravity.CENTER));
        error = text(context, "PDF ページを表示できませんでした。", 14, MUTED);
        error.setGravity(Gravity.CENTER);
        error.setVisibility(GONE);
        viewport.addView(error, new FrameLayout.LayoutParams(-1, -1));
        viewport.setVisibility(GONE);
        addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        setLayoutParams(new LinearLayout.LayoutParams(-1, handleHeight));
        handle.setContentDescription("PDF パネルを開く");
    }

    boolean isExpanded() { return expanded; }

    void expand() {
        if (expanded && closing == null) return;
        cancelClose();
        resize(openHeight());
    }

    void collapse() {
        if (!expanded || closing != null) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            resize(handleHeight);
            return;
        }
        ValueAnimator animation = ValueAnimator.ofInt(getLayoutParams().height, handleHeight);
        closing = animation;
        animation.setDuration(180);
        animation.setInterpolator(new DecelerateInterpolator());
        animation.addUpdateListener(value -> resize((int) value.getAnimatedValue()));
        animation.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator ended) {
                if (closing == ended) closing = null;
            }
        });
        animation.start();
    }

    void resetPage() {
        requested = false;
        page.setPage(null, null);
        error.setVisibility(GONE);
        progress.setVisibility(VISIBLE);
        loadIfVisible();
    }

    void setPage(Bitmap bitmap, RectF highlight) {
        progress.setVisibility(GONE);
        error.setVisibility(bitmap == null ? VISIBLE : GONE);
        page.setPage(bitmap, highlight);
    }

    void setHighlight(RectF highlight) {
        if (page.hasPage()) page.setHighlight(highlight);
    }

    void dispose() {
        cancelClose();
        page.setPage(null, null);
    }

    private void cancelClose() {
        ValueAnimator animation = closing;
        if (animation == null) return;
        closing = null;
        animation.cancel();
    }

    private int openHeight() {
        return Math.max(handleHeight + dp(getContext(), 96), Math.round(((View) getParent()).getHeight() * 0.46f));
    }

    private void resize(int height) {
        int max = Math.max(handleHeight, Math.round(((View) getParent()).getHeight() * 0.87f));
        var layout = getLayoutParams();
        int target = Math.max(handleHeight, Math.min(max, height));
        if (layout.height != target) {
            layout.height = target;
            setLayoutParams(layout);
        }
        if (expanded != (target > handleHeight)) {
            expanded = target > handleHeight;
            viewport.setVisibility(expanded ? VISIBLE : GONE);
            handle.setContentDescription(expanded ? "PDF パネルを閉じる" : "PDF パネルを開く");
        }
        loadIfVisible();
    }

    private void loadIfVisible() {
        if (expanded && closing == null && !requested) {
            requested = true;
            load.run();
        }
    }

    private final class DrawerHandle extends FrameLayout {
        private final int slop;
        private float startY;
        private int startHeight;
        private boolean dragging;
        private boolean snapped;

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
                    cancelClose();
                    startY = event.getRawY();
                    startHeight = PdfDrawer.this.getLayoutParams().height;
                    dragging = false;
                    snapped = false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (snapped) return true;
                    int delta = Math.round(startY - event.getRawY());
                    dragging |= Math.abs(delta) > slop;
                    if (dragging) {
                        int target = startHeight + delta;
                        if (target <= closeThreshold && target < PdfDrawer.this.getLayoutParams().height && expanded) {
                            snapped = true;
                            collapse();
                        } else {
                            resize(target);
                        }
                    }
                }
                case MotionEvent.ACTION_UP -> {
                    if (snapped) return true;
                    int delta = Math.round(startY - event.getRawY());
                    int target = startHeight + delta;
                    if (!dragging && Math.abs(delta) <= slop) performClick();
                    else if (target <= closeThreshold) collapse();
                    else resize(startHeight == handleHeight ? Math.max(openHeight(), target) : target);
                }
                case MotionEvent.ACTION_CANCEL -> {
                    if (!snapped) resize(startHeight);
                }
                default -> { }
            }
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }
}
