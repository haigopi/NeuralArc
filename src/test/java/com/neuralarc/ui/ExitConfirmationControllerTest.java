package com.neuralarc.ui;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExitConfirmationControllerTest {

    @Test
    void marketClosedExitsWithoutPrompting() {
        AtomicInteger prompts = new AtomicInteger();
        ExitConfirmationController controller = new ExitConfirmationController(
                () -> false, () -> { prompts.incrementAndGet(); return false; });

        assertTrue(controller.confirmExit());
        assertEquals(0, prompts.get());
    }

    @Test
    void marketOpenExitsWhenUserConfirms() {
        AtomicInteger prompts = new AtomicInteger();
        ExitConfirmationController controller = new ExitConfirmationController(
                () -> true, () -> { prompts.incrementAndGet(); return true; });

        assertTrue(controller.confirmExit());
        assertEquals(1, prompts.get());
    }

    @Test
    void marketOpenStaysOpenWhenUserDeclines() {
        ExitConfirmationController controller = new ExitConfirmationController(() -> true, () -> false);

        assertFalse(controller.confirmExit());
    }

    @Test
    void unknownMarketStatePromptsToBeSafe() {
        AtomicInteger prompts = new AtomicInteger();
        ExitConfirmationController controller = new ExitConfirmationController(
                () -> { throw new IllegalStateException("settings unavailable"); },
                () -> { prompts.incrementAndGet(); return false; });

        assertFalse(controller.confirmExit());
        assertEquals(1, prompts.get());
    }

    @Test
    void installQuitHandlerRejectsNullAction() {
        ExitConfirmationController controller = new ExitConfirmationController(() -> false, () -> true);

        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> controller.installQuitHandler(null));
    }

    @Test
    void installQuitHandlerNeverThrowsOnAnyPlatform() {
        ExitConfirmationController controller = new ExitConfirmationController(() -> false, () -> true);

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> controller.installQuitHandler(() -> { }));
    }
}
