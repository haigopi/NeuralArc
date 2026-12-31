package com.neuralarc.model;

import java.math.BigDecimal;
import java.time.Instant;

/** Account equity at one moment of the broker's history. */
public record EquityPoint(Instant time, BigDecimal equity) {
}
