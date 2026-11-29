package com.neuralarc.ui;

import com.neuralarc.service.GitHubReleaseUpdateService;
import com.neuralarc.service.UpdateDownloader;
import com.neuralarc.util.FontLoader;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingWorker;
import javax.swing.border.EmptyBorder;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Font;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Downloads the update installer inside the app, with progress and a completeness check, instead of
 * handing the link to the browser and hoping it downloaded something.
 */
final class UpdateDownloadFlow {
    private UpdateDownloadFlow() {
    }

    /** The folder installers go to: the operator's Downloads folder, or home when there is none. */
    static Path downloadDirectory() {
        Path home = Path.of(System.getProperty("user.home", "."));
        Path downloads = home.resolve("Downloads");
        return Files.isDirectory(downloads) ? downloads : home;
    }

    static String describeSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double mb = bytes / (1024.0 * 1024.0);
        return mb >= 1 ? String.format("%.1f MB", mb) : String.format("%.0f KB", bytes / 1024.0);
    }

    static void start(Component parent, GitHubReleaseUpdateService.UpdateCheckResult result,
                      UserActionLogSupport actionLog, Runnable openReleasePage) {
        if (!UpdateDownloader.isTrustedReleaseUrl(result.downloadUrl())) {
            // A link that does not point at GitHub is never fetched silently; let the operator look at it.
            openReleasePage.run();
            return;
        }
        String fileName = UpdateDownloader.safeFileName(result.assetName(),
                "NeuralArc-" + result.latestVersion() + ".dmg");
        Path directory = downloadDirectory();
        AtomicBoolean cancelled = new AtomicBoolean(false);

        JProgressBar bar = new JProgressBar(0, 100);
        bar.setIndeterminate(true);
        bar.setStringPainted(true);
        bar.setString("Starting download...");
        JLabel title = new JLabel("<html><b>Downloading " + fileName + "</b><br>To " + directory + "</html>");
        title.setFont(FontLoader.ui(Font.PLAIN, 12f));
        JButton cancel = new JButton("Cancel");
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBorder(new EmptyBorder(12, 14, 12, 14));
        content.add(title, BorderLayout.NORTH);
        content.add(bar, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setOpaque(false);
        buttons.add(cancel);
        content.add(buttons, BorderLayout.SOUTH);

        JDialog dialog = new JDialog(javax.swing.SwingUtilities.getWindowAncestor(parent), "Downloading Update");
        dialog.setModalityType(java.awt.Dialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        dialog.setContentPane(content);
        dialog.setSize(460, 150);
        dialog.setLocationRelativeTo(parent);
        cancel.addActionListener(e -> {
            cancelled.set(true);
            cancel.setEnabled(false);
            bar.setString("Cancelling...");
        });

        SwingWorker<UpdateDownloader.Result, long[]> worker = new SwingWorker<>() {
            @Override
            protected UpdateDownloader.Result doInBackground() throws Exception {
                return new UpdateDownloader().download(URI.create(result.downloadUrl()), directory, fileName,
                        (read, total) -> publish(new long[]{read, total}), cancelled::get);
            }

            @Override
            protected void process(List<long[]> chunks) {
                long[] latest = chunks.getLast();
                if (latest[1] > 0) {
                    bar.setIndeterminate(false);
                    bar.setValue((int) Math.min(100, latest[0] * 100 / latest[1]));
                    bar.setString(describeSize(latest[0]) + " of " + describeSize(latest[1]));
                } else {
                    bar.setString(describeSize(latest[0]));
                }
            }

            @Override
            protected void done() {
                dialog.dispose();
                try {
                    UpdateDownloader.Result done = get();
                    if (actionLog != null) {
                        actionLog.completed("Check Updates", "Downloaded " + done.file().getFileName());
                    }
                    showFinished(parent, done);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    if (cause instanceof UpdateDownloader.DownloadCancelledException) {
                        if (actionLog != null) {
                            actionLog.skipped("Check Updates", "Update download cancelled.");
                        }
                        return;
                    }
                    if (actionLog != null) {
                        actionLog.failed("Check Updates", String.valueOf(cause.getMessage()));
                    }
                    showFailed(parent, cause.getMessage(), openReleasePage);
                }
            }
        };
        dialog.setVisible(true);
        worker.execute();
    }

    private static void showFinished(Component parent, UpdateDownloader.Result result) {
        Object[] options = {"Open Installer", "Show in Folder", "Close"};
        int choice = JOptionPane.showOptionDialog(parent,
                "<html><b>Download complete.</b><br><br>" + result.file().getFileName()
                        + " (" + describeSize(result.bytes()) + ")<br>Saved to " + result.file().getParent()
                        + "<br><br>Quit NeuralArc, then open the installer to finish updating. "
                        + "Your local data stays in place.</html>",
                "Update Downloaded",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.INFORMATION_MESSAGE,
                null, options, options[0]);
        try {
            if (choice == 0) {
                Desktop.getDesktop().open(result.file().toFile());
            } else if (choice == 1) {
                Desktop.getDesktop().open(result.file().getParent().toFile());
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(parent,
                    "Could not open it automatically. It is saved at\n" + result.file(),
                    "Open Manually", JOptionPane.INFORMATION_MESSAGE);
        }
    }

    private static void showFailed(Component parent, String reason, Runnable openReleasePage) {
        Object[] options = {"Open Release Page", "Close"};
        int choice = JOptionPane.showOptionDialog(parent,
                "<html><b>The update could not be downloaded.</b><br><br>" + (reason == null ? "" : reason)
                        + "<br><br>No partial file was kept.</html>",
                "Download Failed",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.ERROR_MESSAGE,
                null, options, options[0]);
        if (choice == 0) {
            openReleasePage.run();
        }
    }
}
