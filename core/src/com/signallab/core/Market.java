package com.signallab.core;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public enum Market {
    BTC("Bitcoin", "crypto", "BTC-USD", "bitcoin OR BTC", "Coinbase Exchange"),
    ETH("Ethereum", "crypto", "ETH-USD", "ethereum OR ether ETF", "Coinbase Exchange"),
    AAPL("Apple", "stock", "stocks", "Apple AAPL stock", "Nasdaq"),
    NVDA("NVIDIA", "stock", "stocks", "Nvidia NVDA stock", "Nasdaq"),
    SOL("Solana", "crypto", "SOL-USD", "Solana SOL crypto", "Coinbase Exchange"),
    SPY("S&P 500 ETF", "stock", "etf", "S&P 500 SPY ETF", "Nasdaq"),
    XRP("XRP", "crypto", "XRP-USD", "XRP OR Ripple crypto", "Coinbase Exchange"),
    DOGE("Dogecoin", "crypto", "DOGE-USD", "dogecoin OR DOGE crypto", "Coinbase Exchange"),
    ADA("Cardano", "crypto", "ADA-USD", "Cardano OR ADA crypto", "Coinbase Exchange"),
    LINK("Chainlink", "crypto", "LINK-USD", "Chainlink crypto", "Coinbase Exchange"),
    AVAX("Avalanche", "crypto", "AVAX-USD", "Avalanche OR AVAX crypto", "Coinbase Exchange"),
    LTC("Litecoin", "crypto", "LTC-USD", "Litecoin crypto", "Coinbase Exchange"),
    BCH("Bitcoin Cash", "crypto", "BCH-USD", "Bitcoin Cash OR BCH crypto", "Coinbase Exchange"),
    MSFT("Microsoft", "stock", "stocks", "Microsoft MSFT stock", "Nasdaq"),
    GOOGL("Alphabet", "stock", "stocks", "Alphabet Google GOOGL stock", "Nasdaq"),
    AMZN("Amazon", "stock", "stocks", "Amazon AMZN stock", "Nasdaq"),
    META("Meta Platforms", "stock", "stocks", "Meta Platforms META stock", "Nasdaq"),
    TSLA("Tesla", "stock", "stocks", "Tesla TSLA stock", "Nasdaq"),
    AMD("AMD", "stock", "stocks", "AMD Advanced Micro Devices stock", "Nasdaq"),
    QQQ("Nasdaq-100 ETF", "stock", "etf", "QQQ Invesco Nasdaq 100 ETF", "Nasdaq");

    public static final long MINUTE = 60_000L;
    public static final long HOUR = 60 * MINUTE;
    public static final long DAY = 24 * HOUR;

    public final String name;
    public final String kind;
    public final String providerId;
    public final String newsQuery;
    public final String source;

    Market(String name, String kind, String providerId, String newsQuery, String source) {
        this.name = name;
        this.kind = kind;
        this.providerId = providerId;
        this.newsQuery = newsQuery;
        this.source = source;
    }

    public boolean crypto() { return kind.equals("crypto"); }
    int historyLimit() { return crypto() ? 18_000 : 2_500; }
    static final int MINUTE_HISTORY = 10_080;
    static final int DAILY_HISTORY = 2_190;

    public static final class Bar {
        public final long at;
        public final double open, high, low, close, volume;

        Bar(long at, double open, double high, double low, double close, double volume) {
            this.at = at;
            this.open = open;
            this.high = high;
            this.low = low;
            this.close = close;
            this.volume = volume;
        }

        boolean valid() {
            return at > 0 && Double.isFinite(close) && Double.isFinite(open) && Double.isFinite(high)
                && Double.isFinite(low) && Double.isFinite(volume) && close > 0 && open > 0
                && low > 0 && high >= low && volume >= 0;
        }

        boolean sameValues(Bar other) {
            return at == other.at && open == other.open && high == other.high && low == other.low
                && close == other.close && volume == other.volume;
        }

        JSONArray json() throws JSONException {
            return new JSONArray().put(at).put(open).put(high).put(low).put(close).put(volume);
        }

        static Bar read(JSONArray row) throws JSONException {
            return new Bar(row.getLong(0), row.getDouble(1), row.getDouble(2), row.getDouble(3),
                row.getDouble(4), row.getDouble(5));
        }
    }

    static final class Headline {
        final String title, source, url;
        final long at, observed;
        final double score;

        Headline(String title, String source, String url, long at, double score) {
            this(title, source, url, at, 0, score);
        }

        Headline(String title, String source, String url, long at, long observed, double score) {
            this.title = title;
            this.source = source;
            this.url = url;
            this.at = at;
            this.observed = observed;
            this.score = score;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("title", title).put("source", source).put("url", url)
                .put("at", at).put("observed", observed).put("score", score);
        }

        static Headline read(JSONObject item) throws JSONException {
            return new Headline(item.getString("title"), item.getString("source"),
                item.optString("url"), item.getLong("at"), item.optLong("observed"), item.getDouble("score"));
        }

    }

    static final class Readings {
        List<Bar> bars;
        List<Bar> archive;
        List<Bar> daily;
        JSONObject quote;
        JSONArray intraday;
        long obtainedAt;
        final List<String> issues = new ArrayList<>();
    }
}
