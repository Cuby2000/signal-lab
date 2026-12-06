package com.signallab.core;

import java.util.ArrayDeque;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Learns from settled forecasts and compares issued odds on the same later outcomes. */
final class LiveLearning {
    static final int MIN_CHECKS = 24;
    private static final int MAX_CHECKS = 96;
    private final AdaptiveModel adaptive;
    private final ArrayDeque<double[]> errors = new ArrayDeque<>();
    private long through;
    private int lessons;
    private double before = Double.NaN, after = Double.NaN;

    LiveLearning(AdaptiveModel history, long checkedThrough) {
        adaptive = history == null ? new AdaptiveModel() : history.copy();
        through = checkedThrough;
    }

    Prediction predict(double[] features, double incumbent) {
        AdaptiveModel.Guess guess = adaptive.guess(features);
        // Test a measured contribution from the live-trained model alongside
        // the existing calibrated forecast, including any recorded news effect.
        double candidate = incumbent + 0.35 * (guess.probability - incumbent);
        return new Prediction(incumbent, candidate, guess, preferred());
    }

    boolean learn(Forecast forecast) {
        if (forecast.reference < through || !("correct".equals(forecast.status) || "missed".equals(forecast.status))) return false;
        boolean up = forecast.actual > forecast.price;
        Prediction issued = forecast.experience;
        if (issued != null) {
            recordErrors(issued, up);
            adaptive.score(issued.guess, up);
        }
        before = adaptive.guess(forecast.features).probability;
        adaptive.learn(forecast.features, up, 1);
        after = adaptive.guess(forecast.features).probability;
        through = forecast.target;
        lessons++;
        return true;
    }

    private void recordErrors(Prediction prediction, boolean up) {
        double actual = up ? 1 : 0;
        double original = prediction.incumbent - actual;
        double adapted = prediction.candidate - actual;
        errors.addLast(new double[] {original * original, adapted * adapted});
        if (errors.size() > MAX_CHECKS) errors.removeFirst();
    }

    private boolean preferred() {
        int count = errors.size();
        if (count < MIN_CHECKS) return false;
        double improvement = 0, variation = 0, candidate = 0;
        for (double[] pair : errors) {
            double advantage = pair[0] - pair[1];
            improvement += advantage;
            variation += advantage * advantage;
            candidate += pair[1];
        }
        double mean = improvement / count;
        double standardError = Math.sqrt(Math.max(0, variation / count - mean * mean) / (count - 1));
        return candidate / count < 0.25 && mean - 1.282 * standardError > 0.001;
    }

    JSONObject view() throws JSONException {
        double incumbent = 0, candidate = 0;
        for (double[] pair : errors) {
            incumbent += pair[0];
            candidate += pair[1];
        }
        int count = errors.size();
        return new JSONObject().put("lessons", lessons).put("through", lessons == 0 ? 0 : through)
            .put("checks", count).put("minimumChecks", MIN_CHECKS).put("usingAdapted", preferred())
            .put("incumbent", count > 0 ? incumbent / count : JSONObject.NULL)
            .put("adapted", count > 0 ? candidate / count : JSONObject.NULL)
            .put("before", Double.isFinite(before) ? before : JSONObject.NULL)
            .put("after", Double.isFinite(after) ? after : JSONObject.NULL);
    }

    JSONObject json() throws JSONException {
        JSONArray pairs = new JSONArray();
        for (double[] pair : errors) pairs.put(LearningModel.vector(pair));
        return new JSONObject().put("model", adaptive.json()).put("through", through).put("lessons", lessons)
            .put("before", Double.isFinite(before) ? before : JSONObject.NULL)
            .put("after", Double.isFinite(after) ? after : JSONObject.NULL).put("errors", pairs);
    }

    static LiveLearning read(JSONObject data) throws JSONException {
        LiveLearning model = new LiveLearning(null, data.getLong("through"));
        model.adaptive.read(data.getJSONObject("model"));
        model.lessons = data.getInt("lessons");
        model.before = data.optDouble("before", Double.NaN);
        model.after = data.optDouble("after", Double.NaN);
        JSONArray scores = data.getJSONArray("errors");
        for (int i = Math.max(0, scores.length() - MAX_CHECKS); i < scores.length(); i++) {
            double[] pair = LearningModel.vector(scores.getJSONArray(i));
            if (pair.length != 2) throw new JSONException("Invalid live learning score");
            model.errors.addLast(pair);
        }
        return model;
    }

    static final class Prediction {
        final double incumbent, candidate;
        final AdaptiveModel.Guess guess;
        final boolean used;

        Prediction(double incumbent, double candidate, AdaptiveModel.Guess guess, boolean used) {
            this.incumbent = incumbent;
            this.candidate = candidate;
            this.guess = guess;
            this.used = used;
        }

        double probability() { return used ? candidate : incumbent; }

        JSONObject view() throws JSONException {
            return new JSONObject().put("incumbent", incumbent).put("candidate", candidate).put("used", used);
        }

        JSONObject json() throws JSONException {
            return view().put("adaptive", guess.probability).put("regime", guess.regime)
                .put("parts", LearningModel.vector(guess.parts)).put("shares", LearningModel.vector(guess.shares));
        }

        static Prediction read(JSONObject data) throws JSONException {
            if (data == null) return null;
            double[] parts = LearningModel.vector(data.getJSONArray("parts"));
            double[] shares = LearningModel.vector(data.getJSONArray("shares"));
            int regime = data.getInt("regime");
            if (parts.length != AdaptiveModel.MODEL_LABELS.length || shares.length != parts.length || regime < 0 || regime >= 9) {
                throw new JSONException("Invalid issued expert votes");
            }
            AdaptiveModel.Guess guess = new AdaptiveModel.Guess(data.getDouble("adaptive"), parts, shares, regime);
            return new Prediction(data.getDouble("incumbent"), data.getDouble("candidate"), guess, data.getBoolean("used"));
        }
    }
}
