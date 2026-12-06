package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

final class HistoricalTraining {
    private static final int BATCH_SIZE = 512;
    private static final int WARMUP_CHECKS = 24;
    private static final int MINIMUM_CHECKS = 36;
    private long examples;
    private int passes;
    private long lastAt;
    private int lastCount;
    private int lastLessons;
    private int archiveRevision;
    private boolean rebuild;
    private WalkForward walk;
    private WalkForward published;
    private int shadowChecks;
    private double shadowCandidateError, shadowChampionError;
    private double shadowDifferenceSquares;
    private JSONObject audit;
    ReturnTraining returns = new ReturnTraining();
    private static final int PROMOTION_CHECKS = 36;
    private static final double PROMOTION_MARGIN = 0.002;
    private NewsScore previousNews = new NewsScore();

    HistoricalTraining copy() throws JSONException {
        HistoricalTraining copy = new HistoricalTraining();
        copy.read(json());
        return copy;
    }

    void archiveChanged() {
        archiveRevision++;
        restart();
    }

    void restart() {
        rebuild = true;
    }

    boolean sameArchive(HistoricalTraining other) {
        return archiveRevision == other.archiveRevision;
    }

    boolean needed(List<Bar> bars, Horizon horizon) {
        if (bars.size() <= LearningModel.WARMUP + horizon.bars) return false;
        return walk == null || rebuild || (audit == null && ForecastAudit.enough(bars.size(), horizon)) || olderCoverage(bars, horizon)
            || walk.checkedAt < bars.get(bars.size() - 1).at;
    }

    boolean returnsNeeded(List<Bar> bars, List<Bar> minute, Horizon horizon) {
        return returns.needed(bars, minute, horizon, archiveRevision);
    }

    int replayReturns(Market market, Horizon horizon, ReplaySeries series, List<Bar> minute, TrainingProgress batch) {
        return returns.update(market, horizon, series, minute, archiveRevision, batch);
    }

    private boolean olderCoverage(List<Bar> bars, Horizon horizon) {
        return walk != null && walk.caughtUp && bars.get(0).at < walk.oldest
            - (horizon.minute ? 4 * Market.HOUR : horizon.daily ? 60 * Market.DAY :
                horizon.crypto ? 96 * Market.HOUR : 90 * Market.DAY);
    }

    int replay(Horizon horizon, ReplaySeries series, long now, TrainingProgress batch) throws JSONException {
        if (!needed(series.bars, horizon)) return 0;
        if (audit == null && ForecastAudit.enough(series.bars.size(), horizon)) {
            batch.phase("auditing");
            audit = ForecastAudit.run(series, horizon);
            batch.phase("replaying");
        }
        if (walk == null || rebuild || olderCoverage(series.bars, horizon)) {
            // A rebuild has its own evidence. Finish it before replacing a newer published model.
            shadowChecks = 0;
            shadowCandidateError = shadowChampionError = 0;
            shadowDifferenceSquares = 0;
            walk = new WalkForward();
            walk.oldest = series.bars.get(0).at;
            rebuild = false;
        }
        int limit = series.bars.size() - 1;
        int reference = Math.max(LearningModel.WARMUP, series.atOrAfter(walk.cursor));
        int learned = Math.max(LearningModel.WARMUP, series.atOrAfter(walk.learnedThrough + 1));
        int count = 0;
        while (reference + horizon.bars <= limit && count < BATCH_SIZE) {
            if (!series.hasTarget(reference, horizon, limit)) {
                walk.skipped++;
                batch.skipped();
                reference++;
                continue;
            }
            learned = learnThrough(series, horizon, learned, reference, batch);
            Bar anchor = series.bars.get(reference);
            NewsTimeline.Signal news = series.newsAt(reference, horizon);
            double[] features = series.inputs(reference, news);
            AdaptiveModel.Guess guess = walk.adaptive.guess(features);
            double legacy = walk.legacy.calibrate(walk.legacy.priceProbability(features), horizon);
            double withNews = walk.legacy.calibrate(walk.legacy.newsProbability(features, 1), horizon);
            double baseline = guess.parts[2];
            double call = (guess.probability + legacy) / 2;
            double estimate = walk.legacy.estimateClose(anchor.close, call);
            double[] range = walk.quality.interval(estimate);
            boolean evaluate = walk.trials >= WARMUP_CHECKS;
            int target = reference + horizon.bars;
            batch.guess(series, reference, horizon.target(anchor.at), guess, features, news.count);
            Bar close = series.bars.get(target);
            if (evaluate) walk.quality.add(anchor.at, close.at, call, estimate, anchor.close, close.close,
                range == null ? Double.NaN : range[0], range == null ? Double.NaN : range[1]);
            batch.reveal(close.close, evaluate ? guess.probability : Double.NaN, legacy, baseline);
            if (close.close != anchor.close) {
                boolean up = close.close > anchor.close;
                // A rebuilt candidate and the frozen incumbent are compared only on
                // outcomes beyond the incumbent's last observed candle.
                if (evaluate && published != null && walk != published && anchor.at >= Math.max(published.checkedAt, published.cursor)) {
                    double actual = up ? 1 : 0;
                    double challenger = guess.probability - actual;
                    double champion = published.adaptive.guess(features).probability - actual;
                    shadowCandidateError += challenger * challenger;
                    shadowChampionError += champion * champion;
                    double improvement = champion * champion - challenger * challenger;
                    shadowDifferenceSquares += improvement * improvement;
                    shadowChecks++;
                }
                if (evaluate) {
                    walk.comparison.add(anchor.at, close.at, guess.probability, legacy, baseline, up);
                    if (LearningModel.hasNews(features)) walk.news.add(legacy, withNews, up);
                }
                walk.adaptive.score(guess, up);
                walk.legacy.learnTrial(features, anchor, close, legacy);
            }
            learned = learnThrough(series, horizon, learned, target, batch);
            batch.updated(walk.adaptive.guess(features).probability);
            walk.cursor = close.at;
            walk.trials++;
            reference = target;
            count++;
        }
        boolean complete = reference + horizon.bars > limit;
        if (complete) {
            // Preserve the cutoff of the next guess across batches and app restarts.
            walk.cursor = Math.max(walk.cursor, series.bars.get(reference).at);
            if (!walk.caughtUp && walk.trials > 0) passes++;
            walk.caughtUp = true;
            walk.tailReady = series.continuousAtEnd();
            walk.checkedAt = series.bars.get(limit).at;
        }
        if (complete && walk.adaptive.lessons >= WARMUP_CHECKS) {
            if (published == null || walk == published || promotionSupported()) {
                published = walk;
            }
        }
        examples += count;
        lastCount = count;
        lastAt = now;
        return count;
    }

