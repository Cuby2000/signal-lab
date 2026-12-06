package com.signallab.core;

import java.util.ArrayDeque;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A bounded history of independent forecasts scored before any learner updates. */
final class ForecastQuality {
    static final int MINIMUM_CHECKS = 42;
    private static final int LIMIT = 320;
    private static final int BINS = 10;
    private static final double[] GATES = {0.505, 0.515, 0.53, 0.55, 0.58, 0.63, 0.70};
    private final ArrayDeque<Outcome> outcomes = new ArrayDeque<>();
    private long through;
    private double cachedGate = Double.NaN;
    private int residualUpdates;
    private double lowerResidual = Double.NaN, upperResidual = Double.NaN;

    void add(long reference, long target, double probability, double estimate, double price,
             double actual, double lower, double upper) {
        if (reference < through || target <= reference || !Double.isFinite(probability) || actual <= 0) return;
        through = target;
        int direction = Double.compare(actual, price);
        double residual = Double.isFinite(estimate) && estimate > 0 ? Math.log(actual / estimate) : Double.NaN;
        int covered = Double.isFinite(lower) && Double.isFinite(upper) ? (actual >= lower && actual <= upper ? 1 : 0) : -1;
        outcomes.addLast(new Outcome(probability, direction, residual, covered));
        residualUpdates++;
        if (outcomes.size() > LIMIT) outcomes.removeFirst();
        cachedGate = Double.NaN;
    }

    int count() { return outcomes.size(); }

    double threshold() {
        if (!Double.isNaN(cachedGate)) return cachedGate;
        cachedGate = 1;
        if (outcomes.size() < MINIMUM_CHECKS) return cachedGate;
        // Choose the threshold on earlier calls, then qualify it on a later block.
        int split = outcomes.size() * 2 / 3;
        double selected = 1;
        for (double gate : GATES) {
            if (qualifies(gate, 0, split, 16)) {
                selected = gate;
                break;
            }
        }
        if (selected < 1 && qualifies(selected, split, outcomes.size(), 10)) cachedGate = selected;
        return cachedGate;
    }

    private boolean qualifies(double gate, int from, int to, int minimum) {
        int index = 0, count = 0, correct = 0;
        for (Outcome sample : outcomes) {
            if (index >= to) break;
            int offset = index++;
            if (offset < from || sample.direction == 0 || confidence(sample.probability) < gate) continue;
            count++;
            if ((sample.probability > 0.5) == (sample.direction > 0)) correct++;
        }
        // One-sided Wilson lower bound. A gate must show skill in both time blocks.
        if (count < minimum) return false;
        double p = (double) correct / count;
        double z = 1.282;
        double z2 = z * z;
        return (p + z2 / (2 * count) - z * Math.sqrt(p * (1 - p) / count + z2 / (4.0 * count * count)))
            / (1 + z2 / count) > 0.5;
    }

    static double confidence(double probability) {
        return Math.max(probability, 1 - probability);
    }

    double[] interval(double estimate) {
        if (!(estimate > 0) || outcomes.size() < 24) return null;
        if (!Double.isFinite(lowerResidual) || residualUpdates >= 12) refreshInterval();
        if (!Double.isFinite(lowerResidual)) return null;
        double lower = estimate * Math.exp(lowerResidual);
        double upper = estimate * Math.exp(upperResidual);
        return Double.isFinite(upper) && lower > 0 ? new double[] {lower, upper} : null;
    }

    private void refreshInterval() {
        double[] sorted = new double[outcomes.size()];
        int count = 0;
        for (Outcome outcome : outcomes) {
            if (Double.isFinite(outcome.residual)) sorted[count++] = outcome.residual;
        }
        if (count < 24) return;
        Arrays.sort(sorted, 0, count);
        int tail = Math.max(0, (int) Math.floor(0.10 * (count + 1)) - 1);
        lowerResidual = Math.min(0, sorted[tail]);
        upperResidual = Math.max(0, sorted[count - 1 - tail]);
        residualUpdates = 0;
    }

    JSONObject view() throws JSONException {
        int[] counts = new int[BINS], ups = new int[BINS];
        double[] predicted = new double[BINS];
        int inRange = 0, ranges = 0, recentCount = 0, earlierCount = 0, index = 0;
        double earlier = 0, recent = 0;
        int cutoff = Math.max(0, outcomes.size() - 32);
        for (Outcome sample : outcomes) {
            boolean newPeriod = index++ >= cutoff;
            if (sample.covered >= 0) { ranges++; inRange += sample.covered; }
            if (sample.direction == 0) continue;
            int bin = Math.min(BINS - 1, (int) (BINS * sample.probability));
            counts[bin]++;
            predicted[bin] += sample.probability;
            if (sample.direction > 0) ups[bin]++;
            double difference = sample.probability - (sample.direction > 0 ? 1 : 0);
            if (newPeriod) { recentCount++; recent += difference * difference; }
            else { earlierCount++; earlier += difference * difference; }
        }
        JSONArray buckets = new JSONArray();
        for (int i = 0; i < BINS; i++) {
            if (counts[i] == 0) continue;
            buckets.put(new JSONObject().put("n", counts[i]).put("forecast", predicted[i] / counts[i])
                .put("actual", (double) ups[i] / counts[i]));
        }
        return new JSONObject().put("count", count()).put("minimumChecks", MINIMUM_CHECKS).put("threshold", threshold() < 1 ? threshold() : JSONObject.NULL)
            .put("buckets", buckets).put("rangeCount", ranges)
            .put("coverage", ranges > 0 ? (double) inRange / ranges : JSONObject.NULL)
            .put("recent", recentCount > 0 ? recent / recentCount : JSONObject.NULL)
            .put("earlier", earlierCount > 0 ? earlier / earlierCount : JSONObject.NULL)
            .put("drift", recentCount >= 24 && earlierCount >= 32 && recent / recentCount > earlier / earlierCount + 0.025);
    }

    JSONObject json() throws JSONException {
        JSONArray rows = new JSONArray();
        for (Outcome outcome : outcomes) {
            rows.put(new JSONArray().put(outcome.probability).put(outcome.direction)
                .put(Double.isFinite(outcome.residual) ? outcome.residual : JSONObject.NULL).put(outcome.covered));
        }
        return new JSONObject().put("through", through).put("rows", rows);
    }

    void read(JSONObject source) throws JSONException {
        if (source == null) return;
        through = source.optLong("through");
        JSONArray rows = source.getJSONArray("rows");
        for (int i = Math.max(0, rows.length() - LIMIT); i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            outcomes.addLast(new Outcome(row.getDouble(0), row.getInt(1), row.optDouble(2, Double.NaN), row.getInt(3)));
        }
    }

    private static final class Outcome {
        final double probability, residual;
        final int direction, covered;

        Outcome(double probability, int direction, double residual, int covered) {
            this.probability = probability;
            this.direction = direction;
            this.residual = residual;
            this.covered = covered;
        }
    }
}
