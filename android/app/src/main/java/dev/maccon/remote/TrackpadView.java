package dev.maccon.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

@android.annotation.SuppressLint("ViewConstructor") // Programmatic view.
final class TrackpadView extends View {
    interface Input {
        void send(String kind, int x, int y);
    }

    private final Input input;
    private final Runnable onContact;
    private final float density, slop;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int accent, edge;
    private float startX, startY, lastX, lastY, remainderX, remainderY;
    private float secondX, secondY;
    private boolean moving, two, dragging, ended;
    private int fingers;

    private final Runnable hold = new Runnable() {
        @Override public void run() {
            if (fingers != 1 || (moving && !dragging) || two || ended || !isEnabled()) return;
            if (!dragging) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            dragging = true;
            input.send("drag", 0, 0);
            invalidate();
            postDelayed(this, 450);
        }
    };

    TrackpadView(Context context, Runnable onContact, Input input) {
        super(context);
        this.input = input;
        this.onContact = onContact;
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop() * .65f;
        accent = context.getColor(R.color.accent);
        edge = context.getColor(R.color.edge);
        setContentDescription("트랙패드, 탭하여 왼쪽 클릭");
        setClickable(true);
        setFocusable(true);
        setClipToOutline(true);
    }

    @Override public boolean performClick() {
        if (!isEnabled()) return false;
        super.performClick();
        click("left");
        return true;
    }

    private void click(String kind) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        input.send(kind, 0, 0);
    }

    private void begin(float x, float y) {
        startX = lastX = x;
        startY = lastY = y;
        moving = false;
        remainderX = remainderY = 0;
    }

    private void motion(MotionEvent event) {
        float x = event.getX(), y = event.getY();
        if (two) {
            secondX = event.getX(1);
            secondY = event.getY(1);
            x = (x + secondX) / 2;
            y = (y + secondY) / 2;
        }
        if (!moving && !dragging && Math.hypot(x - startX, y - startY) < slop) return;
        if (!moving && !dragging) removeCallbacks(hold);
        moving = true;
        float dx = (x - lastX) / density, dy = (y - lastY) / density;
        lastX = x;
        lastY = y;
        float gain = two ? 2f : 1.35f + Math.min(3.2f, (float) Math.hypot(dx, dy) * .17f);
        remainderX += dx * gain;
        remainderY += dy * gain;
        int mx = Math.round(remainderX), my = Math.round(remainderY);
        remainderX -= mx;
        remainderY -= my;
        if (mx != 0 || my != 0) input.send(two ? "scroll" : dragging ? "drag" : "move", mx, my);
    }

    void cancelGesture() {
        removeCallbacks(hold);
        ended = true;
        fingers = 0;
        if (dragging) input.send("release", 0, 0);
        dragging = false;
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            onContact.run();
            getParent().requestDisallowInterceptTouchEvent(true);
            ended = two = false;
            fingers = 1;
            begin(event.getX(), event.getY());
            postDelayed(hold, ViewConfiguration.getLongPressTimeout());
        } else if (!ended) {
            boolean quick = event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout();
            switch (action) {
                case MotionEvent.ACTION_POINTER_DOWN:
                    removeCallbacks(hold);
                    if (event.getPointerCount() != 2 || dragging) {
                        cancelGesture();
                        break;
                    }
                    two = true;
                    fingers = 2;
                    secondX = event.getX(1);
                    secondY = event.getY(1);
                    begin((event.getX() + secondX) / 2, (event.getY() + secondY) / 2);
                    break;
                case MotionEvent.ACTION_MOVE:
                    motion(event);
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    motion(event);
                    if (!moving && quick) click("right");
                    cancelGesture();
                    break;
                case MotionEvent.ACTION_UP:
                    motion(event);
                    if (!moving && !dragging && quick) performClick();
                    cancelGesture();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    cancelGesture();
                    break;
            }
        }
        invalidate();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        cancelGesture();
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        paint.setColor(edge);
        float pitch = density * 20;
        for (float x = getWidth() / 2f % pitch; x < getWidth(); x += pitch) {
            for (float y = getHeight() / 2f % pitch; y < getHeight(); y += pitch) {
                canvas.drawCircle(x, y, density * .95f, paint);
            }
        }
        if (fingers == 0) return;
        if (two) {
            marker(canvas, 2 * lastX - secondX, 2 * lastY - secondY);
            marker(canvas, secondX, secondY);
        } else {
            marker(canvas, lastX, lastY);
        }
    }

    private void marker(Canvas canvas, float x, float y) {
        paint.setColor(accent);
        paint.setAlpha(48);
        canvas.drawCircle(x, y, density * 32, paint);
        paint.setAlpha(220);
        canvas.drawCircle(x, y, density * (dragging ? 15 : 9), paint);
    }
}