    private boolean promotionSupported() {
        if (shadowChecks < PROMOTION_CHECKS) return false;
        double mean = (shadowChampionError - shadowCandidateError) / shadowChecks;
        double variance = Math.max(0, shadowDifferenceSquares / shadowChecks - mean * mean);
        return mean - 1.282 * Math.sqrt(variance / (shadowChecks - 1)) >= PROMOTION_MARGIN;
    }

    private int learnThrough(ReplaySeries series, Horizon horizon, int reference, int through, TrainingProgress batch) {
        double importance = 1.0 / horizon.bars;
        int count = 0;
        for (; reference + horizon.bars <= through; reference++) {
            Bar anchor = series.bars.get(reference);
            walk.learnedThrough = anchor.at;
            if (!series.hasTarget(reference, horizon, through)) continue;
            Bar close = series.bars.get(reference + horizon.bars);
            if (close.close == anchor.close) continue;
            walk.adaptive.learn(series.technicalAt(reference), close.close > anchor.close, importance);
            walk.lastUsed = anchor.at;
            count++;
        }
        batch.trained(count);
        return reference;
    }

    void finishedBatch(int windows, int lessons) {
        lastCount = windows;
        lastLessons = lessons;
    }

    JSONObject coverage(List<Bar> bars, Horizon horizon) throws JSONException {
        return new JSONObject().put("candles", bars.size())
            .put("earliest", bars.isEmpty() ? 0 : bars.get(0).at)
            .put("latest", bars.isEmpty() ? 0 : bars.get(bars.size() - 1).at)
            .put("trainedThrough", walk == null ? 0 : walk.lastUsed)
            .put("skipped", walk == null ? 0 : walk.skipped)
            .put("status", status(bars, horizon));
    }

    String status(List<Bar> bars, Horizon horizon) {
        if (bars.size() <= LearningModel.WARMUP + horizon.bars) return "insufficient";
        if (needed(bars, horizon)) return "ready";
        if (walk.trials == 0 || !walk.tailReady) return "gaps";
        if (walk.adaptive.lessons == 0) return "flat";
        return "caught-up";
    }

    AdaptiveModel model() {
        return published == null ? null : published.adaptive;
    }

    long modelThrough() {
        return published == null ? 0 : Math.max(published.checkedAt, published.cursor);
    }

    ForecastQuality quality() {
        if (published != null && published.quality.count() > 0) return published.quality;
        return walk == null ? null : walk.quality;
    }

    JSONObject qualityView() throws JSONException {
        ForecastQuality history = quality();
        return new JSONObject().put("historical", history == null ? new ForecastQuality().view() : history.view())
            .put("audit", audit == null ? JSONObject.NULL : audit).put("returns", returns.json());
    }

    ForecastComparison.Preference preference(ForecastComparison live) {
        if (published == null) return ForecastComparison.Preference.ORIGINAL;
        if (live.total >= 12) return live.preference(12, 0.8);
        return published.comparison.preference(MINIMUM_CHECKS, 0.60);
    }

    JSONObject comparison() throws JSONException {
        return published == null ? new ForecastComparison().view() : published.comparison.view();
    }

