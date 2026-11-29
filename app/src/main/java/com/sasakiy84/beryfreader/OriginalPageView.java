package com.sasakiy84.beryfreader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

/** Displays a PDF page and the original bounds of the selected OCR line. */
final class OriginalPageView extends View {
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int markerFill;
    private final int markerStroke;
    private final RectF imageBounds = new RectF();
    private final RectF markerBounds = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector pan;
    private final String description;
    private Bitmap bitmap;
    private RectF focus;
    private float fit = 1;
    private float scale = 1;
    private float left;
    private float top;

    OriginalPageView(Context context) {
        this(context, "PDF ページ");
    }

    OriginalPageView(Context context, String description) {
        super(context);
        this.description = description;
        setBackgroundResource(R.color.beryf_original_backdrop);
        markerFill = context.getColor(R.color.beryf_target_fill);
        markerStroke = context.getColor(R.color.beryf_target_stroke);
        marker.setStrokeWidth(ReaderUi.dp(context, 2));
        setContentDescription(description);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoom(scale * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pan = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) {
                return true;
            }

            @Override public boolean onScroll(MotionEvent first, MotionEvent last, float dx, float dy) {
                if (!pinch.isInProgress()) {
                    left -= dx;
                    top -= dy;
                    constrain();
                    invalidate();
                }
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent event) {
                zoom(scale > fit * 1.5f ? fit : fit * 2.5f, event.getX(), event.getY());
                return true;
            }
        });
    }

    boolean hasPage() {
        return bitmap != null;
    }

    void setPage(Bitmap page, RectF highlight) {
        if (bitmap != null && bitmap != page) bitmap.recycle();
        bitmap = page;
        setHighlight(highlight);
    }

    void setHighlight(RectF highlight) {
        focus = highlight == null ? null : new RectF(highlight);
        setContentDescription(focus == null ? description : "選んだ本文の位置を示した PDF ページ");
        frame();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        if (bitmap == null || width <= 0 || height <= 0) return;
        if (oldWidth <= 0 || oldHeight <= 0) {
            frame();
            return;
        }
        float x = (oldWidth / 2f - left) / scale;
        float y = (oldHeight / 2f - top) / scale;
        fit = Math.min(width / (float) bitmap.getWidth(), height / (float) bitmap.getHeight());
        scale = Math.max(fit, Math.min(scale, maxScale()));
        left = width / 2f - x * scale;
        top = height / 2f - y * scale;
        constrain();
    }

    private void frame() {
        if (bitmap != null && getWidth() > 0 && getHeight() > 0) {
            fit = Math.min(getWidth() / (float) bitmap.getWidth(), getHeight() / (float) bitmap.getHeight());
            scale = focus == null ? fit : Math.min(maxScale(), getWidth() / (float) bitmap.getWidth());
            left = getWidth() / 2f - (focus == null ? 0.5f : focus.centerX()) * bitmap.getWidth() * scale;
            top = getHeight() / 2f - (focus == null ? 0.5f : focus.centerY()) * bitmap.getHeight() * scale;
            constrain();
        }
        invalidate();
    }

    private float maxScale() {
        return Math.max(fit * 6f, getWidth() * 2f / bitmap.getWidth());
    }

    private void zoom(float requested, float x, float y) {
        if (bitmap == null) return;
        float next = Math.max(fit, Math.min(requested, maxScale()));
        float factor = next / scale;
        left = x - (x - left) * factor;
        top = y - (y - top) * factor;
        scale = next;
        constrain();
        invalidate();
    }

    private void constrain() {
        if (bitmap == null) return;
        left = offset(left, getWidth(), bitmap.getWidth() * scale);
        top = offset(top, getHeight(), bitmap.getHeight() * scale);
    }

    private static float offset(float position, int viewport, float extent) {
        return extent <= viewport ? (viewport - extent) / 2f : Math.max(viewport - extent, Math.min(0, position));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) return;
        float width = bitmap.getWidth() * scale;
        float height = bitmap.getHeight() * scale;
        imageBounds.set(left, top, left + width, top + height);
        canvas.drawBitmap(bitmap, null, imageBounds, imagePaint);
        if (focus == null) return;
        markerBounds.set(left + focus.left * width, top + focus.top * height,
                left + focus.right * width, top + focus.bottom * height);
        marker.setColor(markerFill);
        marker.setStyle(Paint.Style.FILL);
        canvas.drawRect(markerBounds, marker);
        marker.setStyle(Paint.Style.STROKE);
        marker.setColor(markerStroke);
        canvas.drawRect(markerBounds, marker);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null) return super.onTouchEvent(event);
        pinch.onTouchEvent(event);
        pan.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
