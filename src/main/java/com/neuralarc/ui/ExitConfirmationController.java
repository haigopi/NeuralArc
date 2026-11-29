package com.neuralarc.ui;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.awt.Desktop;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Asks the operator to confirm closing the application while the market is still open.
 * Closing when the market is closed never prompts.
 */
final class ExitConfirmationController {
    static final String TITLE = "Exit NeuralArc";
    static final String MESSAGE =
            "The market is still open. Closing NeuralArc stops strategy monitoring and order reconciliation.\n\n"
                    + "Are you sure you want to exit?";

    private final BooleanSupplier marketOpen;
    private final BooleanSupplier confirmPrompt;

    ExitConfirmationController(Component parent, BooleanSupplier marketOpen) {
        this(marketOpen, () -> JOptionPane.showConfirmDialog(
                parent,
                MESSAGE,
                TITLE,
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION);
    }

    ExitConfirmationController(BooleanSupplier marketOpen, BooleanSupplier confirmPrompt) {
        this.marketOpen = Objects.requireNonNull(marketOpen, "marketOpen");
        this.confirmPrompt = Objects.requireNonNull(confirmPrompt, "confirmPrompt");
    }

    /** Returns true when the application may close. */
    boolean confirmExit() {
        boolean open;
        try {
            open = marketOpen.getAsBoolean();
        } catch (RuntimeException ex) {
            // Unknown market state: be safe and ask.
            open = true;
        }
        return !open || confirmPrompt.getAsBoolean();
    }

    /**
     * Routes OS-level quit requests (Cmd+Q, Dock > Quit on macOS) through the same confirmation.
     * Returns false when the platform has no quit handler support.
     */
    boolean installQuitHandler(Runnable exitApplication) {
        Objects.requireNonNull(exitApplication, "exitApplication");
        try {
            if (!Desktop.isDesktopSupported()
                    || !Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
                return false;
            }
            Desktop.getDesktop().setQuitHandler((event, response) -> {
                if (confirmExit()) {
                    exitApplication.run();
                } else {
                    response.cancelQuit();
                }
            });
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
