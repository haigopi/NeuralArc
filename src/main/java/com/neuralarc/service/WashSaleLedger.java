package com.neuralarc.service;

import com.neuralarc.model.Strategy;
import com.neuralarc.model.StrategyMode;
import com.neuralarc.model.StrategyOrder;
import com.neuralarc.model.StrategyOrderSide;
import com.neuralarc.model.StrategyStage;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * Remembers which symbols were sold at a loss by tax-loss harvesting, so buying one back within the
 * 30-day wash-sale window can be warned about. Kept in the settings table, not the order history,
 * because deleting a closed position deletes its orders. It warns and never blocks.
 */
public final class WashSaleLedger {
    public static final int WINDOW_DAYS = 30;
    private static final String PAPER_PREFIX = "PAPER:";
    private static final ZoneId MARKET_ZONE = ZoneId.of("America/New_York");

    private final AppSettingsService settings;
    private final Clock clock;

    public WashSaleLedger(AppSettingsService settings) {
        this(settings, Clock.systemUTC());
    }

    WashSaleLedger(AppSettingsService settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    /** Records a live loss-harvest sale made today. */
    public void record(String symbol) {
        record(symbol, today());
    }

    private synchronized void record(String symbol, LocalDate soldOn) {
        if (settings == null || symbol == null || symbol.isBlank()) {
            return;
        }
        JSONObject sales = sales();
        String key = key(symbol);
        LocalDate known = parse(sales.optString(key));
        if (known == null || known.isBefore(soldOn)) {
            sales.put(key, soldOn.toString());
            settings.saveWashSales(sales.toString());
        }
    }

    /** Paper sales are remembered only to label their pending orders; they never cause a wash-sale warning. */
    public void recordPaper(String symbol) {
        record(PAPER_PREFIX + symbol, today());
    }

    /** Whether {@code order} is an exit that loss harvesting submitted for its symbol. */
    public synchronized boolean isHarvestSell(StrategyMode mode, StrategyOrder order) {
        if (settings == null || order == null || order.symbol() == null || order.submittedAt() == null
                || order.side() != StrategyOrderSide.SELL || order.stage() != StrategyStage.MANUAL_EXIT) {
            return false;
        }
        String symbol = (mode == StrategyMode.PAPER ? PAPER_PREFIX : "") + order.symbol();
        LocalDate soldOn = parse(sales().optString(key(symbol)));
        return order.submittedAt().atZone(MARKET_ZONE).toLocalDate().equals(soldOn);
    }

    /** The harvest sale date of {@code symbol}, while a repurchase would still fall inside the window. */
    public synchronized Optional<LocalDate> soldWithinWindow(String symbol) {
        if (settings == null || symbol == null) {
            return Optional.empty();
        }
        LocalDate soldOn = parse(sales().optString(key(symbol)));
        return soldOn == null || today().isAfter(soldOn.plusDays(WINDOW_DAYS))
                ? Optional.empty()
                : Optional.of(soldOn);
    }

    /** A one-line warning for buying {@code symbol}, or empty when there is nothing to warn about. */
    public Optional<String> warning(String symbol) {
        return soldWithinWindow(symbol).map(soldOn -> key(symbol) + " was sold at a loss for tax harvesting on "
                + soldOn + ". Buying it back before " + soldOn.plusDays(WINDOW_DAYS + 1)
                + " is a wash sale: that loss cannot be deducted for now.");
    }

    /**
     * Picks up harvest sales already in the order history: filled live bulk exits below cost during the
     * year-end window (Dec 25-31). Covers sales made before this ledger existed.
     */
    public void adopt(List<Strategy> strategies, Function<String, List<StrategyOrder>> ordersByStrategy) {
        for (Strategy strategy : strategies) {
            if (strategy.mode() != StrategyMode.LIVE) {
                continue;
            }
            for (StrategyOrder order : ordersByStrategy.apply(strategy.id())) {
                if (isYearEndLossExit(order)) {
                    record(order.symbol(), order.submittedAt().atZone(MARKET_ZONE).toLocalDate());
                }
            }
        }
    }

    private static boolean isYearEndLossExit(StrategyOrder order) {
        if (order.side() != StrategyOrderSide.SELL || order.stage() != StrategyStage.MANUAL_EXIT
                || order.submittedAt() == null || order.filledQuantity() == null
                || order.filledQuantity().signum() <= 0 || order.filledAveragePrice() == null) {
            return false;
        }
        LocalDate date = order.submittedAt().atZone(MARKET_ZONE).toLocalDate();
        if (date.getMonth() != Month.DECEMBER || date.getDayOfMonth() < 25) {
            return false;
        }
        try {
            JSONObject raw = new JSONObject(order.rawResponseJson());
            BigDecimal entry = new BigDecimal(raw.optString(StrategyService.BROKER_AVERAGE_ENTRY_JSON_KEY, "0"));
            return StrategyService.SellExecutionSource.PORTFOLIO_ACTION.name()
                    .equals(raw.optString(StrategyService.EXIT_SOURCE_JSON_KEY))
                    && order.filledAveragePrice().compareTo(entry) < 0;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private JSONObject sales() {
        String stored = settings.loadWashSales();
        try {
            return stored.isBlank() ? new JSONObject() : new JSONObject(stored);
        } catch (RuntimeException ex) {
            return new JSONObject();
        }
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), MARKET_ZONE);
    }

    private static LocalDate parse(String value) {
        try {
            return value == null || value.isBlank() ? null : LocalDate.parse(value);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String key(String symbol) {
        return symbol.trim().toUpperCase(Locale.ROOT);
    }
}
