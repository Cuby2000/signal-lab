package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class ForecastComparison {
    int total;
    private long through;
    private double modelError, legacyError, baselineError;
    private double recentModel, recentLegacy, recentBaseline, recentCount;
    // Paired loss differences measured on the exact same non-overlapping outcomes.
    private int pairedCount;
    private final double[] meanGain = new double[3];
    private final double[] gainM2 = new double[3];

    int freshChecks() { return pairedCount; }

    void add(long reference, long target, double model, double legacy, double baseline, boolean up) {
        if (reference < through || target <= reference ||
            !validProbability(model) || !validProbability(legacy) || !validProbability(baseline)) return;
        through = target;
        double actual = up ? 1 : 0;
        double error = (model - actual) * (model - actual);
        double control = (legacy - actual) * (legacy - actual);
        double drift = (baseline - actual) * (baseline - actual);
        pairedCount++;
        double[] gains = {control - error, control - drift, control - 0.25};
        for (int i = 0; i < gains.length; i++) {
            double delta = gains[i] - meanGain[i];
            meanGain[i] += delta / pairedCount;
            gainM2[i] += delta * (gains[i] - meanGain[i]);
        }
        total++;
        modelError += error;
        legacyError += control;
        baselineError += drift;
        recentCount = 0.985 * recentCount + 1;
        recentModel = 0.985 * recentModel + error;
        recentLegacy = 0.985 * recentLegacy + control;
        recentBaseline = 0.985 * recentBaseline + drift;
    }

    private static boolean validProbability(double value) {
        return Double.isFinite(value) && value >= 0 && value <= 1;
    }

    private double conservativeGain(int index) {
        if (pairedCount < 2) return Double.NEGATIVE_INFINITY;
        double standardError = Math.sqrt(Math.max(0, gainM2[index]) / (pairedCount - 1) / pairedCount);
        // Conservative heuristic, not a formal confidence interval for dependent market data.
        return meanGain[index] - 2 * standardError;
    }

    enum Method { ORIGINAL, ADAPTIVE, UP_RATE, NEUTRAL }

    Preference preference(int minimum, double maximum) {
        if (pairedCount < minimum || recentCount <= 0) return Preference.ORIGINAL;
        double original = combined(legacyError, recentLegacy);
        double[] errors = {combined(modelError, recentModel), combined(baselineError, recentBaseline), 0.25};
        Method[] methods = {Method.ADAPTIVE, Method.UP_RATE, Method.NEUTRAL};
        double bestGain = 0.0005;
        Method method = Method.ORIGINAL;
        for (int i = 0; i < errors.length; i++) {
            double gain = Math.min(original - errors[i], conservativeGain(i));
            if (gain > bestGain) {
                bestGain = gain;
                method = methods[i];
            }
        }
        if (method == Method.ORIGINAL) return Preference.ORIGINAL;
        double weight = maximum * Math.min(1, (bestGain - 0.0005) / 0.008)
            * pairedCount / (pairedCount + minimum / 2.0);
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
        return new JSONObject().put("checks", total).put("freshChecks", pairedCount)
            .put("model", total == 0 ? JSONObject.NULL : modelError / total)
            .put("legacy", total == 0 ? JSONObject.NULL : legacyError / total)
            .put("baseline", total == 0 ? JSONObject.NULL : baselineError / total);
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("total", total).put("through", through)
            .put("modelError", modelError).put("legacyError", legacyError).put("baselineError", baselineError)
            .put("recentModel", recentModel).put("recentLegacy", recentLegacy).put("recentBaseline", recentBaseline)
            .put("recentCount", recentCount).put("pairedCount", pairedCount)
            .put("meanGain", LearningModel.vector(meanGain)).put("gainM2", LearningModel.vector(gainM2));
    }

    void read(JSONObject data) throws JSONException {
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
        pairedCount = data.optInt("pairedCount", 0);
        if (pairedCount > 0) {
            double[] means = LearningModel.vector(data.getJSONArray("meanGain"));
            double[] moments = LearningModel.vector(data.getJSONArray("gainM2"));
            if (means.length != 3 || moments.length != 3 || pairedCount > total)
                throw new JSONException("Invalid paired comparison state");
            System.arraycopy(means, 0, meanGain, 0, 3);
            System.arraycopy(moments, 0, gainM2, 0, 3);
        }
    }
}
