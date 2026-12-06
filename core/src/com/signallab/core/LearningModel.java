package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class LearningModel {
    static final int WARMUP = 30;
    static final String[] SIGNALS = {
        "Price momentum", "Trend", "Relative strength", "Volume pressure", "Trading range", "News sentiment"
    };
    final double[] weights = new double[SIGNALS.length + 1];
    final double[] squaredGradient = new double[weights.length];
    final Score validation = new Score();
    final Score resolved = new Score();
    int baselineSamples;
    int moveSamples;
    double typicalMove;
    int priceSamples;
    double priceError;
    double recentError;
    double recentWeight;

    LearningModel() {
        weights[weights.length - 1] = 0.25;
        for (int i = 0; i < squaredGradient.length; i++) squaredGradient[i] = 1;
    }

    static LearningModel fit(Horizon horizon, List<Bar> bars, int limit) {
        LearningModel model = new LearningModel();
        for (int i = WARMUP; i + horizon.bars <= limit; i += horizon.bars) {
            Bar anchor = bars.get(i);
            Bar target = bars.get(i + horizon.bars);
            if (horizon.target(anchor.at) != target.at) continue;
            model.observeMove(anchor.close, target.close);
            if (target.close == anchor.close) continue;
            double[] features = inputs(bars, i, 0);
            double raw = model.raw(features);
            boolean up = target.close > anchor.close;
            if (model.baselineSamples >= 12) model.validation.add(model.calibrate(raw, horizon), up);
            model.update(features, raw, up);
            model.baselineSamples++;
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
        Bar current = bars.get(i);
        double variance = 0;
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
                min = Math.min(min, now.low);
                max = Math.max(max, now.high);
                if (j < i) volume += now.volume;
                if (j > i - 14) {
                    gains += Math.max(0, ret);
                    losses += Math.max(0, -ret);
                }
            }
        }
        double vol = Math.max(0.0005, Math.sqrt(variance / 20));
        double momentum = Math.log(current.close / bars.get(i - 4).close) / (3 * vol);
        double trend = Math.log(shortMean / longMean) / (3 * vol);
        double strength = (gains - losses) / Math.max(1e-8, gains + losses);
        double pressure = (current.close - current.open) / (current.close * vol);
        pressure *= Math.sqrt(Math.min(5.0, current.volume / Math.max(1e-8, volume / 19)));
        double range = 2 * (current.close - min) / Math.max(1e-8, max - min) - 1;
        return new double[] { 1, Math.tanh(momentum), Math.tanh(trend), strength,
            Math.tanh(pressure), Math.max(-1, Math.min(1, range)), headlineSignal };
    }

    double raw(double[] features) {
        double logit = 0;
        for (int i = 0; i < weights.length; i++) logit += weights[i] * features[i];
        return 1 / (1 + Math.exp(-logit));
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
        double delta = forecast.probability - (up ? 1 : 0);
        recentError = 0.93 * recentError + delta * delta;
        recentWeight = 0.93 * recentWeight + 1;
        update(forecast.features, raw(forecast.features), up, 1.6);
    }

    private void update(double[] features, double probability, boolean up) {
        update(features, probability, up, 1.0);
    }

    double replay(double[] features, boolean up, Horizon horizon) {
        double raw = raw(features);
        double error = calibrate(raw, horizon) - (up ? 1 : 0);
        update(features, raw, up, 0.08);
        return error * error;
    }

    private void update(double[] features, double probability, boolean up, double rate) {
        double residual = (up ? 1 : 0) - probability;
        for (int i = 0; i < weights.length; i++) {
            double gradient = rate * (residual * features[i] - 0.012 * weights[i]);
            squaredGradient[i] += gradient * gradient;
            weights[i] += 0.65 * gradient / Math.sqrt(squaredGradient[i]);
        }
    }

    double[] contributions(double[] features) {
        double[] drivers = new double[SIGNALS.length];
        for (int i = 0; i < drivers.length; i++) drivers[i] = weights[i + 1] * features[i + 1];
        return drivers;
    }

    JSONObject stats() throws JSONException {
        return new JSONObject().put("baselineSamples", baselineSamples)
            .put("validation", validation.json()).put("resolved", resolved.json())
            .put("moveSamples", moveSamples).put("typicalMove", typicalMove)
            .put("priceSamples", priceSamples).put("priceError", priceError);
    }

    JSONObject json() throws JSONException {
        return stats().put("weights", vector(weights)).put("gradient", vector(squaredGradient))
            .put("recentError", recentError).put("recentWeight", recentWeight);
    }

    static LearningModel read(JSONObject object) throws JSONException {
        LearningModel model = new LearningModel();
        double[] weights = vector(object.getJSONArray("weights"));
        double[] gradient = vector(object.getJSONArray("gradient"));
        if (weights.length != model.weights.length || gradient.length != model.weights.length) {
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
        model.validation.read(object.getJSONObject("validation"));
        model.resolved.read(object.getJSONObject("resolved"));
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
