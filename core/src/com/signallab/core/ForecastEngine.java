package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import com.signallab.core.Market.Readings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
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
    public static final int MAX_TRAINING_FILE_BYTES = TrainingArchive.MAX_FILE_BYTES;
    public static final int MAX_LEARNING_BACKUP_BYTES = 24 * 1024 * 1024;

    public interface Store {
        String read() throws IOException;
        void write(String value) throws IOException;
    }

    private final Store store;
    private final MarketFeeds feeds = new MarketFeeds();
    private final NewsFeeds newsFeeds = new NewsFeeds();
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final ExecutorService trainer = Executors.newSingleThreadExecutor();
    private final ExecutorService newsWorkers = Executors.newFixedThreadPool(4);
    private final ExecutorService minuteWorkers = Executors.newFixedThreadPool(3);
    private final EnumMap<Market, InstrumentState> live = new EnumMap<>(Market.class);
    private final EnumMap<Market, InstrumentState> sample = new EnumMap<>(Market.class);
    private CompletableFuture<Void> active;
    private CompletableFuture<Void> newsRefresh;
    private CompletableFuture<Void> minuteRefresh;
    private final EnumMap<Market, Long> minuteAttempts = new EnumMap<>(Market.class);
    private CompletableFuture<Void> training;
    // Progress reads use this separate lock so charts can update during an atomic replay.
    private volatile TrainingProgress progress = new TrainingProgress(0, 0);
    private long lastAttempt;
    private long lastQuotePoll;
    private long lastNewsAttempt;
    private long demoAt;
    private long stateRevision;
    private long importRevision;
    private long lastTrainingAttempt;
    private boolean stateReadable = true;
    private String notice = "";
    private String trainingNote = "";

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
        trainingNote = "";
        lastQuotePoll = 0;
        lastNewsAttempt = 0;
        minuteAttempts.clear();
        minuteRefresh = null;
        progress = new TrainingProgress(0, 0);
    }

    public synchronized String exportTrainingData() throws IOException, JSONException {
        if (!stateReadable) throw new IOException("Saved training data is unavailable");
        return TrainingArchive.export(live);
    }

    public synchronized void importTrainingData(String contents) throws IOException, JSONException {
        if (!stateReadable) throw new IOException("Restore saved learning before importing data");
        TrainingArchive.Imported imported = TrainingArchive.parse(contents, System.currentTimeMillis());
        EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
        boolean changed = false;
        for (Market market : Market.values()) {
            if (!imported.regular.containsKey(market) && !imported.minute.containsKey(market)) continue;
            InstrumentState copy = InstrumentState.read(market, live.get(market).json());
            boolean regular = copy.importTraining(imported.regular.getOrDefault(market, Collections.emptyList()), false);
            boolean minute = copy.importTraining(imported.minute.getOrDefault(market, Collections.emptyList()), true);
            if (regular || minute) {
                next.put(market, copy);
                changed = true;
            }
        }
        if (!changed) {
            trainingNote = "These candles are already in the training archive.";
            return;
        }
        store.write(encodeState(next));
        live.putAll(next);
        importRevision++;
        trainingNote = "Historical candles imported.";
    }

    public synchronized CompletableFuture<Void> trainCached(boolean manual) {
        return trainCached(manual, false);
    }

    public synchronized CompletableFuture<Void> trainCached(boolean manual, boolean rebuild) {
        if (!stateReadable) return CompletableFuture.completedFuture(null);
        if (training != null && !training.isDone()) return training;
        long now = System.currentTimeMillis();
        if (!manual && now >= lastTrainingAttempt && now - lastTrainingAttempt < 60_000) {
            return CompletableFuture.completedFuture(null);
        }
        if (!manual && !hasTrainingWork()) return CompletableFuture.completedFuture(null);
        lastTrainingAttempt = now;
        long revision = stateRevision;
        long imported = importRevision;
        trainingNote = "";
        int horizons = 0;
        for (InstrumentState instrument : live.values()) horizons += instrument.horizons.size();
        TrainingProgress batch = new TrainingProgress(now, horizons);
        progress = batch;
        EnumMap<Market, InstrumentState> source = new EnumMap<>(live);
        training = CompletableFuture.runAsync(() -> replay(revision, imported, source, batch, rebuild), trainer);
        return training;
    }

    private boolean hasTrainingWork() {
        for (InstrumentState instrument : live.values()) {
            for (HorizonState state : instrument.horizons.values()) {
                if (state.training.needed(instrument.trainingBars(state.horizon), state.horizon)) return true;
            }
        }
        return false;
    }

    public String trainingProgress() throws JSONException {
        return progress.json();
    }

    private void replay(long revision, long imported, EnumMap<Market, InstrumentState> source,
                        TrainingProgress batch, boolean rebuild) {
        try {
            int examples = 0;
            long now = System.currentTimeMillis();
            EnumMap<Market, EnumMap<Horizon, HistoricalTraining>> results = new EnumMap<>(Market.class);
            for (Market market : Market.values()) {
                InstrumentState instrument = source.get(market);
                ReplaySeries series = null;
                ReplaySeries minuteSeries = null;
                EnumMap<Horizon, HistoricalTraining> updated = new EnumMap<>(Horizon.class);
                for (HorizonState state : instrument.horizons.values()) {
                    batch.focus(market, state.horizon);
                    List<Bar> bars = instrument.trainingBars(state.horizon);
                    String status = state.training.status(bars, state.horizon);
                    if (state.training.needed(bars, state.horizon) || (rebuild && bars.size() > LearningModel.WARMUP + state.horizon.bars)) {
                        if (state.horizon.minute && minuteSeries == null) {
                            minuteSeries = new ReplaySeries(true, true, bars, instrument.timeline);
                        }
                        if (!state.horizon.minute && series == null) {
                            series = new ReplaySeries(market.crypto(), bars, instrument.timeline);
                        }
                        HistoricalTraining copy = state.training.copy();
                        if (rebuild) copy.restart();
                        int windows = 0;
                        while (copy.needed(bars, state.horizon)) {
                            windows += copy.replay(state.horizon, state.horizon.minute ? minuteSeries : series, now, batch);
                        }
                        copy.finishedBatch(windows, batch.currentLessons());
                        examples += windows;
                        status = windows > 0 ? "trained" : copy.status(bars, state.horizon);
                        updated.put(state.horizon, copy);
                    }
                    batch.completedHorizon(status);
                }
                if (!updated.isEmpty()) results.put(market, updated);
            }
            commitTraining(revision, imported, results, examples, batch);
        } catch (Exception error) {
            synchronized (this) {
                if (stateRevision == revision && importRevision == imported) {
                    trainingNote = "The batch could not be saved. Previous learning is available.";
                }
            }
            batch.phase("failed");
        }
    }

    private synchronized void commitTraining(long revision, long imported,
            EnumMap<Market, EnumMap<Horizon, HistoricalTraining>> results, int examples, TrainingProgress batch)
            throws IOException, JSONException {
        if (revision != stateRevision || imported != importRevision) {
            batch.phase("superseded");
            return;
        }
        if (!results.isEmpty()) {
            for (Market market : results.keySet()) {
                for (Horizon horizon : results.get(market).keySet()) {
                    if (!live.get(market).horizons.get(horizon).training.sameArchive(results.get(market).get(horizon))) {
                        trainingNote = "More history arrived during training. The next batch can use it.";
                        batch.phase("superseded");
                        return;
                    }
                }
            }
            batch.phase("saving");
            EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
            for (Market market : results.keySet()) next.put(market, live.get(market).withTraining(results.get(market)));
            store.write(encodeState(next));
            live.putAll(next);
        }
        trainingNote = examples > 0 ? "Last batch learned from " + batch.lessons() + " chart windows."
            : "See Data readiness for the status of each market and horizon.";
        batch.phase(examples > 0 ? "complete" : "empty");
    }

    public synchronized CompletableFuture<Void> refreshMinutes(String symbol) {
        if (!stateReadable) return CompletableFuture.completedFuture(null);
        if (minuteRefresh != null && !minuteRefresh.isDone()) return minuteRefresh;
        long now = System.currentTimeMillis();
        long revision = stateRevision;
        EnumMap<Market, CompletableFuture<List<Bar>>> requests = new EnumMap<>(Market.class);
        for (Market market : Market.values()) {
            if (!market.crypto() || (symbol != null && !market.name().equals(symbol))) continue;
            if (now - minuteAttempts.getOrDefault(market, 0L) < 18_000) continue;
            minuteAttempts.put(market, now);
            List<Bar> cached = live.get(market).minuteBars;
            requests.put(market, CompletableFuture.supplyAsync(() -> {
                try {
                    return feeds.minuteCandles(market, cached, now);
                } catch (Exception unavailable) {
                    return null;
                }
            }, minuteWorkers));
        }
        if (requests.isEmpty()) return CompletableFuture.completedFuture(null);
        minuteRefresh = CompletableFuture.allOf(requests.values().toArray(new CompletableFuture<?>[0]))
            .thenRun(() -> saveMinutes(requests, revision));
        return minuteRefresh;
    }

    private synchronized void saveMinutes(EnumMap<Market, CompletableFuture<List<Bar>>> requests, long revision) {
        if (revision != stateRevision) return;
        EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
        boolean changed = false;
        try {
            long now = System.currentTimeMillis();
            for (Market market : requests.keySet()) {
                InstrumentState prior = live.get(market);
                InstrumentState updated = prior.withMinuteCandles(requests.get(market).join(), now);
                next.put(market, updated);
                changed |= prior.minuteBars != updated.minuteBars;
            }
            if (changed) store.write(encodeState(next));
            live.putAll(next);
        } catch (IOException | JSONException failure) {
            notice = "The latest minute candles could not be saved.";
        }
    }

    public synchronized CompletableFuture<Void> refresh(boolean manual) {
        if (!stateReadable) return CompletableFuture.completedFuture(null);
        CompletableFuture<Void> currentNews = refreshNews(manual);
        if (active != null && !active.isDone()) return active;
        long now = System.currentTimeMillis();
        long minimum = manual ? 20_000 : 12 * 60_000L;
        if (now >= lastAttempt && now - lastAttempt < minimum) return currentNews;
        lastAttempt = now;
        long revision = stateRevision;
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Market market : Market.values()) {
            InstrumentState previous = live.get(market);
            List<Bar> cached = previous.bars;
            int savedCount = previous.trainingBars().size();
            futures.add(CompletableFuture.supplyAsync(() -> feeds.collect(market, cached, savedCount, System.currentTimeMillis()), workers)
                .thenCombine(currentNews, (result, ignored) -> {
                    commit(market, result, revision);
                    return null;
                }));
        }
        active = CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]));
        return active;
    }

    public synchronized void pollQuotes() {
        refreshNews(false);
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

    public synchronized CompletableFuture<Void> refreshNews(boolean manual) {
        if (!stateReadable) return CompletableFuture.completedFuture(null);
        if (newsRefresh != null && !newsRefresh.isDone()) return newsRefresh;
        long now = System.currentTimeMillis();
        if (now >= lastNewsAttempt && now - lastNewsAttempt < (manual ? 20_000 : 55_000)) {
            return CompletableFuture.completedFuture(null);
        }
        lastNewsAttempt = now;
        final long revision = stateRevision;
        CompletableFuture<List<Headline>> primary = newsFeeds.official(now, newsWorkers);
        EnumMap<Market, CompletableFuture<List<Headline>>> batches = new EnumMap<>(Market.class);
        for (Market market : Market.values()) {
            batches.put(market, primary.thenApplyAsync(official -> {
                try {
                    return newsFeeds.collect(market, official, System.currentTimeMillis());
                } catch (Exception unavailable) {
                    return null;
                }
            }, newsWorkers));
        }
        newsRefresh = CompletableFuture.allOf(batches.values().toArray(new CompletableFuture<?>[0]))
            .thenRun(() -> saveNews(batches, revision));
        return newsRefresh;
    }

    private synchronized void saveNews(EnumMap<Market, CompletableFuture<List<Headline>>> batches, long revision) {
        if (revision != stateRevision) return;
        EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
        boolean changed = false;
        long now = System.currentTimeMillis();
        for (Market market : Market.values()) {
            InstrumentState previous = live.get(market);
            List<Headline> items = batches.get(market).join();
            if (items == null) {
                previous.newsUnavailable = true;
                continue;
            }
            InstrumentState updated = previous.withNews(items, now);
            if (previous.sameNews(updated)) {
                previous.newsCheckedAt = now;
                previous.newsUnavailable = false;
            } else {
                changed = true;
                next.put(market, updated);
            }
        }
        if (!changed) return;
        try {
            store.write(encodeState(next));
            live.putAll(next);
        } catch (IOException | JSONException error) {
            notice = "New headlines could not be saved. Previous news is available.";
        }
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
        if (demo && (sample.isEmpty() || now / Market.MINUTE != demoAt / Market.MINUTE)) {
            for (Market market : Market.values()) sample.put(market, Demo.build(market, now));
            demoAt = now;
        }
        JSONArray markets = new JSONArray();
        for (InstrumentState instrument : (demo ? sample : live).values()) {
            markets.put(instrument.view(now));
        }
        return new JSONObject().put("mode", demo ? "demo" : "live").put("now", now)
            .put("checkedAt", demo ? demoAt : lastAttempt).put("markets", markets)
            .put("training", !demo && training != null && !training.isDone())
            .put("minuteRefreshing", !demo && minuteRefresh != null && !minuteRefresh.isDone())
            .put("newsRefreshing", !demo && newsRefresh != null && !newsRefresh.isDone())
            .put("trainingNote", demo ? "" : trainingNote)
            .put("refreshing", !demo && active != null && !active.isDone()).put("notice", demo ? "" : notice)
            .toString();
    }
}
