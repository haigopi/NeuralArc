package com.neuralarc.api;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A failed read is not an empty account. A burst of HTTP 429s used to come back as "no positions", so
 * every row showed zero shares, was failed as "Position Closed", and the engine tried to re-buy.
 */
class HttpAlpacaClientReadFailureTest {
    private static final String POSITIONS = "[{\"symbol\":\"NVDA\",\"qty\":\"10\",\"avg_entry_price\":\"200\",\"current_price\":\"210\"}]";
    private static final String POSITION = "{\"symbol\":\"NVDA\",\"qty\":\"10\",\"avg_entry_price\":\"200\",\"current_price\":\"210\"}";
    private static final String LIMITED = "{\"message\":\"rate limit exceeded\"}";

    @Test
    void positionsRateLimitedPastTheRetriesIsAnErrorNotAnEmptyAccount() {
        StubClient client = new StubClient(POSITIONS, 429, 429, 429, 429);

        assertThrows(BrokerUnavailableException.class, client::getPositions);
        assertEquals(RateLimitBackoff.MAX_ATTEMPTS, client.sends);
    }

    @Test
    void positionsRateLimitedOnceAreRetriedAndReturned() {
        StubClient client = new StubClient(POSITIONS, 429, 200);

        List<AlpacaPositionData> positions = client.getPositions();

        assertEquals(1, positions.size());
        assertEquals("NVDA", positions.getFirst().symbol());
        assertEquals(List.of(500L), client.sleeps);
    }

    @Test
    void aGenuinelyEmptyAccountStillReadsAsEmpty() {
        StubClient client = new StubClient("[]", 200);

        assertTrue(client.getPositions().isEmpty());
    }

    @Test
    void aServerErrorOnPositionsIsAnError() {
        assertThrows(BrokerUnavailableException.class, () -> new StubClient(POSITIONS, 500).getPositions());
    }

    @Test
    void openOrdersThatCannotBeReadAreAnErrorNotNoOrders() {
        StubClient client = new StubClient("[]", 429, 429, 429, 429);

        assertThrows(BrokerUnavailableException.class, client::getOpenOrders);
    }

    @Test
    void aSinglePositionIsNotFoundOnlyOnA404() {
        assertEquals(Optional.empty(), new StubClient(POSITION, 404).getPosition("NVDA"));
    }

    @Test
    void aSinglePositionThatFailsToLoadIsAnErrorNotAbsent() {
        assertThrows(BrokerUnavailableException.class, () -> new StubClient(POSITION, 429, 429, 429, 429).getPosition("NVDA"));
        assertThrows(BrokerUnavailableException.class, () -> new StubClient(POSITION, 503).getPosition("NVDA"));
    }

    @Test
    void aSinglePositionIsReadWhenAlpacaAnswers() {
        Optional<AlpacaPositionData> position = new StubClient(POSITION, 200).getPosition("NVDA");

        assertTrue(position.isPresent());
        assertEquals(10, position.get().quantity().intValue());
    }

    private static final class StubClient extends HttpAlpacaClient {
        private final String okBody;
        private final Deque<Integer> statuses = new ArrayDeque<>();
        private final List<Long> sleeps = new ArrayList<>();
        private int sends;

        private StubClient(String okBody, Integer... statuses) {
            super("key", "secret", "https://paper-api.example", "https://data.example");
            this.okBody = okBody;
            this.statuses.addAll(List.of(statuses));
            orderRetrySleeper = sleeps::add;
        }

        @Override
        HttpResponse<String> sendTracked(HttpRequest request) {
            sends++;
            int status = statuses.isEmpty() ? 200 : statuses.poll();
            return new StubResponse(status, status == 200 ? okBody : LIMITED, request);
        }
    }

    private record StubResponse(int statusCode, String body, HttpRequest request) implements HttpResponse<String> {
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request.uri(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
