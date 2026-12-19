package com.blanketrun.util;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

public final class Timestamps {

    private static final DateTimeFormatter FIXED_WIDTH_UTC =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

    private Timestamps() {
    }

    public static String format(Instant instant) {
        return FIXED_WIDTH_UTC.format(instant);
    }

    public static String now() {
        return format(Instant.now());
    }
}
