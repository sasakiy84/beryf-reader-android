package com.sasakiy84.beryfreader;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.ScrollView;

import java.util.function.IntConsumer;

// The reader constructs this view with its page-turn callback.
@SuppressLint("ViewConstructor")
final class PageScrollView extends ScrollView {
    private final int touchSlop;
    private final int pageDistance;
    private final IntConsumer turnPage;
    private float startX;
    private float startY;
    private boolean canTurn;
    private boolean turning;

    PageScrollView(Context context, IntConsumer turnPage) {
        super(context);
        this.turnPage = turnPage;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        pageDistance = ReaderUi.dp(context, 56);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            startX = event.getX();
            startY = event.getY();
            canTurn = true;
            turning = false;
        } else if (startsTurn(event)) {
            return true;
        }
        return super.onInterceptTouchEvent(event);
    }

    private boolean startsTurn(MotionEvent event) {
        if (event.getPointerCount() > 1 || event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout()) {
            canTurn = false;
        }
        if (!canTurn || event.getActionMasked() != MotionEvent.ACTION_MOVE) return false;
        float horizontal = Math.abs(event.getX() - startX);
        float vertical = Math.abs(event.getY() - startY);
        if (horizontal > touchSlop * 2 && horizontal > vertical * 1.5f) {
            turning = true;
            return true;
        }
        if (vertical > touchSlop) canTurn = false;
        return false;
    }

    // This view handles horizontal swipes. The page picker also works without gestures.
    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!turning && !startsTurn(event)) return super.onTouchEvent(event);
        if (event.getPointerCount() > 1) canTurn = false;
        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            turning = false;
            float distance = event.getX() - startX;
            if (canTurn && event.getActionMasked() == MotionEvent.ACTION_UP && Math.abs(distance) >= pageDistance) {
                turnPage.accept(distance < 0 ? 1 : -1);
            }
        }
        return true;
    }
}
