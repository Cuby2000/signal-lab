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
    private boolean rebuild;
    private WalkForward walk;
    private WalkForward published;
    private NewsScore previousNews = new NewsScore();

    HistoricalTraining copy() throws JSONException {
        HistoricalTraining copy = new HistoricalTraining();
        copy.read(json());
        return copy;
    }

    void archiveChanged() {
        rebuild = true;
    }

    boolean needed(List<Bar> bars, Horizon horizon) {
        if (bars.size() <= LearningModel.WARMUP + horizon.bars) return false;
        return walk == null || rebuild || olderCoverage(bars, horizon)
            || walk.checkedAt < bars.get(bars.size() - 1).at;
    }

    private boolean olderCoverage(List<Bar> bars, Horizon horizon) {
        return walk != null && walk.caughtUp && bars.get(0).at < walk.oldest
            - (horizon.crypto ? 96 * Market.HOUR : 90 * Market.DAY);
    }

    int replay(Horizon horizon, ReplaySeries series, long now, TrainingProgress batch) throws JSONException {
        if (!needed(series.bars, horizon)) return 0;
        if (walk == null || rebuild || olderCoverage(series.bars, horizon)) {
            // A rebuild has its own evidence. Finish it before replacing a newer published model.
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
                reference++;
                continue;
            }
            learned = learnThrough(series, horizon, learned, reference);
            Bar anchor = series.bars.get(reference);
            NewsTimeline.Signal news = series.newsAt(reference, horizon);
            double[] features = series.inputs(reference, news);
            AdaptiveModel.Guess guess = walk.adaptive.guess(features);
            double legacy = walk.legacy.calibrate(walk.legacy.priceProbability(features), horizon);
            double withNews = walk.legacy.calibrate(walk.legacy.newsProbability(features, 1), horizon);
            double baseline = guess.parts[2];
            boolean evaluate = walk.trials >= WARMUP_CHECKS;
            int target = reference + horizon.bars;
            batch.guess(series, reference, horizon.target(anchor.at), guess.probability, news.count);
            Bar close = series.bars.get(target);
            batch.reveal(close.close, evaluate ? guess.probability : Double.NaN, legacy, baseline);
            if (close.close != anchor.close) {
                boolean up = close.close > anchor.close;
                if (evaluate) {
                    walk.comparison.add(anchor.at, close.at, guess.probability, legacy, baseline, up);
                    if (Math.abs(news.value) >= 0.02) walk.news.add(legacy, withNews, up);
                }
                walk.adaptive.score(guess, up);
                walk.legacy.learnTrial(features, anchor, close, legacy);
            }
            learned = learnThrough(series, horizon, learned, target);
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
            walk.checkedAt = series.bars.get(limit).at;
        }
        if (walk.adaptive.lessons >= WARMUP_CHECKS && (complete || published == null)) {
            published = complete ? walk : WalkForward.read(walk.json());
        }
        examples += count;
        lastCount = count;
        lastAt = now;
        return count;
    }

    private int learnThrough(ReplaySeries series, Horizon horizon, int reference, int through) {
        double importance = 1.0 / horizon.bars;
        for (; reference + horizon.bars <= through; reference++) {
            Bar anchor = series.bars.get(reference);
            walk.learnedThrough = anchor.at;
            if (!series.hasTarget(reference, horizon, through)) continue;
            Bar close = series.bars.get(reference + horizon.bars);
            if (close.close == anchor.close) continue;
            walk.adaptive.learn(series.technicalAt(reference), close.close > anchor.close, importance);
        }
        return reference;
    }

    AdaptiveModel model() {
        return published == null ? null : published.adaptive;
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
            .put("caughtUp", walk != null && walk.caughtUp && walk == published);
    }

    private JSONObject counters() throws JSONException {
        return new JSONObject().put("examples", examples).put("passes", passes)
            .put("lastAt", lastAt).put("lastCount", lastCount);
    }

    JSONObject json() throws JSONException {
        JSONObject data = counters().put("rebuild", rebuild).put("previousNews", previousNews.json());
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
        rebuild = data.optBoolean("rebuild");
        walk = WalkForward.read(data.optJSONObject("walkForward"));
        published = data.optBoolean("publishedCurrent") ? walk : WalkForward.read(data.optJSONObject("published"));
        previousNews.read(data.has("previousNews") ? data.optJSONObject("previousNews") : data.optJSONObject("completedNews"));
        if (previousNews.total == 0) previousNews.read(data.optJSONObject("currentNews"));
    }

    private static final class WalkForward {
        final AdaptiveModel adaptive = new AdaptiveModel();
        LearningModel legacy = new LearningModel();
        final ForecastComparison comparison = new ForecastComparison();
        final NewsScore news = new NewsScore();
        long oldest, cursor, learnedThrough, checkedAt;
        int trials;
        boolean caughtUp;

        JSONObject json() throws JSONException {
            return new JSONObject().put("oldest", oldest).put("cursor", cursor).put("learnedThrough", learnedThrough)
                .put("checkedAt", checkedAt).put("trials", trials).put("caughtUp", caughtUp)
                .put("adaptive", adaptive.json()).put("legacy", legacy.json())
                .put("comparison", comparison.json()).put("news", news.json());
        }

        static WalkForward read(JSONObject data) throws JSONException {
            if (data == null) return null;
            WalkForward state = new WalkForward();
            state.adaptive.read(data.getJSONObject("adaptive"));
            state.legacy = LearningModel.read(data.getJSONObject("legacy"));
            state.comparison.read(data.optJSONObject("comparison"));
            state.news.read(data.optJSONObject("news"));
            state.oldest = data.getLong("oldest");
            state.cursor = data.getLong("cursor");
            state.learnedThrough = data.getLong("learnedThrough");
            state.checkedAt = data.getLong("checkedAt");
            state.trials = data.getInt("trials");
            state.caughtUp = data.getBoolean("caughtUp");
            return state;
        }
    }
}
