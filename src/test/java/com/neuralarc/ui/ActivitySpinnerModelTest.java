package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ActivitySpinnerModelTest {
    @Test
    void anIdleSpinnerNeverRepaints() {
        ActivitySpinnerModel model = new ActivitySpinnerModel();

        for (long t = 0; t < 1_000; t += 100) {
            assertFalse(model.tick(false, t), "paused when nothing is happening");
        }
        assertFalse(model.spinning());
    }

    @Test
    void aBusyTickTurnsTheSpinner() {
        ActivitySpinnerModel model = new ActivitySpinnerModel();

        assertTrue(model.tick(true, 0));
        assertTrue(model.spinning());
        assertEquals(ActivitySpinnerModel.STEP_DEGREES, model.angleDegrees());
        model.tick(true, 100);
        assertEquals(2 * ActivitySpinnerModel.STEP_DEGREES, model.angleDegrees());
    }

    @Test
    void aVeryShortCallStillShowsForTheHoldPeriod() {
        ActivitySpinnerModel model = new ActivitySpinnerModel();
        model.tick(true, 0);

        assertTrue(model.tick(false, ActivitySpinnerModel.HOLD_MILLIS - 10), "still turning just after the call ended");
        assertTrue(model.spinning());
    }

    @Test
    void itRestsOnceTheHoldHasPassedAndRepaintsOnlyThatOnce() {
        ActivitySpinnerModel model = new ActivitySpinnerModel();
        model.tick(true, 0);

        assertTrue(model.tick(false, ActivitySpinnerModel.HOLD_MILLIS + 1), "one repaint to draw the resting ring");
        assertFalse(model.spinning());
        assertFalse(model.tick(false, ActivitySpinnerModel.HOLD_MILLIS + 200));
    }

    @Test
    void wrapsTheAngleAfterAFullTurn() {
        ActivitySpinnerModel model = new ActivitySpinnerModel();
        for (int i = 0; i < 360 / ActivitySpinnerModel.STEP_DEGREES; i++) {
            model.tick(true, i);
        }

        assertEquals(0, model.angleDegrees());
    }
}
