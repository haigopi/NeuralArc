package com.neuralarc.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateDownloaderTest {
    private HttpServer server;
    private byte[] payload;
    private int port;

    @BeforeEach
    void start() throws IOException {
        payload = new byte[300_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 251);
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/asset.dmg", exchange -> {
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        // GitHub answers an asset link with a redirect to its storage host.
        server.createContext("/release/asset.dmg", exchange -> {
            exchange.getResponseHeaders().add("Location", "/asset.dmg");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.createContext("/truncated", exchange -> {
            // Promises more than it sends, then drops the connection.
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload, 0, 1000);
            exchange.getResponseBody().flush();
            exchange.close();
        });
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private URI url(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    @Test
    void downloadsTheWholeFileAndReportsProgress(@TempDir Path dir) throws Exception {
        List<Long> seen = new ArrayList<>();

        UpdateDownloader.Result result = new UpdateDownloader().download(
                url("/asset.dmg"), dir, "NeuralArc-3.3.0-x64.dmg", (read, total) -> seen.add(read), () -> false);

        assertEquals(dir.resolve("NeuralArc-3.3.0-x64.dmg"), result.file());
        assertEquals(payload.length, result.bytes());
        assertArrayEquals(payload, Files.readAllBytes(result.file()));
        assertEquals((long) payload.length, seen.getLast());
        assertFalse(Files.exists(dir.resolve("NeuralArc-3.3.0-x64.dmg.part")), "no partial file left behind");
    }

    @Test
    void followsTheRedirectGitHubUsesForReleaseAssets(@TempDir Path dir) throws Exception {
        UpdateDownloader.Result result = new UpdateDownloader().download(
                url("/release/asset.dmg"), dir, "a.dmg", null, () -> false);

        assertEquals(payload.length, result.bytes());
    }

    @Test
    void neverOverwritesAnEarlierDownload(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.dmg"), "old");

        UpdateDownloader.Result result = new UpdateDownloader().download(url("/asset.dmg"), dir, "a.dmg", null, () -> false);

        assertEquals(dir.resolve("a (1).dmg"), result.file());
        assertEquals("old", Files.readString(dir.resolve("a.dmg")));
    }

    @Test
    void aMissingAssetIsAnErrorAndLeavesNothing(@TempDir Path dir) {
        assertThrows(IOException.class, () -> new UpdateDownloader().download(url("/missing"), dir, "a.dmg", null, () -> false));
        assertFalse(Files.exists(dir.resolve("a.dmg")));
    }

    @Test
    void aTruncatedDownloadIsRejectedNotKept(@TempDir Path dir) {
        assertThrows(IOException.class, () -> new UpdateDownloader().download(url("/truncated"), dir, "a.dmg", null, () -> false));

        assertFalse(Files.exists(dir.resolve("a.dmg")), "a half-downloaded installer must not look finished");
        assertFalse(Files.exists(dir.resolve("a.dmg.part")));
    }

    @Test
    void cancellingStopsAndRemovesThePartialFile(@TempDir Path dir) {
        AtomicBoolean cancel = new AtomicBoolean(false);

        assertThrows(UpdateDownloader.DownloadCancelledException.class, () -> new UpdateDownloader().download(
                url("/asset.dmg"), dir, "a.dmg", (read, total) -> cancel.set(true), cancel::get));

        assertFalse(Files.exists(dir.resolve("a.dmg")));
        assertFalse(Files.exists(dir.resolve("a.dmg.part")));
    }

    @Test
    void onlyHttpsGitHubHostsAreTrusted() {
        assertTrue(UpdateDownloader.isTrustedReleaseUrl("https://github.com/haigopi/NeuralArc/releases/download/v3.3.0/NeuralArc-3.3.0-x64.dmg"));
        assertTrue(UpdateDownloader.isTrustedReleaseUrl("https://objects.githubusercontent.com/x/y"));
        assertFalse(UpdateDownloader.isTrustedReleaseUrl("http://github.com/a/b"), "plain http");
        assertFalse(UpdateDownloader.isTrustedReleaseUrl("https://github.com.evil.example/a"), "look-alike host");
        assertFalse(UpdateDownloader.isTrustedReleaseUrl("https://evilgithub.com/a"));
        assertFalse(UpdateDownloader.isTrustedReleaseUrl(""));
        assertFalse(UpdateDownloader.isTrustedReleaseUrl(null));
    }

    @Test
    void fileNamesCannotEscapeTheDownloadFolder() {
        assertEquals("evil.dmg", UpdateDownloader.safeFileName("../../etc/evil.dmg", "x.dmg"));
        assertEquals("evil.dmg", UpdateDownloader.safeFileName("C:\\temp\\evil.dmg", "x.dmg"));
        assertEquals("x.dmg", UpdateDownloader.safeFileName("..", "x.dmg"));
        assertEquals("x.dmg", UpdateDownloader.safeFileName("  ", "x.dmg"));
        assertEquals("x.dmg", UpdateDownloader.safeFileName(null, "x.dmg"));
    }

    @Test
    void uniqueTargetKeepsDoubleExtensionsTogether(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.tar.gz"), "old");

        assertEquals(dir.resolve("a (1).tar.gz"), UpdateDownloader.uniqueTarget(dir, "a.tar.gz"));
    }
}
