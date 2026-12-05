package com.swiftdrop.delivery.security;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * How far back a courier sees their own work: today and the 6 days before it, in Sri Lanka time. Their
 * delivery list and their proof-of-delivery photos stop at the same day. Dispatchers have no such limit.
 */
public final class CourierHistoryWindow {

    public static final int DAYS = 7;
    public static final ZoneId ZONE = ZoneId.of("Asia/Colombo");

    private CourierHistoryWindow() {
    }

    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    /** The oldest day still in the window when it is {@code today}. */
    public static LocalDate firstDay(LocalDate today) {
        return today.minusDays(DAYS - 1L);
    }

    public static boolean covers(LocalDate day, LocalDate today) {
        return !day.isBefore(firstDay(today)) && !day.isAfter(today);
    }

    /** Midnight at the start of the oldest day in the window, for the window that contains {@code now}. */
    public static Instant start(Instant now) {
        return firstDay(LocalDate.ofInstant(now, ZONE)).atStartOfDay(ZONE).toInstant();
    }
}
