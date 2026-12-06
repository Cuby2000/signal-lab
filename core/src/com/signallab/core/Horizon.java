package com.signallab.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

enum Horizon {
    ONE_MINUTE("1m", "1 minute", 1, true, true),
    FIFTEEN_MINUTES("15m", "15 minutes", 15, true, true),
    ONE_HOUR("1h", "1 hour", 1, true),
    FOUR_HOURS("4h", "4 hours", 4, true),
    TWELVE_HOURS("12h", "12 hours", 12, true),
    ONE_DAY("24h", "24 hours", 24, true),
    NEXT_SESSION("1s", "Next close", 1, false),
    THREE_SESSIONS("3s", "3 sessions", 3, false),
    FIVE_SESSIONS("5s", "5 sessions", 5, false);

    private static final List<Horizon> CRYPTO = Collections.unmodifiableList(
        Arrays.asList(ONE_MINUTE, FIFTEEN_MINUTES, ONE_HOUR, FOUR_HOURS, TWELVE_HOURS, ONE_DAY));
    private static final List<Horizon> EQUITIES = Collections.unmodifiableList(
        Arrays.asList(NEXT_SESSION, THREE_SESSIONS, FIVE_SESSIONS));

    final String id;
    final String label;
    final int bars;
    final boolean crypto;
    final boolean minute;

    Horizon(String id, String label, int bars, boolean crypto) {
        this(id, label, bars, crypto, false);
    }

    Horizon(String id, String label, int bars, boolean crypto, boolean minute) {
        this.id = id;
        this.label = label;
        this.bars = bars;
        this.crypto = crypto;
        this.minute = minute;
    }

    static List<Horizon> forMarket(Market market) {
        return market.crypto() ? CRYPTO : EQUITIES;
    }

    static Horizon defaultFor(Market market) {
        return market.crypto() ? FOUR_HOURS : NEXT_SESSION;
    }

    long target(long reference) {
        if (crypto) return reference + bars * (minute ? Market.MINUTE : Market.HOUR);
        long close = reference;
        for (int i = 0; i < bars; i++) close = Sessions.nextClose(close);
        return close;
    }
}
