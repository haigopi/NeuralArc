package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LossHarvestPromptTriggerTest {
    private final AtomicReference<LocalDate> day = new AtomicReference<>(LocalDate.of(2026, 12, 28));
    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final AtomicReference<LocalDate> lastPrompted = new AtomicReference<>();
    private final AtomicInteger shown = new AtomicInteger();
    private boolean hasSomething = true;

    private LossHarvestPromptTrigger trigger() {
        return new LossHarvestPromptTrigger(
                new LossHarvestWindow(lastPrompted::get, lastPrompted::set),
                day::get, clock::get,
                () -> {
                    shown.incrementAndGet();
                    return hasSomething;
                });
    }

    @Test
    void firstMouseMovementInTheWindowShowsThePromptOnceForTheDay() {
        LossHarvestPromptTrigger trigger = trigger();

        trigger.onMouseMoved();
        clock.addAndGet(LossHarvestPromptTrigger.CHECK_INTERVAL_MILLIS + 1);
        trigger.onMouseMoved();

        assertEquals(1, shown.get());
        assertEquals(day.get(), lastPrompted.get());
    }

    @Test
    void doesNothingOutsideTheLastWeekOfDecember() {
        day.set(LocalDate.of(2026, 12, 20));

        trigger().onMouseMoved();

        assertEquals(0, shown.get());
        assertNull(lastPrompted.get());
    }

    @Test
    void checksAtMostOnceEveryIntervalWhenThereIsNothingToHarvest() {
        hasSomething = false;
        LossHarvestPromptTrigger trigger = trigger();

        for (int i = 0; i < 50; i++) {
            trigger.onMouseMoved();
        }
        assertEquals(1, shown.get(), "mouse motion fires constantly; the plan is only worked out once per interval");
        assertNull(lastPrompted.get(), "nothing was shown, so the day is not used up");

        clock.addAndGet(LossHarvestPromptTrigger.CHECK_INTERVAL_MILLIS);
        hasSomething = true;
        trigger.onMouseMoved();

        assertEquals(2, shown.get());
        assertEquals(day.get(), lastPrompted.get());
    }

    @Test
    void nextDayPromptsAgain() {
        LossHarvestPromptTrigger trigger = trigger();
        trigger.onMouseMoved();
        day.set(day.get().plusDays(1));
        clock.addAndGet(LossHarvestPromptTrigger.CHECK_INTERVAL_MILLIS + 1);

        trigger.onMouseMoved();

        assertEquals(2, shown.get());
    }

    @Test
    void movementWhileThePromptIsOpenDoesNotOpenAnother() {
        AtomicReference<LossHarvestPromptTrigger> self = new AtomicReference<>();
        LossHarvestPromptTrigger trigger = new LossHarvestPromptTrigger(
                new LossHarvestWindow(lastPrompted::get, lastPrompted::set),
                day::get, clock::get,
                () -> {
                    shown.incrementAndGet();
                    clock.addAndGet(LossHarvestPromptTrigger.CHECK_INTERVAL_MILLIS + 1);
                    self.get().onMouseMoved(); // the modal dialog's event loop keeps delivering motion
                    return true;
                });
        self.set(trigger);

        trigger.onMouseMoved();

        assertEquals(1, shown.get());
    }

    @Test
    void promptOpensAfterTheMouseEventAndFurtherMotionWaitsForIt() {
        List<Runnable> queued = new ArrayList<>();
        LossHarvestPromptTrigger trigger = new LossHarvestPromptTrigger(
                new LossHarvestWindow(lastPrompted::get, lastPrompted::set),
                day::get, clock::get, queued::add,
                () -> {
                    shown.incrementAndGet();
                    return true;
                });

        trigger.onMouseMoved();
        assertEquals(0, shown.get(), "nothing opens inside the mouse-motion listener itself");
        assertEquals(1, queued.size());

        clock.addAndGet(LossHarvestPromptTrigger.CHECK_INTERVAL_MILLIS + 1);
        trigger.onMouseMoved();
        assertEquals(1, queued.size(), "a prompt already queued is not queued twice");

        queued.get(0).run();
        assertEquals(1, shown.get());
        assertEquals(day.get(), lastPrompted.get());
    }
}
