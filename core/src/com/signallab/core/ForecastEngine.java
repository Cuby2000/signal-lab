package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import com.signallab.core.Market.Readings;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.BufferedInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public final class ForecastEngine {
    private static final int STATE_VERSION = 1;
    public static final int MAX_TRAINING_FILE_BYTES = TrainingArchive.MAX_FILE_BYTES;
    public static final int MAX_LEARNING_BACKUP_BYTES = 64 * 1024 * 1024;

    public interface Store {
        String read() throws IOException;
        void write(String value) throws IOException;
    }

    public interface MarketStore extends Store {
        boolean hasMarkets() throws IOException, JSONException;
        String readMarket(Market market) throws IOException;
        void writeMarkets(Set<Market> markets, MarketEncoder encoder) throws IOException, JSONException;
    }

    public interface MarketEncoder {
        String encode(Market market) throws JSONException;
    }

    private final Store store;
    private final Store paperStore;
    private final Store forwardStore;
    private ForwardTest forward;
    private boolean forwardDirty;
    private boolean forwardReadable = true;
    private PaperPortfolio paper;
    private PaperAudit paperAudit = new PaperAudit();
    private boolean paperAuditDirty;
    private boolean paperDirty;
    private boolean paperReadable = true;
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
    private final EnumMap<Market, Long> paperQuoteAttempts = new EnumMap<>(Market.class);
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
    private boolean partitioned;
    private String notice = "";
    private String trainingNote = "";

    public ForecastEngine(Store store) {
        this(store, null);
    }

    public ForecastEngine(Store store, Store paperStore) {
        this(store, paperStore, null);
    }

    public ForecastEngine(Store store, Store paperStore, Store forwardStore) {
        this.store = store;
        this.paperStore = paperStore;
        this.forwardStore = forwardStore;
        long now = System.currentTimeMillis();
        this.paper = new PaperPortfolio(now);
        this.forward = new ForwardTest(now);
        if (forwardStore != null) {
            try {
                String raw = forwardStore.read();
                if (raw != null && !raw.isEmpty()) forward = ForwardTest.read(new JSONObject(raw));
                else forwardDirty = true;
            } catch (Exception invalid) {
                forwardReadable = false;
            }
        }
        if (paperStore != null) {
            try {
                String raw = paperStore.read();
                if (raw != null && !raw.isEmpty()) paper = PaperPortfolio.read(new JSONObject(raw));
                else paperDirty = true;
            } catch (Exception invalid) {
                paperReadable = false;
            }
        }
        for (Market market : Market.values()) live.put(market, new InstrumentState(market));
        try {
            if (store instanceof MarketStore && ((MarketStore) store).hasMarkets()) {
                MarketStore parts = (MarketStore) store;
                EnumMap<Market, InstrumentState> loaded = new EnumMap<>(Market.class);
                for (Market market : Market.values()) {
                    String raw = parts.readMarket(market);
                    if (raw != null) loaded.put(market, InstrumentState.read(market, new JSONObject(raw)));
                }
                loadState(loaded);
                partitioned = true;
            } else {
                String raw = store.read();
                if (raw != null && !raw.isEmpty()) loadState(decodeState(raw));
            }
        } catch (IOException | JSONException error) {
            stateReadable = false;
            notice = "Saved learning could not be read. Restore a compatible backup to resume learning.";
        }
    }

    public synchronized String paperStatus(boolean demo) throws JSONException {
        if (demo) return new PaperPortfolio(System.currentTimeMillis()).view().put("demo", true).put("audit", paperAudit.view()).toString();
        return paper.view().put("demo", false).put("readable", paperReadable).put("saving", paperDirty)
            .put("audit", paperAudit.view()).put("forward", forwardReadable
                ? forward.view().put("saving", forwardDirty) : new JSONObject().put("readable", false)).toString();
    }

    public synchronized void setPaperEnabled(boolean enabled) throws IOException, JSONException {
        if (!paperReadable) throw new IOException("Saved paper account is unavailable");
        paper.setEnabled(enabled, System.currentTimeMillis());
        paperDirty = true;
        savePaper();
    }

    public synchronized JSONObject latestQualifiedSignal(long after) throws JSONException {
        long now = System.currentTimeMillis();
        Forecast best = null;
        Market market = null;
        Horizon horizon = null;
        for (InstrumentState instrument : live.values()) {
            for (HorizonState state : instrument.horizons.values()) {
                Forecast forecast = state.latest();
                if (forecast == null || forecast.issued <= after || now - forecast.issued > 20 * Market.MINUTE ||
                    forecast.target <= now || "neutral".equals(forecast.signal) || ForecastQuality.confidence(forecast.probability) < 0.60) continue;
                if (best == null || ForecastQuality.confidence(forecast.probability) > ForecastQuality.confidence(best.probability)) {
                    best = forecast;
                    market = instrument.market;
                    horizon = state.horizon;
                }
            }
        }
        return best == null ? null : new JSONObject().put("market", market.name()).put("horizon", horizon.label)
            .put("signal", best.signal).put("confidence", ForecastQuality.confidence(best.probability)).put("issued", best.issued);
    }

    private void savePaper() throws IOException, JSONException {
        if (paperDirty && paperStore != null) paperStore.write(paper.json().toString());
        paperDirty = false;
    }

    private void observeSimulations(long now) {
        if (!stateReadable) return;
        advancePaper(now);
        if (!forwardReadable) return;
        try {
            forwardDirty |= forward.advance(live, now);
            if (forwardDirty && forwardStore != null) forwardStore.write(forward.json().toString());
            forwardDirty = false;
        } catch (IOException | JSONException unavailable) {
            forwardDirty = true;
        }
    }

    private void advancePaper(long now) {
        if (!paperReadable || !stateReadable) return;
        try {
            savePaper();
            paperDirty = paper.advance(live, now, paperAudit::allows);
            savePaper();
        } catch (IOException | JSONException unavailable) {
            paperDirty = true;
        }
    }

    public synchronized String exportLearning() throws IOException, JSONException {
        if (!stateReadable) throw new IOException("Saved learning is unavailable");
        return encodeState(live);
    }

    public synchronized void exportLearning(OutputStream output) throws IOException, JSONException {
        if (!stateReadable) throw new IOException("Saved learning is unavailable");
        try (ZipOutputStream backup = new ZipOutputStream(output)) {
            backup.putNextEntry(new ZipEntry("signal-lab-learning-v1"));
            JSONArray catalog = new JSONArray();
            for (Market market : Market.values()) catalog.put(market.name() + ".json");
            backup.write(catalog.toString().getBytes(StandardCharsets.UTF_8));
            backup.closeEntry();
            for (Market market : Market.values()) {
                backup.putNextEntry(new ZipEntry(market.name() + ".json"));
                backup.write(live.get(market).json().toString().getBytes(StandardCharsets.UTF_8));
                backup.closeEntry();
            }
        }
    }

    public void restoreLearning(InputStream input) throws IOException, JSONException {
        BufferedInputStream buffered = new BufferedInputStream(input);
        buffered.mark(2);
        int first = buffered.read();
        int second = buffered.read();
        buffered.reset();
        if (first != 'P' || second != 'K') {
            restoreLearning(MarketFileStore.readText(buffered, MAX_LEARNING_BACKUP_BYTES));
            return;
        }
        EnumMap<Market, InstrumentState> restored = new EnumMap<>(Market.class);
        try (ZipInputStream zip = new ZipInputStream(buffered)) {
            ZipEntry header = zip.getNextEntry();
            if (header == null || !"signal-lab-learning-v1".equals(header.getName())) {
                throw new IOException("Incompatible learning backup");
            }
            JSONArray markets = new JSONArray(MarketFileStore.readText(zip, 4096));
            Set<Market> expected = EnumSet.noneOf(Market.class);
            for (int i = 0; i < markets.length(); i++) {
                Market market = backupMarket(markets.getString(i));
                if (market == null || !expected.add(market)) throw new IOException("Unexpected market in learning backup");
            }
            ZipEntry entry;
            for (int left = MAX_LEARNING_BACKUP_BYTES; (entry = zip.getNextEntry()) != null;) {
                Market market = backupMarket(entry.getName());
                if (market == null || !expected.remove(market)) throw new IOException("Unexpected market in learning backup");
                String raw = MarketFileStore.readText(zip, Math.min(left, 12 * 1024 * 1024));
                left -= raw.getBytes(StandardCharsets.UTF_8).length;
                restored.put(market, InstrumentState.read(market, new JSONObject(raw)));
            }
            if (!expected.isEmpty()) throw new IOException("Incomplete learning backup");
        }
        if (restored.isEmpty()) throw new IOException("Learning backup contains no markets");
        for (Market market : Market.values()) restored.putIfAbsent(market, new InstrumentState(market));
        restoreStates(restored);
    }

    private static Market backupMarket(String name) {
        for (Market market : Market.values()) {
            if ((market.name() + ".json").equals(name)) return market;
        }
        return null;
    }

    public synchronized void restoreLearning(String backup) throws IOException, JSONException {
        restoreStates(decodeState(backup));
    }

    private synchronized void restoreStates(EnumMap<Market, InstrumentState> restored) throws IOException, JSONException {
        persist(restored, restored.keySet());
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
        Set<Market> changed = EnumSet.noneOf(Market.class);
        for (Market market : Market.values()) {
            if (!imported.regular.containsKey(market) && !imported.minute.containsKey(market) && !imported.daily.containsKey(market)) continue;
            InstrumentState copy = InstrumentState.read(market, live.get(market).json());
            boolean regular = copy.importTraining(imported.regular.getOrDefault(market, Collections.emptyList()), false);
            boolean minute = copy.importTraining(imported.minute.getOrDefault(market, Collections.emptyList()), true);
            boolean daily = copy.importDaily(imported.daily.getOrDefault(market, Collections.emptyList()));
            if (regular || minute || daily) {
                next.put(market, copy);
                changed.add(market);
            }
        }
        if (changed.isEmpty()) {
            trainingNote = "These candles are already in the training archive.";
            return;
        }
        persist(next, changed);
        live.putAll(next);
        importRevision++;
        paperAuditDirty = true;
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
        if (paperAuditDirty) return true;
        for (InstrumentState instrument : live.values()) {
            List<Bar> minutes = instrument.trainingBars(Horizon.ONE_MINUTE);
            for (HorizonState state : instrument.horizons.values()) {
                List<Bar> bars = instrument.trainingBars(state.horizon);
                if (state.training.needed(bars, state.horizon) ||
                    state.training.returnsNeeded(bars, minutes, state.horizon)) return true;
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
            for (Market market : Market.values()) {
                InstrumentState instrument = source.get(market);
                InstrumentState leader = source.get(leaderFor(market));
                Map<Long, ReplaySeries> datasets = new HashMap<>();
                EnumMap<Horizon, HistoricalTraining> updated = new EnumMap<>(Horizon.class);
                List<Bar> minutes = instrument.trainingBars(Horizon.ONE_MINUTE);
                for (HorizonState state : instrument.horizons.values()) {
                    batch.focus(market, state.horizon);
                    List<Bar> bars = instrument.trainingBars(state.horizon);
                    String status = state.training.status(bars, state.horizon);
                    boolean returnsNeeded = state.training.returnsNeeded(bars, minutes, state.horizon);
                    if (returnsNeeded || state.training.needed(bars, state.horizon) || (rebuild && bars.size() > LearningModel.WARMUP + state.horizon.bars)) {
                        ReplaySeries series = datasets.computeIfAbsent(state.horizon.step,
                            step -> new ReplaySeries(step, bars, instrument.timeline, leader.trainingBars(state.horizon)));
                        HistoricalTraining copy = state.training.copy();
                        if (rebuild) copy.restart();
                        if (returnsNeeded) {
                            batch.phase("returns");
                            examples += copy.replayReturns(market, state.horizon, series, minutes, batch);
                            batch.phase("replaying");
                        }
                        int windows = 0;
                        while (copy.needed(bars, state.horizon)) {
                            windows += copy.replay(state.horizon, series, now, batch);
                        }
                        copy.finishedBatch(windows, batch.currentLessons());
                        examples += windows;
                        status = windows > 0 ? "trained" : copy.status(bars, state.horizon);
                        updated.put(state.horizon, copy);
                    }
                    batch.completedHorizon(status);
                }
                if (!updated.isEmpty() && !checkpoint(revision, imported, market, updated, batch)) {
                    batch.phase("superseded");
                    return;
                }
            }
            EnumMap<Market, InstrumentState> snapshot = auditState(revision, imported);
            PaperAudit completed = null;
            if (snapshot != null) {
                batch.phase("paperAudit");
                completed = PaperAudit.run(snapshot);
            }
            finishTraining(revision, imported, examples, batch, completed);
        } catch (Exception error) {
            synchronized (this) {
                if (stateRevision == revision && importRevision == imported) {
                    trainingNote = "Training was interrupted. Completed checkpoints are saved.";
                }
            }
            batch.phase("failed");
        }
    }

    private synchronized boolean checkpoint(long revision, long imported, Market market,
            EnumMap<Horizon, HistoricalTraining> results, TrainingProgress batch)
            throws IOException, JSONException {
        if (revision != stateRevision || imported != importRevision) return false;
        InstrumentState previous = live.get(market);
        results.entrySet().removeIf(entry -> !previous.horizons.get(entry.getKey()).training.sameArchive(entry.getValue()));
        if (results.isEmpty()) return true;
        batch.phase("saving");
        InstrumentState updated = previous.withTraining(results);
        EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
        next.put(market, updated);
        persist(next, EnumSet.of(market));
        live.put(market, updated);
        for (Horizon horizon : results.keySet()) {
            ReturnTraining.Result earlier = previous.horizons.get(horizon).training.returns.verification();
            ReturnTraining.Result later = updated.horizons.get(horizon).training.returns.verification();
            if (later != null && (earlier == null || later.end > earlier.end)) paperAuditDirty = true;
        }
        batch.saved();
        return true;
    }

    private synchronized EnumMap<Market, InstrumentState> auditState(long revision, long imported) {
        return !paperAuditDirty || revision != stateRevision || imported != importRevision ? null : new EnumMap<>(live);
    }

    private synchronized void finishTraining(long revision, long imported, int examples, TrainingProgress batch, PaperAudit completedAudit) {
        if (revision != stateRevision || imported != importRevision) {
            batch.phase("superseded");
            return;
        }
        if (completedAudit != null) {
            paperAudit = completedAudit;
            paperAuditDirty = false;
        }
        trainingNote = examples > 0 ? "Training batch saved."
            : "See Data readiness for the status of each market and horizon.";
        batch.phase(examples > 0 ? "complete" : "empty");
    }

    public synchronized CompletableFuture<Void> refreshMinutes(String symbol) {
        return refreshMinutes(symbol, true);
    }

    public synchronized CompletableFuture<Void> refreshMinutes(String symbol, boolean deep) {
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
                    return feeds.minuteCandles(market, cached, now, deep);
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
        Set<Market> changed = EnumSet.noneOf(Market.class);
        try {
            long now = System.currentTimeMillis();
            for (Market market : requests.keySet()) {
                InstrumentState prior = live.get(market);
                InstrumentState updated = prior.withMinuteCandles(requests.get(market).join(), now, live.get(leaderFor(market)));
                next.put(market, updated);
                if (prior.minuteBars != updated.minuteBars) changed.add(market);
            }
            if (!changed.isEmpty()) persist(next, changed);
            live.putAll(next);
            observeSimulations(now);
            checkSimulationQuotes(requests.keySet(), now, revision);
        } catch (IOException | JSONException failure) {
            notice = "The latest minute candles could not be saved.";
        }
    }

    private void checkSimulationQuotes(Set<Market> markets, long now, long revision) {
        boolean approved = paperReadable && paper.active() && paperAudit.passed();
        if (!approved && !forwardReadable) return;
        for (Market market : markets) {
            InstrumentState instrument = live.get(market);
            if (now - paperQuoteAttempts.getOrDefault(market, 0L) < 15_000) continue;
            for (HorizonState state : instrument.horizons.values()) {
                Forecast forecast = state.latest();
                if (!state.horizon.minute) continue;
                boolean paperNeedsQuote = approved && forecast != null && forecast.paperReturn != null && !forecast.marketSpike &&
                    paperAudit.allows(market, state.horizon, forecast.paperCutoff) &&
                    forecast.target > now && now - forecast.issued <= 2 * Market.MINUTE;
                if (!paperNeedsQuote && (!forwardReadable || !forward.needsQuote(market, state.horizon, now))) continue;
                paperQuoteAttempts.put(market, now);
                CompletableFuture.runAsync(() -> pollQuote(market, instrument.bars, revision), workers);
                break;
            }
        }
    }

    public synchronized CompletableFuture<Void> refresh(boolean manual) {
        return refresh(manual, true);
    }

    public synchronized CompletableFuture<Void> refresh(boolean manual, boolean deep) {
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
            futures.add(CompletableFuture.supplyAsync(() -> feeds.collect(market, cached, previous.dailyBars,
                savedCount, System.currentTimeMillis(), deep), workers).thenAccept(result -> commit(market, result, revision)));
        }
        active = CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0]));
        return CompletableFuture.allOf(active, currentNews);
    }

    public synchronized void pollQuotes() {
        pollQuotes(true);
    }

    public synchronized void pollQuotes(boolean deep) {
        refreshNews(false);
        if (active != null && !active.isDone()) return;
        long now = System.currentTimeMillis();
        if (now - lastAttempt >= 12 * 60_000L) {
            refresh(false, deep);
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
        Set<Market> changed = EnumSet.noneOf(Market.class);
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
                    changed.add(market);
                next.put(market, updated);
            }
        }
        if (changed.isEmpty()) return;
        try {
            persist(next, changed);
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
                    observeSimulations(System.currentTimeMillis());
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
            updated.apply(data, System.currentTimeMillis(), live.get(leaderFor(market)));
            EnumMap<Market, InstrumentState> next = new EnumMap<>(live);
            next.put(market, updated);
            persist(next, EnumSet.of(market));
            live.put(market, updated);
            observeSimulations(System.currentTimeMillis());
            notice = "";
        } catch (IOException | JSONException error) {
            notice = "The latest refresh could not be saved. Previous results are still available.";
        }
    }

    static Market leaderFor(Market market) {
        if (market.crypto()) return market == Market.BTC ? Market.ETH : Market.BTC;
        return market == Market.QQQ ? Market.SPY : Market.QQQ;
    }

    private void persist(EnumMap<Market, InstrumentState> next, Set<Market> changed) throws IOException, JSONException {
        if (store instanceof MarketStore) {
            ((MarketStore) store).writeMarkets(partitioned ? changed : next.keySet(),
                market -> next.get(market).json().toString());
            partitioned = true;
        } else {
            store.write(encodeState(next));
        }
    }

    private void loadState(EnumMap<Market, InstrumentState> instruments) throws JSONException {
        paperAudit = PaperAudit.run(instruments);
        paperAuditDirty = false;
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

    private void updateSample(long now) throws JSONException {
        if (!sample.isEmpty() && now / Market.MINUTE == demoAt / Market.MINUTE) return;
        for (Market market : Market.values()) sample.put(market, Demo.build(market, now));
        demoAt = now;
    }

    public synchronized String savedForecastOutcomes(boolean demo, String keys) throws JSONException {
        if (!demo && !stateReadable) throw new IllegalStateException("Saved forecasts could not be read");
        JSONObject result = new JSONObject();
        if (keys == null || keys.length() > 4096) return result.toString();
        String[] requests = keys.split(",", 51);
        if (requests.length > 50) return result.toString();
        if (demo) updateSample(System.currentTimeMillis());
        EnumMap<Market, InstrumentState> instruments = demo ? sample : live;
        for (String key : requests) {
            String[] fields = key.split(":");
            if (fields.length != 4 || !fields[2].matches("[0-9]{1,16}") || !fields[3].matches("[0-9]{1,16}")) continue;
            Market market;
            try {
                market = Market.valueOf(fields[0]);
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            InstrumentState instrument = instruments.get(market);
            if (instrument == null) continue;
            long reference = Long.parseLong(fields[2]);
            long issued = Long.parseLong(fields[3]);
            for (HorizonState state : instrument.horizons.values()) {
                if (!state.horizon.id.equals(fields[1])) continue;
                for (Forecast forecast : state.forecasts) {
                    if (forecast.reference == reference && forecast.issued == issued) {
                        result.put(key, new JSONObject().put("status", forecast.status).put("actual", forecast.actual));
                        break;
                    }
                }
                break;
            }
        }
        return result.toString();
    }

    public synchronized String snapshot(boolean demo) throws JSONException {
        return snapshot(demo, Market.BTC.name());
    }

    public synchronized String snapshot(boolean demo, String focus) throws JSONException {
        long now = System.currentTimeMillis();
        if (demo) updateSample(now);
        JSONArray markets = new JSONArray();
        for (InstrumentState instrument : (demo ? sample : live).values()) {
            markets.put(instrument.view(now, instrument.market.name().equals(focus)));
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
