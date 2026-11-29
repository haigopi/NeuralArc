package com.neuralarc.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/**
 * Downloads a release installer to disk and checks that all of it arrived.
 *
 * <p>The update dialog used to hand the asset URL to the browser and hope. That gave no sign the
 * file had come down, no way to tell a truncated download from a complete one, and nothing at all
 * when the browser blocked or ignored the link. This streams the file itself, follows GitHub's
 * redirect to its asset host, writes to a {@code .part} file and only moves it into place once the
 * byte count matches what the server promised.
 */
public final class UpdateDownloader {
    private static final int BUFFER_BYTES = 64 * 1024;

    public interface Progress {
        /** @param totalBytes the size the server announced, or -1 when it did not say */
        void onProgress(long bytesRead, long totalBytes);
    }

    public record Result(Path file, long bytes) {
    }

    /** Raised when the operator cancels; the partial file is already gone. */
    public static final class DownloadCancelledException extends IOException {
        public DownloadCancelledException() {
            super("Download cancelled");
        }
    }

    private final HttpClient httpClient;

    public UpdateDownloader() {
        this(HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build());
    }

    UpdateDownloader(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    /** Only https, and only GitHub's release and asset hosts: a download link is never trusted blindly. */
    public static boolean isTrustedReleaseUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && (host.equals("github.com") || host.endsWith(".github.com")
                    || host.equals("githubusercontent.com") || host.endsWith(".githubusercontent.com"));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** A plain file name with no directory parts, so an asset name can never write outside the target folder. */
    public static String safeFileName(String name, String fallback) {
        String candidate = name == null ? "" : name.trim();
        int slash = Math.max(candidate.lastIndexOf('/'), candidate.lastIndexOf('\\'));
        if (slash >= 0) {
            candidate = candidate.substring(slash + 1);
        }
        candidate = candidate.replaceAll("[\\p{Cntrl}:*?\"<>|]", "_").trim();
        if (candidate.isEmpty() || candidate.equals(".") || candidate.equals("..")) {
            return fallback;
        }
        return candidate;
    }

    /** {@code name}, or {@code name (1)}, {@code name (2)}... so an earlier download is never overwritten. */
    public static Path uniqueTarget(Path directory, String fileName) {
        Path target = directory.resolve(fileName);
        if (!Files.exists(target)) {
            return target;
        }
        int dot = fileName.lastIndexOf('.');
        // Keep a double extension such as .tar.gz together.
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".tar.gz")) {
            dot = fileName.length() - ".tar.gz".length();
        }
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
        String extension = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            Path candidate = directory.resolve(stem + " (" + i + ")" + extension);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        return directory.resolve(stem + " (" + System.currentTimeMillis() + ")" + extension);
    }

    public Result download(URI uri, Path directory, String fileName, Progress progress, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        Files.createDirectories(directory);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .header("User-Agent", "NeuralArc-Desktop")
                .header("Accept", "application/octet-stream")
                .timeout(Duration.ofMinutes(15))
                .GET()
                .build();
        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("The download server answered " + response.statusCode());
            }
            long expected = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            Path target = uniqueTarget(directory, fileName);
            Path partial = directory.resolve(target.getFileName() + ".part");
            long written = 0L;
            try (OutputStream out = Files.newOutputStream(partial)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                int read;
                while ((read = body.read(buffer)) != -1) {
                    if (cancelled != null && cancelled.getAsBoolean()) {
                        throw new DownloadCancelledException();
                    }
                    out.write(buffer, 0, read);
                    written += read;
                    if (progress != null) {
                        progress.onProgress(written, expected);
                    }
                }
            } catch (IOException | RuntimeException ex) {
                Files.deleteIfExists(partial);
                throw ex;
            }
            if (written == 0L || (expected >= 0 && written != expected)) {
                Files.deleteIfExists(partial);
                throw new IOException("The download was incomplete (" + written + " of "
                        + (expected >= 0 ? expected : "an unknown number of") + " bytes). Please try again.");
            }
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
            return new Result(target, written);
        }
    }
}
