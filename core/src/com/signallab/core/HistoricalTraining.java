package com.signallab.core;

import com.signallab.core.Market.Bar;
import org.json.JSONException;
import org.json.JSONObject;

final class HistoricalTraining {
    private static final int BATCH_SIZE = 24;
    private static final int RECENT_WINDOWS = 96;
    private static final int HOLDOUT_BARS = 5;
    long cursor;
    long examples;
    int passes;
    long lastAt;
    int lastCount;
    private LearningModel earlierModel;
    private NewsScore currentNews = new NewsScore();
    private NewsScore completedNews = new NewsScore();

    int replay(HorizonState state, ReplaySeries series, long now, TrainingProgress batch) {
        Horizon horizon = state.horizon;
        int limit = series.bars.size() - 1 - HOLDOUT_BARS;
        int start = Math.max(LearningModel.WARMUP, limit - RECENT_WINDOWS * horizon.bars);
        if (limit < start + horizon.bars) return 0;

        int reference = start;
        while (earlierModel != null && reference <= limit && series.bars.get(reference).at < cursor) reference++;
        while (reference + horizon.bars <= limit && !series.hasTarget(reference, horizon, limit)) reference++;
        if (reference + horizon.bars > limit) {
            completePass();
            reference = start;
            while (reference + horizon.bars <= limit && !series.hasTarget(reference, horizon, limit)) reference++;
        }
        if (reference + horizon.bars > limit) return 0;

        if (earlierModel == null) earlierModel = LearningModel.fit(horizon, series, reference);
        if (state.model == null || (state.model.baselineSamples == 0 && state.model.resolved.total == 0)) {
            state.model = LearningModel.fit(horizon, series, limit);
        }
        int count = 0;
        for (; reference + horizon.bars <= limit && count < BATCH_SIZE; reference++) {
            if (!series.hasTarget(reference, horizon, limit)) continue;
            Bar anchor = series.bars.get(reference);
            long target = horizon.target(anchor.at);
            NewsTimeline.Signal news = series.newsAt(reference, horizon);
            double[] features = series.inputs(reference, news);
            double priceOnly = earlierModel.calibrate(earlierModel.priceProbability(features), horizon);
            boolean hasNews = Math.abs(news.value) >= 0.02;
            double withNews = hasNews ? earlierModel.calibrate(earlierModel.newsProbability(features, 1), horizon) : priceOnly;

            batch.guess(series.graphThrough(reference), anchor.at, anchor.close, target, withNews, news.count);
            Bar outcome = series.bars.get(reference + horizon.bars);
            boolean moved = outcome.close != anchor.close;
            boolean up = outcome.close > anchor.close;
            double error = withNews - (up ? 1 : 0);
            batch.reveal(outcome.close, moved ? error * error : Double.NaN);
            if (moved && hasNews) currentNews.add(priceOnly, withNews, up);
            earlierModel.learnTrial(features, anchor, outcome, withNews);
            if (moved) state.model.replay(features, up);
            cursor = target;
            count++;
            // The revealed close must be available before making the next trial.
            reference += horizon.bars - 1;
        }
        if (reference + horizon.bars > limit) completePass();
        examples += count;
        lastCount = count;
        lastAt = now;
        return count;
    }

    private void completePass() {
        if (earlierModel != null) {
            passes++;
            completedNews = currentNews;
            currentNews = new NewsScore();
        }
        earlierModel = null;
        cursor = 0;
    }

    JSONObject newsComparison() throws JSONException {
        return (currentNews.total > 0 ? currentNews : completedNews).json();
    }

    JSONObject json() throws JSONException {
        JSONObject data = new JSONObject().put("cursor", cursor).put("examples", examples)
            .put("passes", passes).put("lastAt", lastAt).put("lastCount", lastCount)
            .put("currentNews", currentNews.json()).put("completedNews", completedNews.json());
        return earlierModel == null ? data : data.put("earlierModel", earlierModel.json());
    }

    void read(JSONObject data) throws JSONException {
        if (data == null) return;
        JSONObject saved = data.optJSONObject("earlierModel");
        if (saved != null) {
            earlierModel = LearningModel.read(saved);
            cursor = data.optLong("cursor");
        }
        examples = data.optLong("examples");
        passes = data.optInt("passes");
        lastAt = data.optLong("lastAt");
        lastCount = data.optInt("lastCount");
        currentNews.read(data.optJSONObject("currentNews"));
        completedNews.read(data.optJSONObject("completedNews"));
    }
}
