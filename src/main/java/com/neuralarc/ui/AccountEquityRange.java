package com.neuralarc.ui;

import java.time.LocalDate;

/** The time spans the Account Equity chart can show. */
enum AccountEquityRange {
    D1("1D", 0),
    W1("1W", 0),
    M1("1M", 1),
    M2("2M", 2),
    M3("3M", 3),
    M4("4M", 4),
    M5("5M", 5),
    M6("6M", 6),
    M7("7M", 7),
    M8("8M", 8),
    M9("9M", 9),
    M10("10M", 10),
    M11("11M", 11),
    M12("12M", 12),
    ALL("All", 0);

    private final String label;
    private final int months;

    AccountEquityRange(String label, int months) {
        this.label = label;
        this.months = months;
    }

    String label() {
        return label;
    }

    /** The range in words: "today", "past week", "past 3 months", "all time". */
    String description() {
        return switch (this) {
            case D1 -> "today";
            case W1 -> "past week";
            case M1 -> "past month";
            case ALL -> "all time";
            default -> "past " + months + " months";
        };
    }

    /** The day whose close the change is measured from; null for {@link #D1} and {@link #ALL}. */
    LocalDate startDay(LocalDate today) {
        return switch (this) {
            case D1, ALL -> null;
            case W1 -> today.minusWeeks(1);
            default -> today.minusMonths(months);
        };
    }
}
