package com.neuralarc.ui;

import java.awt.AWTEvent;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.time.LocalDate;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Pops the loss-harvest prompt up when the operator moves the mouse during the year-end window.
 *
 * <p>Mouse motion is the signal that someone is at the screen, so the prompt waits for it instead of
 * appearing over an unattended console. Motion events arrive constantly, so the check is cheap first
 * (a date test), and the real work, working out the plan, runs at most once per
 * {@link #CHECK_INTERVAL_MILLIS}. The prompt is recorded as shown only when it actually appeared, so
 * a day with nothing to harvest yet can still prompt later, but a dismissed prompt stays quiet for
 * the rest of the day.
 *
 * <p>The prompt is a modal dialog, so it is opened through {@code dispatcher} (the EDT queue in the
 * app) rather than from inside the mouse-motion listener: the event that triggered it finishes
 * first, and the dialog's own event loop never runs nested inside an AWT event listener.
 */
final class LossHarvestPromptTrigger {
    static final long CHECK_INTERVAL_MILLIS = 10 * 60_000L;

    /** Shows the prompt if there is something to harvest; true when it was shown. */
    interface Prompt {
        boolean show();
    }

    private final LossHarvestWindow window;
    private final Supplier<LocalDate> today;
    private final LongSupplier clockMillis;
    private final Executor dispatcher;
    private final Prompt prompt;
    private long lastCheckMillis = Long.MIN_VALUE;
    private boolean busy;

    /** Runs the prompt inline, on the caller's thread. */
    LossHarvestPromptTrigger(LossHarvestWindow window, Supplier<LocalDate> today, LongSupplier clockMillis, Prompt prompt) {
        this(window, today, clockMillis, Runnable::run, prompt);
    }

    LossHarvestPromptTrigger(
            LossHarvestWindow window,
            Supplier<LocalDate> today,
            LongSupplier clockMillis,
            Executor dispatcher,
            Prompt prompt
    ) {
        this.window = window;
        this.today = today;
        this.clockMillis = clockMillis;
        this.dispatcher = dispatcher;
        this.prompt = prompt;
    }

    /** Listens for mouse movement anywhere in the application. Call once, on the EDT. */
    void install() {
        AWTEventListener listener = event -> onMouseMoved();
        Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.MOUSE_MOTION_EVENT_MASK);
    }

    void onMouseMoved() {
        if (busy) {
            return;
        }
        LocalDate day = today.get();
        if (!window.isDue(day)) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (lastCheckMillis != Long.MIN_VALUE && now - lastCheckMillis < CHECK_INTERVAL_MILLIS) {
            return;
        }
        lastCheckMillis = now;
        busy = true;
        // Motion arriving before the queued prompt runs is ignored: busy stays set until it is done.
        dispatcher.execute(() -> {
            try {
                if (prompt.show()) {
                    window.markPrompted(day);
                }
            } finally {
                busy = false;
            }
        });
    }
}
