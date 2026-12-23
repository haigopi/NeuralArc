package com.neuralarc.ui;

import com.neuralarc.api.AlpacaMarketDataApi;
import com.neuralarc.api.CachingMarketDataApi;

import java.time.Duration;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * The one daily-bars cache that conviction scoring shares across the app: loss harvesting today, and
 * every strategy's buy recommendations as they adopt it. A symbol's year of history is fetched at most
 * once per {@link #TTL}, however many features ask for it.
 *
 * <p>Thirty minutes rather than a day, because the latest daily bar is still moving during the session
 * and conviction reads the latest price from it. The cache is rebuilt when the credentials change, so
 * a switch of account never serves another account's client.
 */
final class ConvictionBars {
    static final Duration TTL = Duration.ofMinutes(30);

    private final BiFunction<String, String, AlpacaMarketDataApi> clientFactory;
    private AlpacaMarketDataApi cache;
    private int credentialsHash;

    ConvictionBars(BiFunction<String, String, AlpacaMarketDataApi> clientFactory) {
        this.clientFactory = clientFactory;
    }

    /** The shared cache for these credentials, or null when there are none to fetch with. */
    synchronized AlpacaMarketDataApi forCredentials(String apiKey, String apiSecret) {
        if (apiKey == null || apiKey.isBlank() || apiSecret == null || apiSecret.isBlank()) {
            return null;
        }
        int hash = Objects.hash(apiKey, apiSecret);
        if (cache == null || hash != credentialsHash) {
            cache = CachingMarketDataApi.withTtl(clientFactory.apply(apiKey, apiSecret), TTL);
            credentialsHash = hash;
        }
        return cache;
    }
}
