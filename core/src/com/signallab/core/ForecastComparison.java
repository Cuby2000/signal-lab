package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class ForecastComparison {
    int total;
    private long through;
    private double modelError, legacyError, baselineError;
    private double recentModel, recentLegacy, recentBaseline, recentCount;

    void add(long reference, long target, double model, double legacy, double baseline, boolean up) {
        if (reference < through) return;
        through = target;
        double actual = up ? 1 : 0;
        double error = (model - actual) * (model - actual);
        double control = (legacy - actual) * (legacy - actual);
        double drift = (baseline - actual) * (baseline - actual);
        total++;
        modelError += error;
        legacyError += control;
        baselineError += drift;
        recentCount = 0.985 * recentCount + 1;
        recentModel = 0.985 * recentModel + error;
        recentLegacy = 0.985 * recentLegacy + control;
        recentBaseline = 0.985 * recentBaseline + drift;
    }

    enum Method { ORIGINAL, ADAPTIVE, UP_RATE, NEUTRAL }

    Preference preference(int minimum, double maximum) {
        if (total < minimum) return Preference.ORIGINAL;
        double original = combined(legacyError, recentLegacy);
        double adaptive = combined(modelError, recentModel);
        double baseRate = combined(baselineError, recentBaseline);
        double best = Math.min(adaptive, Math.min(baseRate, 0.25));
        double advantage = original - best;
        double weight = maximum * Math.min(1, Math.max(0, (advantage - 0.0005) / 0.008))
            * recentCount / (recentCount + minimum / 2.0);
        if (weight == 0) return Preference.ORIGINAL;
        Method method = best == 0.25 ? Method.NEUTRAL : best == baseRate ? Method.UP_RATE : Method.ADAPTIVE;
        return new Preference(method, weight);
    }

    private double combined(double all, double recent) {
        return 0.4 * all / total + 0.6 * recent / recentCount;
    }

    static final class Preference {
        static final Preference ORIGINAL = new Preference(Method.ORIGINAL, 0);
        final Method method;
        final double weight;

        Preference(Method method, double weight) {
            this.method = method;
            this.weight = weight;
        }
    }

    JSONObject view() throws JSONException {
        return new JSONObject().put("checks", total)
            .put("model", total == 0 ? JSONObject.NULL : modelError / total)
            .put("legacy", total == 0 ? JSONObject.NULL : legacyError / total)
            .put("baseline", total == 0 ? JSONObject.NULL : baselineError / total);
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("total", total).put("through", through)
            .put("modelError", modelError).put("legacyError", legacyError).put("baselineError", baselineError)
            .put("recentModel", recentModel).put("recentLegacy", recentLegacy).put("recentBaseline", recentBaseline)
            .put("recentCount", recentCount);
    }

    void read(JSONObject data) {
        if (data == null) return;
        total = data.optInt("total");
        through = data.optLong("through");
        modelError = data.optDouble("modelError", 0);
        legacyError = data.optDouble("legacyError", 0);
        baselineError = data.optDouble("baselineError", 0);
        recentModel = data.optDouble("recentModel", 0);
        recentLegacy = data.optDouble("recentLegacy", 0);
        recentBaseline = data.optDouble("recentBaseline", 0);
        recentCount = data.optDouble("recentCount", 0);
    }
}
