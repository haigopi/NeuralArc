package com.neuralarc.model;

/**
 * The federal rate the operator expects this year's gains to be taxed at. Used only to show one
 * loss-harvesting savings figure; {@link #NOT_SET} shows every rate side by side instead.
 */
public enum TaxBracket {
    NOT_SET(0, false, "Not set – show every rate"),
    SHORT_10(10, false, "10% – shares held a year or less"),
    SHORT_12(12, false, "12% – shares held a year or less"),
    SHORT_22(22, false, "22% – shares held a year or less"),
    SHORT_24(24, false, "24% – shares held a year or less"),
    SHORT_32(32, false, "32% – shares held a year or less"),
    SHORT_35(35, false, "35% – shares held a year or less"),
    SHORT_37(37, false, "37% – shares held a year or less"),
    LONG_0(0, true, "0% – long-term (held over a year)"),
    LONG_15(15, true, "15% – long-term (held over a year)"),
    LONG_20(20, true, "20% – long-term (held over a year)");

    private final int percent;
    private final boolean longTerm;
    private final String description;

    TaxBracket(int percent, boolean longTerm, String description) {
        this.percent = percent;
        this.longTerm = longTerm;
        this.description = description;
    }

    public int percent() {
        return percent;
    }

    public boolean longTerm() {
        return longTerm;
    }

    /** The stored name, or {@link #NOT_SET} for anything missing or unrecognised. */
    public static TaxBracket parse(String value) {
        if (value == null) {
            return NOT_SET;
        }
        try {
            return valueOf(value.trim());
        } catch (IllegalArgumentException ex) {
            return NOT_SET;
        }
    }

    @Override
    public String toString() {
        return description;
    }
}
