package com.neuralarc.ui;

/**
 * Animation state for the footer's API-activity spinner, kept free of Swing so it can be tested.
 *
 * <p>The spinner turns while broker calls are running and rests when they are not. A call that
 * finishes in a few milliseconds would otherwise flash too briefly to see, so the spinner keeps
 * turning for {@link #HOLD_MILLIS} after the last busy moment.
 */
final class ActivitySpinnerModel {
    static final long HOLD_MILLIS = 400L;
    static final int STEP_DEGREES = 30;

    private long lastBusyAtMillis = Long.MIN_VALUE;
    private int angleDegrees;
    private boolean spinning;

    /** Advances one animation frame. @return true when the component needs repainting */
    boolean tick(boolean busyNow, long nowMillis) {
        if (busyNow) {
            lastBusyAtMillis = nowMillis;
        }
        boolean shouldSpin = lastBusyAtMillis != Long.MIN_VALUE && nowMillis - lastBusyAtMillis <= HOLD_MILLIS;
        if (shouldSpin) {
            angleDegrees = (angleDegrees + STEP_DEGREES) % 360;
            spinning = true;
            return true;
        }
        if (spinning) {
            spinning = false;
            return true;
        }
        return false;
    }

    boolean spinning() {
        return spinning;
    }

    int angleDegrees() {
        return angleDegrees;
    }
}
