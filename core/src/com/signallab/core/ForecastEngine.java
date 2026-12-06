package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Readings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class ForecastEngine {
    private static final int STATE_VERSION = 1;

    public interface Store {
        String read() throws IOException;
        void write(String value) throws IOException;
    }

    private final Store store;
    private final MarketFeeds feeds = new MarketFeeds();
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final EnumMap<Market, InstrumentState> live = new EnumMap<>(Market.class);
    private final EnumMap<Market, InstrumentState> sample = new EnumMap<>(Market.class);
    private CompletableFuture<Void> active;
    private long lastAttempt;
    private long lastQuotePoll;
    private long demoAt;
    private long stateRevision;
    private boolean stateReadable = true;
    private String notice = "";

    public ForecastEngine(Store store) {
        this.store = store;
        for (Market market : Market.values()) live.put(market, new InstrumentState(market));
        try {
            String raw = store.read();
            if (raw != null && !raw.isEmpty()) loadState(decodeState(raw));
        } catch (IOException | JSONException error) {
            stateReadable = false;
            notice = "Saved learning could not be read. Restore a compatible backup to resume learning.";
        }
    }

    public synchronized String exportLearning() throws IOException, JSONException {
        if (!stateReadable) throw new IOException("Saved learning is unavailable");
        return encodeState(live);
    }

    public synchronized void restoreLearning(String backup) throws IOException, JSONException {
        EnumMap<Market, InstrumentState> restored = decodeState(backup);
        store.write(encodeState(restored));
        loadState(restored);
        stateRevision++;
        stateReadable = true;
        notice = "";
        lastQuotePoll = 0;
    }

    public synchronized CompletableFuture<Void> refresh(boolean manual) {
        if (!stateReadable) return CompletableFuture.completedFuture(null);
        if (active != null && !active.isDone()) return active;
        long now = System.currentTimeMillis();
        long minimum = manual ? 20_000 : 12 * 60_000L;
        if (now >= lastAttempt && now - lastAttempt < minimum) return CompletableFuture.completedFuture(null);
        lastAttempt = now;
        long revision = stateRevision;
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Market market : Market.values()) {
            List<Bar> cached = new ArrayList<>(live.get(market).bars);
            futures.add(CompletableFuture.runAsync(() -> {
                Readings result = feeds.collect(market, cached, System.currentTimeMillis());
                commit(market, result, revision);
            }, workers));
        }
        active = CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]));
        return active;
    }

    public synchronized void pollQuotes() {
        if (active != null && !active.isDone()) return;
        long now = System.currentTimeMillis();
        if (now - lastAttempt >= 12 * 60_000L) {
            refresh(false);
            return;
        }
        if (now - lastQuotePoll < 45_000 && now >= lastQuotePoll) return;
        lastQuotePoll = now;
        long revision = stateRevision;
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Market market : Market.values()) {
            InstrumentState snapshot = live.get(market);
            futures.add(CompletableFuture.runAsync(() -> pollQuote(market, snapshot.bars, revision), workers));
        }
        active = CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]));
    }

    private void pollQuote(Market market, List<Bar> bars, long revision) {
        try {
            JSONObject quote = feeds.latestQuote(market, bars);
            synchronized (this) {
                if (stateRevision != revision) return;
                InstrumentState instrument = live.get(market);
                if (instrument.quote == null || quote.optLong("time") >= instrument.quote.optLong("time")) {
                    instrument.quote = quote;
                }
            }
            if (!market.crypto() && quote.optBoolean("open")) {
                JSONArray intraday = MarketFeeds.stockChart(market, System.currentTimeMillis());
                synchronized (this) {
                    if (stateRevision == revision && intraday.length() > 0) live.get(market).intraday = intraday;
                }
            }
        } catch (Exception ignored) {
            // Age and source labels remain attached to the cached quote.
        }
    }

    private synchronized void commit(Market market, Readings data, long revision) {
        if (stateRevision != revision) return;
        try {
            InstrumentState updated = InstrumentState.read(market, live.get(market).json());
            updated.apply(data, System.currentTimeMillis());
            EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
            next.put(market, updated);
            store.write(encodeState(next));
            live.put(market, updated);
            notice = "";
        } catch (IOException | JSONException error) {
            notice = "The latest refresh could not be saved. Previous results are still available.";
        }
    }

    private void loadState(EnumMap<Market, InstrumentState> instruments) {
        live.putAll(instruments);
        lastAttempt = 0;
        for (InstrumentState instrument : instruments.values()) {
            lastAttempt = Math.max(lastAttempt, instrument.checkedAt);
        }
    }

    private static EnumMap<Market, InstrumentState> decodeState(String raw) throws JSONException {
        JSONObject persisted = new JSONObject(raw);
        if (persisted.optInt("version") != STATE_VERSION) {
            throw new JSONException("Unsupported learning state version");
        }
        EnumMap<Market, InstrumentState> instruments = new EnumMap<>(Market.class);
        boolean hasMarket = false;
        for (Market market : Market.values()) {
            if (persisted.has(market.name())) {
                instruments.put(market, InstrumentState.read(market, persisted.getJSONObject(market.name())));
                hasMarket = true;
            } else {
                instruments.put(market, new InstrumentState(market));
            }
        }
        if (!hasMarket) throw new JSONException("Learning state contains no markets");
        return instruments;
    }

    private static String encodeState(EnumMap<Market, InstrumentState> instruments) throws JSONException {
        JSONObject persisted = new JSONObject().put("version", STATE_VERSION);
        for (Market market : Market.values()) persisted.put(market.name(), instruments.get(market).json());
        return persisted.toString();
    }

    public synchronized String snapshot(boolean demo) throws JSONException {
        long now = System.currentTimeMillis();
        if (demo && (sample.isEmpty() || now - demoAt > Market.HOUR)) {
            for (Market market : Market.values()) sample.put(market, Demo.build(market, now));
            demoAt = now;
        }
        JSONArray markets = new JSONArray();
        for (InstrumentState instrument : (demo ? sample : live).values()) {
            markets.put(instrument.view(now));
        }
        return new JSONObject().put("mode", demo ? "demo" : "live").put("now", now)
            .put("checkedAt", demo ? demoAt : lastAttempt).put("markets", markets)
            .put("refreshing", !demo && active != null && !active.isDone()).put("notice", demo ? "" : notice)
            .toString();
    }
}