    JSONObject newsComparison() throws JSONException {
        return (published == null || published.news.total == 0 ? previousNews : published.news).json();
    }

    JSONObject view() throws JSONException {
        return counters().put("uniqueLessons", published != null ? published.adaptive.lessons : 0)
            .put("caughtUp", walk != null && walk.caughtUp)
            .put("candidatePending", published != null && walk != published)
            .put("shadowChecks", shadowChecks)
            .put("candidateBrier", shadowChecks == 0 ? JSONObject.NULL : shadowCandidateError / shadowChecks)
            .put("championBrier", shadowChecks == 0 ? JSONObject.NULL : shadowChampionError / shadowChecks);
    }

    private JSONObject counters() throws JSONException {
        return new JSONObject().put("examples", examples).put("passes", passes)
            .put("lastAt", lastAt).put("lastCount", lastCount).put("lastLessons", lastLessons);
    }

    JSONObject json() throws JSONException {
        JSONObject data = counters().put("rebuild", rebuild).put("archiveRevision", archiveRevision)
            .put("previousNews", previousNews.json())
            .put("shadowChecks", shadowChecks).put("shadowCandidateError", shadowCandidateError)
            .put("shadowChampionError", shadowChampionError).put("shadowDifferenceSquares", shadowDifferenceSquares)
            .put("audit", audit == null ? JSONObject.NULL : audit).put("returns", returns.json());
        if (walk != null) data.put("walkForward", walk.json());
        if (published != null) {
            if (walk == published) data.put("publishedCurrent", true);
            else data.put("published", published.json());
        }
        return data;
    }

    void read(JSONObject data) throws JSONException {
        if (data == null) return;
        examples = data.optLong("examples");
        passes = data.optInt("passes");
        lastAt = data.optLong("lastAt");
        lastCount = data.optInt("lastCount");
        lastLessons = data.optInt("lastLessons");
        rebuild = data.optBoolean("rebuild");
        shadowChecks = data.optInt("shadowChecks");
        shadowCandidateError = data.optDouble("shadowCandidateError", 0);
        shadowChampionError = data.optDouble("shadowChampionError", 0);
        shadowDifferenceSquares = data.optDouble("shadowDifferenceSquares", shadowChecks * 0.02);
        audit = data.optJSONObject("audit");
        returns = ReturnTraining.read(data.optJSONObject("returns"));
        archiveRevision = data.optInt("archiveRevision");
        JSONObject previousWalk = data.optJSONObject("walkForward");
        walk = WalkForward.read(previousWalk);
        published = data.optBoolean("publishedCurrent") ? walk : WalkForward.read(data.optJSONObject("published"));
        if (previousWalk != null && !previousWalk.has("quality")) rebuild = true;
        previousNews.read(data.has("previousNews") ? data.optJSONObject("previousNews") : data.optJSONObject("completedNews"));
        if (previousNews.total == 0) previousNews.read(data.optJSONObject("currentNews"));
    }

    private static final class WalkForward {
        final AdaptiveModel adaptive = new AdaptiveModel();
        LearningModel legacy = new LearningModel();
        final ForecastComparison comparison = new ForecastComparison();
        final NewsScore news = new NewsScore();
        final ForecastQuality quality = new ForecastQuality();
        long oldest, cursor, learnedThrough, checkedAt, lastUsed;
        int trials, skipped;
        boolean caughtUp, tailReady;

        JSONObject json() throws JSONException {
            return new JSONObject().put("oldest", oldest).put("cursor", cursor).put("learnedThrough", learnedThrough)
                .put("checkedAt", checkedAt).put("lastUsed", lastUsed).put("trials", trials).put("skipped", skipped)
                .put("caughtUp", caughtUp).put("tailReady", tailReady)
                .put("adaptive", adaptive.json()).put("legacy", legacy.json())
                .put("comparison", comparison.json()).put("news", news.json()).put("quality", quality.json());
        }

        static WalkForward read(JSONObject data) throws JSONException {
            if (data == null) return null;
            WalkForward state = new WalkForward();
            state.adaptive.read(data.getJSONObject("adaptive"));
            state.legacy = LearningModel.read(data.getJSONObject("legacy"));
            state.comparison.read(data.optJSONObject("comparison"));
            state.news.read(data.optJSONObject("news"));
            state.quality.read(data.optJSONObject("quality"));
            state.oldest = data.getLong("oldest");
            state.cursor = data.getLong("cursor");
            state.learnedThrough = data.getLong("learnedThrough");
            state.checkedAt = data.getLong("checkedAt");
            state.lastUsed = data.optLong("lastUsed", state.adaptive.lessons > 0 ? state.learnedThrough : 0);
            state.trials = data.getInt("trials");
            state.skipped = data.optInt("skipped");
            state.caughtUp = data.getBoolean("caughtUp");
            state.tailReady = data.optBoolean("tailReady", true);
            return state;
        }
    }
}
