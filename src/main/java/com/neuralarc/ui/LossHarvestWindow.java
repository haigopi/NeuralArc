package com.neuralarc.ui;

import java.time.LocalDate;
import java.time.Month;
import java.util.prefs.Preferences;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * When the year-end loss-harvest prompt may appear: the last week of December (25th to 31st), and at
 * most once per calendar day, so a dismissed prompt does not nag on every mouse movement.
 */
final class LossHarvestWindow {
    static final int FIRST_DAY = 25;

    private final Supplier<LocalDate> lastPrompted;
    private final Consumer<LocalDate> recordPrompted;

    LossHarvestWindow(Supplier<LocalDate> lastPrompted, Consumer<LocalDate> recordPrompted) {
        this.lastPrompted = lastPrompted;
        this.recordPrompted = recordPrompted;
    }

    private static final String PREFERENCE_KEY = "lossHarvestLastPrompted";

    /** The window remembering, across restarts, the last day the prompt was shown. */
    static LossHarvestWindow persistent() {
        Preferences preferences = Preferences.userRoot().node("com/neuralarc");
        return new LossHarvestWindow(
                () -> {
                    try {
                        String stored = preferences.get(PREFERENCE_KEY, "");
                        return stored.isBlank() ? null : LocalDate.parse(stored);
                    } catch (RuntimeException ex) {
                        return null;
                    }
                },
                day -> {
                    try {
                        preferences.put(PREFERENCE_KEY, day.toString());
                    } catch (RuntimeException ex) {
                        // Not remembered: the prompt may show again after a restart, which is harmless.
                    }
                });
    }

    static boolean isOpen(LocalDate day) {
        return day != null && day.getMonth() == Month.DECEMBER && day.getDayOfMonth() >= FIRST_DAY;
    }

    /** True when the prompt is due on {@code day}: inside the window and not already shown that day. */
    boolean isDue(LocalDate day) {
        return isOpen(day) && !day.equals(lastPrompted.get());
    }

    /** Records that the prompt was shown on {@code day}. */
    void markPrompted(LocalDate day) {
        recordPrompted.accept(day);
    }
}
