package com.shan.btkeyboard;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * ScrollBarHelper v6 - smooth "pull to scroll" bar with FINE-GRAINED scrolling.
 *
 *  - Pull the thumb a LITTLE   -> very slow, smooth creep
 *  - Pull the thumb to the END -> very fast scrolling
 *  - Speed grows exponentially with distance, so EVERY point between the
 *    slowest and the fastest has a clearly different speed.
 *  - Scrolling continues while you hold the thumb; release = springs back.
 *
 * Scroll amounts are sent in "units": 120 units = 1 mouse-wheel click.
 * (The PC server turns units into fractional wheel scrolling.)
 */
public class ScrollBarHelper {

    public interface ScrollListener {
        void onScrollUp(int amount);
        void onScrollDown(int amount);

        /**
         * Fine-grained scroll. unitsDown > 0 scrolls down, < 0 scrolls up.
         * 120 units = 1 wheel click. Override this in MainActivity to send
         * "SCROLL_UNITS:<unitsDown>". Fallback below keeps old code working.
         */
        default void onScrollUnits(int unitsDown) {
            int clicks = Math.round(Math.abs(unitsDown) / 120f);
            if (clicks <= 0) return;
            if (unitsDown > 0) onScrollDown(clicks); else onScrollUp(clicks);
        }
    }

    // ---------------- TUNING (joystick bar) ----------------
    // Tiny area around the centre where nothing happens (0.04 = 4% of travel)
    private static final float DEAD_ZONE = 0.04f;
    // Slowest speed (units/sec). 30 units/sec ~ 1 line per second.
    private static final float MIN_UNITS_PER_SEC = 30f;
    // Fastest speed (units/sec). 9600 = 80 wheel clicks per second.
    private static final float MAX_UNITS_PER_SEC = 9600f;
    // 1 = even exponential growth. >1 stays slower longer, <1 speeds up earlier.
    private static final float RATE_CURVE_POWER = 1.0f;
    // Smooths sudden speed changes (0.1 = very smooth/laggy, 1 = no smoothing)
    private static final float RATE_SMOOTHING = 0.2f;

    private static final boolean THUMB_DOWN_SCROLLS_DOWN = true;
    private static final long TICK_MS = 16;
    private static final int MAX_UNITS_PER_TICK = 600;
    private static final long SPRING_BACK_MS = 160;
    private static final long ARROW_REPEAT_DELAY_MS = 350;
    private static final long ARROW_REPEAT_INTERVAL_MS = 110;

    // ---------------- TUNING (used by 2-finger trackpad scroll) ----------------
    private static final float SLOW_GAIN = 0.7f;
    private static final float MAX_GAIN = 4.5f;
    private static final float GAIN_START_DP_PER_SEC = 120f;
    private static final float GAIN_FULL_DP_PER_SEC = 2200f;
    private static final float GAIN_CURVE_POWER = 1.4f;
    // -------------------------------------------------------------------------

    private final View track;
    private final View thumb;
    private final ScrollListener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private boolean dragging = false;
    private float trackCenterY;
    private float maxOffset = 1f;
    private float grabAnchor = 0f;
    private float currentNorm = 0f;   // -1 (top end) .. +1 (bottom end)
    private float smoothNorm = 0f;    // eased version of currentNorm used for speed

    private float pendingUnits = 0f;
    private int lastDirection = 0;
    private long lastTickTime;
    private Runnable tickRunnable;

    private Runnable upRepeat;
    private Runnable downRepeat;

    public ScrollBarHelper(View track, View thumb, View upArrow, View downArrow, ScrollListener listener) {
        this.track = track;
        this.thumb = thumb;
        this.listener = listener;

        View.OnTouchListener dragListener = this::onDragTouch;
        track.setOnTouchListener(dragListener);
        thumb.setOnTouchListener(dragListener);
        setupArrow(upArrow, true);
        setupArrow(downArrow, false);
    }

    /** Speed -> gain curve, used by the 2-finger trackpad scroll in MainActivity. */
    public static float gainFor(float speedPxPerSec, float density) {
        float v = speedPxPerSec / density; // dp/sec
        if (v <= GAIN_START_DP_PER_SEC) return SLOW_GAIN;
        float f = Math.min(1f, (v - GAIN_START_DP_PER_SEC) / (GAIN_FULL_DP_PER_SEC - GAIN_START_DP_PER_SEC));
        f = (float) Math.pow(f, GAIN_CURVE_POWER);
        return SLOW_GAIN + (MAX_GAIN - SLOW_GAIN) * f;
    }

    private boolean onDragTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                dragging = true;
                thumb.animate().cancel();

