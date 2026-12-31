package com.neuralarc.ui;

import com.neuralarc.api.AlpacaOrderData;
import org.json.JSONException;
import org.json.JSONObject;

import javax.swing.JOptionPane;
import javax.swing.SwingWorker;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Runs "Close Fractional Positions": read the account, show the figures, close what was ticked. */
final class FractionalPositionCloser {
    private FractionalPositionCloser() {
    }

    record Outcome(List<String> sent, List<String> refused) {
        String message() {
            StringBuilder text = new StringBuilder();
            if (!sent.isEmpty()) {
                text.append("Close orders accepted for: ").append(String.join(", ", sent)).append('.');
            }
            if (!refused.isEmpty()) {
                text.append(text.isEmpty() ? "" : "\n\n").append("Not closed:\n").append(String.join("\n", refused));
            }
            return text.toString();
        }
    }

    /**
     * Both broker calls run off the EDT.
     *
     * @param positions reads the account's fractions; throws when the broker cannot be read
     * @param close sends one symbol's close order
     * @param afterClose runs on the EDT once any order was accepted
     */
    static void run(Component parent, String modeLabel, Supplier<List<FractionalPositions.Row>> positions,
                    Function<String, AlpacaOrderData> close, Consumer<String> log, Runnable afterClose) {
        background(parent, log, positions, rows -> {
            if (rows.isEmpty()) {
                show(parent, "The broker holds no position smaller than one share in this account.");
                return;
            }
            List<FractionalPositions.Row> chosen = FractionalPositionsDialog.show(parent, rows, modeLabel);
            if (chosen.isEmpty()) {
                return;
            }
            log.accept("[Fractions] " + FractionalPositions.summary(chosen));
            background(parent, log, () -> close(chosen, close, log), outcome -> {
                if (!outcome.sent().isEmpty()) {
                    afterClose.run();
                }
                show(parent, outcome.message());
            });
        });
    }

    static Outcome close(List<FractionalPositions.Row> rows, Function<String, AlpacaOrderData> close,
                         Consumer<String> log) {
        List<String> sent = new ArrayList<>();
        List<String> refused = new ArrayList<>();
        for (FractionalPositions.Row row : rows) {
            AlpacaOrderData order = close.apply(row.symbol());
            if (order.orderId() == null || order.orderId().isBlank()) {
                refused.add(row.symbol() + ": " + reason(order.rawJson()));
                log.accept("[Fractions] " + row.symbol() + " was not closed: " + reason(order.rawJson()));
            } else {
                sent.add(row.symbol());
                log.accept("[Fractions] " + row.symbol() + " close order accepted (" + row.quantity().toPlainString()
                        + " shares, status " + order.status() + ").");
            }
        }
        return new Outcome(sent, refused);
    }

    private static String reason(String rawJson) {
        try {
            String message = new JSONObject(rawJson).optString("message", "").trim();
            return message.isEmpty() ? "the broker refused the order" : message;
        } catch (JSONException | NullPointerException ex) {
            return "the broker refused the order";
        }
    }

    private static <T> void background(Component parent, Consumer<String> log, Supplier<T> work, Consumer<T> done) {
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() {
                return work.get();
            }

            @Override
            protected void done() {
                try {
                    done.accept(get());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException ex) {
                    log.accept("[Fractions] Failed: " + ex.getCause().getMessage());
                    show(parent, "Could not reach the broker: " + ex.getCause().getMessage());
                }
            }
        }.execute();
    }

    private static void show(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, message, FractionalPositionsDialog.TITLE, JOptionPane.INFORMATION_MESSAGE);
    }
}
