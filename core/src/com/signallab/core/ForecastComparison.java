package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class ForecastComparison {
    int total;
    private long through;
    private double modelError, legacyError, baselineError;
    private double recentModel, recentLegacy, recentBaseline, recentCount;
    // Paired loss differences: positive means a candidate beat the original.
    // Old backups retain their displayed scores, but must collect fresh paired evidence.
    private static final double DECAY = 0.985;
    private static final double MIN_ADVANTAGE = 0.002;
    private final double[] paired = new double[3], pairedSquares = new double[3];
    private int pairedChecks;
    private double pairedWeight, pairedWeightSquared;

    private static boolean probability(double p) {
        return Double.isFinite(p) && p >= 0 && p <= 1;
    }

    int evidenceChecks() { return pairedChecks; }

    void add(long reference, long target, double model, double legacy, double baseline, boolean up) {
        if (target <= reference || reference < through || !probability(model)
            || !probability(legacy) || !probability(baseline)) return;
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
        double[] differences = {control - error, control - drift, control - 0.25};
        pairedChecks++;
        pairedWeight = DECAY * pairedWeight + 1;
        pairedWeightSquared = DECAY * DECAY * pairedWeightSquared + 1;
        for (int i = 0; i < differences.length; i++) {
            double d = differences[i];
            paired[i] = DECAY * paired[i] + d;
            pairedSquares[i] = DECAY * pairedSquares[i] + d * d;
        }
    }

    enum Method { ORIGINAL, ADAPTIVE, UP_RATE, NEUTRAL }

    Preference preference(int minimum, double maximum) {
        if (pairedChecks < minimum || pairedWeight <= 0 || pairedWeightSquared <= 0)
            return Preference.ORIGINAL;
        // Effective sample size for exponentially weighted, nonoverlapping checks.
        double effective = pairedWeight * pairedWeight / pairedWeightSquared;
        if (effective < minimum * 0.85 || effective <= 1) return Preference.ORIGINAL;
        Method[] methods = {Method.ADAPTIVE, Method.UP_RATE, Method.NEUTRAL};
        Method winner = Method.ORIGINAL;
        double best = 0;
        for (int i = 0; i < methods.length; i++) {
            double mean = paired[i] / pairedWeight;
            double variance = Math.max(0, pairedSquares[i] / pairedWeight - mean * mean);
            // Conservative screening heuristic, not a formal confidence interval:
            // markets can remain serially dependent even on disjoint windows.
            double lower = mean - 2.4 * Math.sqrt(variance / (effective - 1));
            if (lower > MIN_ADVANTAGE && lower > best) {
                best = lower;
                winner = methods[i];
            }
        }
        if (winner == Method.ORIGINAL) return Preference.ORIGINAL;
        double weight = Math.max(0, Math.min(1, maximum))
            * Math.min(1, (best - MIN_ADVANTAGE) / 0.02)
            * effective / (effective + minimum / 2.0);
        return new Preference(winner, weight);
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
            .put("baseline", total == 0 ? JSONObject.NULL : baselineError / total)
            .put("pairedChecks", pairedChecks)
            .put("effectiveChecks", pairedWeightSquared == 0 ? 0 : pairedWeight * pairedWeight / pairedWeightSquared);
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("total", total).put("through", through)
            .put("modelError", modelError).put("legacyError", legacyError).put("baselineError", baselineError)
            .put("recentModel", recentModel).put("recentLegacy", recentLegacy).put("recentBaseline", recentBaseline)
            .put("recentCount", recentCount).put("pairedChecks", pairedChecks)
            .put("pairedWeight", pairedWeight).put("pairedWeightSquared", pairedWeightSquared)
            .put("paired", LearningModel.vector(paired)).put("pairedSquares", LearningModel.vector(pairedSquares));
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
        org.json.JSONArray means = data.optJSONArray("paired");
        org.json.JSONArray squares = data.optJSONArray("pairedSquares");
        if (means == null || squares == null || means.length() != 3 || squares.length() != 3) return;
        double weight = data.optDouble("pairedWeight", 0);
        double weightSquared = data.optDouble("pairedWeightSquared", 0);
        int checks = data.optInt("pairedChecks");
        if (!Double.isFinite(weight) || !Double.isFinite(weightSquared) || weight <= 0 || weightSquared <= 0
            || checks <= 0 || weight > checks || weightSquared > weight) return;
        for (int i = 0; i < 3; i++) {
            double mean = means.optDouble(i), square = squares.optDouble(i);
            if (!Double.isFinite(mean) || !Double.isFinite(square) || Math.abs(mean) > weight
                || square < 0 || square > weight) return;
        }
        for (int i = 0; i < 3; i++) {
            paired[i] = means.optDouble(i);
            pairedSquares[i] = squares.optDouble(i);
        }
        pairedChecks = checks;
        pairedWeight = weight;
        pairedWeightSquared = weightSquared;
    }
}
