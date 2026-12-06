package com.signallab.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

enum Horizon {
    ONE_MINUTE("1m", "1 minute", 1, true, true),
    FIVE_MINUTES("5m", "5 minutes", 5, true, true),
    FIFTEEN_MINUTES("15m", "15 minutes", 15, true, true),
    THIRTY_MINUTES("30m", "30 minutes", 30, true, true),
    ONE_HOUR("1h", "1 hour", 1, true),
    FOUR_HOURS("4h", "4 hours", 4, true),
    TWELVE_HOURS("12h", "12 hours", 12, true),
    ONE_DAY("24h", "24 hours", 24, true),
    THREE_DAYS("3d", "3 days", 3, true, Market.DAY),
    SEVEN_DAYS("7d", "7 days", 7, true, Market.DAY),
    THIRTY_DAYS("30d", "30 days", 30, true, Market.DAY),
    NEXT_SESSION("1s", "Next close", 1, false),
    THREE_SESSIONS("3s", "3 sessions", 3, false),
    FIVE_SESSIONS("5s", "5 sessions", 5, false),
    TEN_SESSIONS("10s", "10 sessions", 10, false),
    TWENTY_SESSIONS("20s", "20 sessions", 20, false),
    SIXTY_SESSIONS("60s", "60 sessions", 60, false);

    private static final List<Horizon> CRYPTO = Collections.unmodifiableList(
        Arrays.asList(ONE_MINUTE, FIVE_MINUTES, FIFTEEN_MINUTES, THIRTY_MINUTES, ONE_HOUR, FOUR_HOURS, TWELVE_HOURS, ONE_DAY,
            THREE_DAYS, SEVEN_DAYS, THIRTY_DAYS));
    private static final List<Horizon> EQUITIES = Collections.unmodifiableList(
        Arrays.asList(NEXT_SESSION, THREE_SESSIONS, FIVE_SESSIONS, TEN_SESSIONS, TWENTY_SESSIONS, SIXTY_SESSIONS));

    final String id;
    final String label;
    final int bars;
    final boolean crypto;
    final boolean minute;
    final boolean daily;
    final long step;

    Horizon(String id, String label, int bars, boolean crypto) {
        this(id, label, bars, crypto, false);
    }

    Horizon(String id, String label, int bars, boolean crypto, boolean minute) {
        this(id, label, bars, crypto, crypto ? (minute ? Market.MINUTE : Market.HOUR) : 0);
    }

    Horizon(String id, String label, int bars, boolean crypto, long step) {
        this.id = id;
        this.label = label;
        this.bars = bars;
        this.crypto = crypto;
        this.minute = step == Market.MINUTE;
        this.daily = step == Market.DAY;
        this.step = step;
    }

    static List<Horizon> forMarket(Market market) {
        return market.crypto() ? CRYPTO : EQUITIES;
    }

    static Horizon defaultFor(Market market) {
        return market.crypto() ? FOUR_HOURS : NEXT_SESSION;
    }

    long closeGrace() {
        return minute ? 3 * Market.HOUR : crypto ? Market.DAY : 4 * Market.DAY;
    }

    long target(long reference) {
        if (crypto) return reference + bars * step;
        long close = reference;
        for (int i = 0; i < bars; i++) close = Sessions.nextClose(close);
        return close;
    }
}
