package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LearningModel {
    static final int WARMUP = 30;
    static final String[] SIGNALS = {
        "Price momentum", "Trend", "Relative strength", "Volume pressure", "Trading range", "News sentiment",
        "Economic release activity"
    };
    static final int NEWS = 6;
    static final int EVENT = 7;
    static final int VOLATILITY = 8;
    static final int RELATIVE_VOLUME = 9;
    static final int LEADER = 10;
    static final int FEATURE_COUNT = 11;
    final double[] weights = new double[SIGNALS.length + 1];
    final double[] squaredGradient = new double[weights.length];
    final Score validation = new Score();
    final Score resolved = new Score();
    final NewsScore newsScore = new NewsScore();
    int baselineSamples;
    int moveSamples;
    double typicalMove;
    int priceSamples;
    double priceError;
    double recentError;
    double recentWeight;
    private long liveThrough;

    LearningModel() {
        weights[NEWS] = 0.25;
        for (int i = 0; i < squaredGradient.length; i++) squaredGradient[i] = 1;
    }

    static LearningModel fit(Horizon horizon, List<Bar> bars, int limit, NewsTimeline news) {
        return fit(horizon, new ReplaySeries(horizon.step, bars, news), limit);
    }

    static LearningModel fit(Horizon horizon, ReplaySeries series, int limit) {
        LearningModel model = new LearningModel();
        for (int i = WARMUP; i + horizon.bars <= limit; i++) {
            if (!series.hasTarget(i, horizon, limit)) continue;
            Bar anchor = series.bars.get(i);
            double[] features = series.inputs(i, series.newsAt(i, horizon));
            double raw = model.priceProbability(features);
            Bar target = series.bars.get(i + horizon.bars);
            model.observeMove(anchor.close, target.close);
            if (target.close != anchor.close) {
                boolean up = target.close > anchor.close;
                if (model.baselineSamples >= 12) model.validation.add(model.calibrate(raw, horizon), up);
                model.update(features, up, 1, false, 1);
                model.baselineSamples++;
            }
            i += horizon.bars - 1;
        }
        return model;
    }

    void seedMoves(Horizon horizon, List<Bar> bars, int limit) {
        for (int i = WARMUP; i + horizon.bars <= limit; i += horizon.bars) {
            Bar anchor = bars.get(i);
            Bar target = bars.get(i + horizon.bars);
            if (horizon.target(anchor.at) == target.at) observeMove(anchor.close, target.close);
        }
    }

    private void observeMove(double reference, double close) {
        double magnitude = Math.min(0.35, Math.abs(Math.log(close / reference)));
        moveSamples++;
        typicalMove += (magnitude - typicalMove) / Math.min(moveSamples, 24);
    }

    double estimateClose(double reference, double probability) {
        if (moveSamples == 0) return Double.NaN;
        return reference * Math.exp((2 * probability - 1) * typicalMove);
    }

    void observeClose(Forecast forecast, double close) {
        observeMove(forecast.price, close);
        if (Double.isFinite(forecast.estimate)) {
            priceSamples++;
            priceError += Math.abs(forecast.estimate - close) / close;
        }
    }

    static double[] inputs(List<Bar> bars, int i, double headlineSignal) {
        return inputs(bars, i, headlineSignal, false);
    }

    static double[] inputs(List<Bar> bars, int i, double headlineSignal, boolean minute) {
        Bar current = bars.get(i);
        double variance = 0, recentVariance = 0;
        double gains = 0;
        double losses = 0;
        double min = current.low;
        double max = current.high;
        double volume = 0;
        double shortMean = bars.get(i - 28).close;
        double longMean = shortMean;
        for (int j = i - 27; j <= i; j++) {
            Bar now = bars.get(j);
            Bar prev = bars.get(j - 1);
            shortMean += (now.close - shortMean) * (2.0 / 9);
            longMean += (now.close - longMean) * (2.0 / 25);
            if (j > i - 20) {
                double ret = Math.log(now.close / prev.close);
                variance += ret * ret;
                if (j > i - 5) recentVariance += ret * ret;
                min = Math.min(min, now.low);
                max = Math.max(max, now.high);
                if (j < i) volume += now.volume;
                if (j > i - 14) {
                    gains += Math.max(0, ret);
                    losses += Math.max(0, -ret);
                }
            }
        }
        double vol = Math.max(minute ? 0.00005 : 0.0005, Math.sqrt(variance / 20));
        double momentum = Math.log(current.close / bars.get(i - 4).close) / (3 * vol);
        double trend = Math.log(shortMean / longMean) / (3 * vol);
        double strength = (gains - losses) / Math.max(1e-8, gains + losses);
        double pressure = (current.close - current.open) / (current.close * vol);
        pressure *= Math.sqrt(Math.min(5.0, current.volume / Math.max(1e-8, volume / 19)));
        double range = 2 * (current.close - min) / Math.max(1e-8, max - min) - 1;
        return new double[] { 1, Math.tanh(momentum), Math.tanh(trend), strength,
            Math.tanh(pressure), Math.max(-1, Math.min(1, range)), headlineSignal, 0,
            Math.tanh(Math.log(Math.max(1e-10, Math.sqrt(recentVariance / 5)) / vol)),
            volume > 0 ? Math.tanh(Math.log(Math.max(1e-8, current.volume / (volume / 19)))) : 0, 0 };
    }

    private double priceLogit(double[] features) {
        double logit = 0;
        for (int i = 0; i < NEWS; i++) logit += weights[i] * features[i];
        return logit;
    }

    private static double probability(double logit) {
        return 1 / (1 + Math.exp(-logit));
    }

    double priceProbability(double[] features) {
        return probability(priceLogit(features));
    }

    double newsProbability(double[] features, double influence) {
        return probability(priceLogit(features) + influence
            * (weights[NEWS] * features[NEWS] + weights[EVENT] * features[EVENT]));
    }

    static boolean hasNews(double[] features) {
        return Math.abs(features[NEWS]) >= 0.02 || features[EVENT] >= 0.02;
    }

    double calibrate(double probability, Horizon horizon) {
        return 0.5 + (probability - 0.5) * confidenceWeight(horizon);
    }

    double confidenceWeight(Horizon horizon) {
        // Consecutive forecasts at longer horizons share much of the same price window.
        double liveWeight = 2.0 / horizon.bars;
        double count = validation.total + resolved.total * liveWeight;
        double error = (validation.error + resolved.error * liveWeight + 3) / (count + 12);
        double recentShare = 0.6 * recentWeight / (recentWeight + 6);
        if (recentWeight > 0) error += recentShare * (recentError / recentWeight - error);
        double skill = Math.max(0, 1 - error / 0.25);
        return (0.26 + 0.74 * Math.sqrt(skill)) * count / (count + 14);
    }

    void learn(Forecast forecast, boolean up) {
        resolved.add(forecast.probability, up);
        long duration = forecast.target - forecast.reference;
        long unseen = forecast.target - Math.max(liveThrough, forecast.reference);
        liveThrough = Math.max(liveThrough, forecast.target);
        double importance = duration > 0 ? Math.max(0, (double) unseen / duration) : 0;
        double delta = forecast.probability - (up ? 1 : 0);
        double memory = Math.pow(0.93, importance);
        recentError = memory * recentError + importance * delta * delta;
        recentWeight = memory * recentWeight + importance;
        if (Double.isFinite(forecast.priceOnly) && Double.isFinite(forecast.withNews)) {
            newsScore.add(forecast.priceOnly, forecast.withNews, up);
        }
        if (importance > 0) update(forecast.features, up, 1.6, true, importance);
    }

    void learnTrial(double[] features, Bar reference, Bar outcome, double predicted) {
        observeMove(reference.close, outcome.close);
        if (outcome.close == reference.close) return;
        boolean up = outcome.close > reference.close;
        validation.add(predicted, up);
        update(features, up, 1, false, 1);
        baselineSamples++;
    }

    private void update(double[] features, boolean up, double rate, boolean live, double importance) {
        double target = up ? 1 : 0;
        double priceResidual = target - priceProbability(features);
        double newsResidual = target - newsProbability(features, 1);
        for (int i = 0; i < NEWS; i++) {
            updateWeight(i, features[i], priceResidual, rate, live, importance);
        }
        if (Math.abs(features[NEWS]) >= 0.02) updateWeight(NEWS, features[NEWS], newsResidual, rate, live, importance);
        if (features[EVENT] >= 0.02) updateWeight(EVENT, features[EVENT], newsResidual, rate, live, importance);
    }

    private void updateWeight(int index, double feature, double residual, double rate, boolean live, double importance) {
        double gradient = rate * (residual * feature - 0.012 * weights[index]);
        double memory = live ? Math.pow(0.985, importance) : 1;
        squaredGradient[index] = Math.max(1, memory * squaredGradient[index] + importance * gradient * gradient);
        weights[index] = Math.max(-8, Math.min(8, weights[index] + 0.65 * importance * gradient / Math.sqrt(squaredGradient[index])));
    }

    double[] contributions(double[] features, double influence) {
        double[] drivers = new double[SIGNALS.length];
        for (int i = 0; i < drivers.length; i++) {
            drivers[i] = weights[i + 1] * features[i + 1];
        }
        drivers[NEWS - 1] *= influence;
        drivers[EVENT - 1] *= influence;
        return drivers;
    }

    JSONObject stats() throws JSONException {
        return new JSONObject().put("baselineSamples", baselineSamples)
            .put("validation", validation.json()).put("resolved", resolved.json())
            .put("newsScore", newsScore.json())
            .put("moveSamples", moveSamples).put("typicalMove", typicalMove)
            .put("priceSamples", priceSamples).put("priceError", priceError);
    }

    JSONObject json() throws JSONException {
        return stats().put("weights", vector(weights)).put("gradient", vector(squaredGradient))
            .put("recentError", recentError).put("recentWeight", recentWeight).put("liveThrough", liveThrough);
    }

    static LearningModel read(JSONObject object) throws JSONException {
        LearningModel model = new LearningModel();
        double[] weights = vector(object.getJSONArray("weights"));
        double[] gradient = vector(object.getJSONArray("gradient"));
        if (weights.length != gradient.length || (weights.length != model.weights.length && weights.length != EVENT)) {
            throw new JSONException("Unsupported model dimensions");
        }
        System.arraycopy(weights, 0, model.weights, 0, weights.length);
        System.arraycopy(gradient, 0, model.squaredGradient, 0, gradient.length);
        model.baselineSamples = object.getInt("baselineSamples");
        model.moveSamples = object.optInt("moveSamples");
        model.typicalMove = object.optDouble("typicalMove", 0);
        model.priceSamples = object.optInt("priceSamples");
        model.priceError = object.optDouble("priceError", 0);
        model.recentError = object.optDouble("recentError", 0);
        model.recentWeight = object.optDouble("recentWeight", 0);
        model.liveThrough = object.optLong("liveThrough");
        model.validation.read(object.getJSONObject("validation"));
        model.resolved.read(object.getJSONObject("resolved"));
        model.newsScore.read(object.optJSONObject("newsScore"));
        return model;
    }

    static JSONArray vector(double[] data) throws JSONException {
        JSONArray result = new JSONArray();
        for (double value : data) result.put(value);
        return result;
    }

    static double[] vector(JSONArray array) throws JSONException {
        double[] values = new double[array.length()];
        for (int i = 0; i < values.length; i++) values[i] = array.getDouble(i);
        return values;
    }

    static final class Score {
        int total, hits;
        double error;

        void add(double probability, boolean up) {
            total++;
            if ((probability >= 0.5) == up) hits++;
            double delta = probability - (up ? 1 : 0);
            error += delta * delta;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("total", total).put("hits", hits).put("error", error);
        }

        void read(JSONObject value) throws JSONException {
            total = value.getInt("total");
            hits = value.getInt("hits");
            error = value.getDouble("error");
        }
    }
}
