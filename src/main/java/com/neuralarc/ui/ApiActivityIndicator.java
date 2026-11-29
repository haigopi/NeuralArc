package com.neuralarc.ui;

import com.neuralarc.api.ApiActivity;

import javax.swing.JPanel;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;

/**
 * Footer spinner that turns while broker / market-data calls are in progress and rests when idle,
 * so the operator can tell the app is working rather than frozen.
 */
final class ApiActivityIndicator extends JPanel {
    private static final int SIZE = 16;
    private static final int FRAME_MILLIS = 90;
    private static final Color ACTIVE_COLOR = new Color(108, 201, 168);
    private static final Color IDLE_COLOR = new Color(90, 96, 110);

    private final ActivitySpinnerModel model = new ActivitySpinnerModel();
    private final Timer timer;

    ApiActivityIndicator() {
        setPreferredSize(new Dimension(24, 20));
        setMinimumSize(new Dimension(24, 20));
        setOpaque(false);
        getAccessibleContext().setAccessibleName("Broker activity");
        setToolTipText("Broker calls: idle");
        timer = new Timer(FRAME_MILLIS, ignored -> onTick());
        timer.start();
    }

    private void onTick() {
        if (model.tick(ApiActivity.isBusy(), System.currentTimeMillis())) {
            setToolTipText(model.spinning() ? tooltipForBusy() : "Broker calls: idle");
            repaint();
        }
    }

    private static String tooltipForBusy() {
        int waiting = ApiActivity.throttled();
        String base = "Broker calls in progress: " + ApiActivity.inFlight();
        return waiting > 0 ? base + " (" + waiting + " paced to stay under Alpaca's rate limit)" : base;
    }

    void shutdown() {
        timer.stop();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            double x = (getWidth() - SIZE) / 2.0 + 2;
            double y = (getHeight() - SIZE) / 2.0 + 2;
            double d = SIZE - 4;
            if (model.spinning()) {
                g.setColor(new Color(ACTIVE_COLOR.getRed(), ACTIVE_COLOR.getGreen(), ACTIVE_COLOR.getBlue(), 60));
                g.draw(new Ellipse2D.Double(x, y, d, d));
                g.setColor(ACTIVE_COLOR);
                g.draw(new Arc2D.Double(x, y, d, d, -model.angleDegrees(), 100, Arc2D.OPEN));
            } else {
                g.setColor(IDLE_COLOR);
                g.draw(new Ellipse2D.Double(x, y, d, d));
            }
        } finally {
            g.dispose();
        }
    }
}
