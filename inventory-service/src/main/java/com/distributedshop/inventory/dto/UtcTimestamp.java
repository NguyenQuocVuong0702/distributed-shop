package com.distributedshop.inventory.dto;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;

public final class UtcTimestamp {
    private static final DateTimeFormatter FORMAT = new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private UtcTimestamp() { }
    public static String format(Instant instant) { return FORMAT.format(instant); }
}
