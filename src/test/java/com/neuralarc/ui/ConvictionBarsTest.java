package com.neuralarc.ui;

import com.neuralarc.api.AlpacaMarketDataApi;
import com.neuralarc.model.MarketBar;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ConvictionBarsTest {
    private final AtomicInteger fetches = new AtomicInteger();
    private final List<String> clientsBuilt = new ArrayList<>();

    private AlpacaMarketDataApi client(String key, String secret) {
        clientsBuilt.add(key);
        return new AlpacaMarketDataApi() {
            @Override
            public List<MarketBar> getDailyBars(String symbol, LocalDate start, LocalDate end) {
                fetches.incrementAndGet();
                return List.of(new MarketBar(symbol, end + "T05:00:00Z", BigDecimal.ONE, BigDecimal.ONE,
                        BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
            }

            @Override
            public List<MarketBar> getIntradayBars(String symbol, LocalDate start, LocalDate end, int interval) {
                return List.of();
            }
        };
    }

    @Test
    void everyFeatureSharesOneCacheSoASymbolIsFetchedOnce() throws Exception {
        ConvictionBars shared = new ConvictionBars(this::client);
        LocalDate today = LocalDate.of(2026, 12, 21);

        shared.forCredentials("key", "secret").getDailyBars("AAA", today.minusDays(420), today);
        shared.forCredentials("key", "secret").getDailyBars("aaa", today.minusDays(300), today);

        assertSame(shared.forCredentials("key", "secret"), shared.forCredentials("key", "secret"));
        assertEquals(1, fetches.get(), "the second feature's request is answered from the cache");
        assertEquals(List.of("key"), clientsBuilt);
    }

    @Test
    void newCredentialsGetAFreshCacheAndNoCredentialsGetNone() {
        ConvictionBars shared = new ConvictionBars(this::client);

        AlpacaMarketDataApi first = shared.forCredentials("key", "secret");
        AlpacaMarketDataApi second = shared.forCredentials("other", "secret");

        assertNotSame(first, second);
        assertNull(shared.forCredentials("", "secret"));
        assertNull(shared.forCredentials("key", null));
    }
}
