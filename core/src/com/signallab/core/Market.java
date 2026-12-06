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
    SPY("S&P 500 ETF", "stock", "etf", "S&P 500 SPY ETF", "Nasdaq");

    public static final long HOUR = 3_600_000L;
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
    int horizonBars() { return crypto() ? 4 : 1; }
    long target(long time) { return crypto() ? time + 4 * HOUR : Sessions.nextClose(time); }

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
        final long at;
        final double score;

        Headline(String title, String source, String url, long at, double score) {
            this.title = title;
            this.source = source;
            this.url = url;
            this.at = at;
            this.score = score;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("title", title).put("source", source).put("url", url)
                .put("at", at).put("score", score);
        }

        static Headline read(JSONObject item) throws JSONException {
            return new Headline(item.getString("title"), item.getString("source"),
                item.optString("url"), item.getLong("at"), item.getDouble("score"));
        }

        static double signal(List<Headline> news, long now) {
            double sum = 0;
            double count = 0;
            for (Headline item : news) {
                if (item.at > now || now - item.at > 3 * DAY) continue;
                double weight = Math.exp(-(now - item.at) / (24.0 * HOUR));
                sum += weight * item.score;
                count += weight;
            }
            return sum / Math.max(1.0, count);
        }
    }

    static final class Readings {
        List<Bar> bars;
        List<Headline> news;
        JSONObject quote;
        JSONArray intraday;
        long obtainedAt;
        final List<String> issues = new ArrayList<>();
    }
}