                int[] loc = new int[2];
                track.getLocationOnScreen(loc);
                trackCenterY = loc[1] + track.getHeight() / 2f;
                maxOffset = Math.max(1f, (track.getHeight() - thumb.getHeight()) / 2f);

                grabAnchor = (v == thumb)
                        ? e.getRawY() - (trackCenterY + thumb.getTranslationY())
                        : 0f;

                if (v.getParent() != null) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                updateOffset(e.getRawY());
                startTicker();
                return true;
            }

            case MotionEvent.ACTION_MOVE:
                if (dragging) updateOffset(e.getRawY());
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) return true;
                dragging = false;
                stopTicker();
                currentNorm = 0f;
                springBack();
                return true;
        }
        return false;
    }

    private void updateOffset(float rawY) {
        float offset = clamp(rawY - grabAnchor - trackCenterY, -maxOffset, maxOffset);
        thumb.setTranslationY(offset);
        currentNorm = offset / maxOffset;
    }

    // ---------- continuous scrolling while the thumb is held away from centre ----------

    private void startTicker() {
        stopTicker();
        pendingUnits = 0f;
        lastDirection = 0;
        smoothNorm = 0f;
        lastTickTime = SystemClock.uptimeMillis();

        tickRunnable = new Runnable() {
            @Override
            public void run() {
                if (!dragging) return;

                long now = SystemClock.uptimeMillis();
                float dt = Math.min(0.05f, (now - lastTickTime) / 1000f);
                lastTickTime = now;

                // Ease towards the finger position so speed never jumps suddenly
                smoothNorm += (currentNorm - smoothNorm) * RATE_SMOOTHING;

                float mag = Math.abs(smoothNorm);
                if (mag > DEAD_ZONE) {
                    float f = (mag - DEAD_ZONE) / (1f - DEAD_ZONE);
                    f = (float) Math.pow(f, RATE_CURVE_POWER);

                    // Exponential mapping: equal extra pull = equal speed MULTIPLIER,
                    // so the whole range from slow creep to max speed is usable.
                    float rate = MIN_UNITS_PER_SEC
                            * (float) Math.pow(MAX_UNITS_PER_SEC / MIN_UNITS_PER_SEC, f);

                    int direction = smoothNorm > 0 ? 1 : -1;
                    if (direction != lastDirection) {   // changed side -> start fresh
                        pendingUnits = 0f;
                        lastDirection = direction;
                    }

                    pendingUnits += rate * dt;
                    int units = (int) pendingUnits;
                    if (units > 0) {
                        units = Math.min(units, MAX_UNITS_PER_TICK);
                        pendingUnits -= units;
                        boolean scrollDown = ((direction > 0) == THUMB_DOWN_SCROLLS_DOWN);
                        listener.onScrollUnits(scrollDown ? units : -units);
                    }
                } else {
                    pendingUnits = 0f;
                    lastDirection = 0;
                }
                handler.postDelayed(this, TICK_MS);
            }
        };
        handler.postDelayed(tickRunnable, TICK_MS);
    }

    private void stopTicker() {
        if (tickRunnable != null) {
            handler.removeCallbacks(tickRunnable);
            tickRunnable = null;
        }
    }

    // ---------- arrows (tap = 1 click, hold = repeat) ----------

    private void setupArrow(View arrow, final boolean up) {
        if (arrow == null) return;
        arrow.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    fire(up);
                    Runnable repeat = new Runnable() {
                        @Override
                        public void run() {
                            fire(up);
                            handler.postDelayed(this, ARROW_REPEAT_INTERVAL_MS);
                        }
                    };
                    if (up) upRepeat = repeat; else downRepeat = repeat;
                    handler.postDelayed(repeat, ARROW_REPEAT_DELAY_MS);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    clearArrowRepeat(up);
                    return true;
            }
            return false;
        });
    }

    private void fire(boolean up) {
        if (up) listener.onScrollUp(1);
        else listener.onScrollDown(1);
    }

    private void clearArrowRepeat(boolean up) {
        Runnable r = up ? upRepeat : downRepeat;
        if (r != null) handler.removeCallbacks(r);
        if (up) upRepeat = null; else downRepeat = null;
    }

    private void springBack() {
        thumb.animate()
                .translationY(0f)
                .setDuration(SPRING_BACK_MS)
                .setInterpolator(new DecelerateInterpolator(1.5f))
                .start();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    public void stop() {
        dragging = false;
        currentNorm = 0f;
        smoothNorm = 0f;
        stopTicker();
        clearArrowRepeat(true);
        clearArrowRepeat(false);
        thumb.animate().cancel();
        thumb.setTranslationY(0f);
    }
}