package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class AdaptiveModel {
    static final String[] MODEL_LABELS = {"Slow model", "Fast model", "Recent up rate", "Even odds",
        "Trend model", "Range-reversal model", "Cross-market model"};
    private static final double[] PRIOR = {0.19, 0.14, 0.16, 0.14, 0.13, 0.12, 0.12};
    private final Expert slow = new Expert(0.045, 0.997);
    private final Expert fast = new Expert(0.085, 0.96);
    private final Expert trend = new Expert(0.060, 0.98, new int[] {0, 1, 2, 3, 6, 9});
    private final Expert reversal = new Expert(0.055, 0.97, new int[] {0, 4, 5, 7, 8, 10, 11});
    private final Expert cross = new Expert(0.055, 0.985, new int[] {0, 1, 2, 10, 12});
    private final double[] losses = new double[PRIOR.length];
    private final double[][] regimeLosses = new double[9][PRIOR.length];
    private final double[] regimeCounts = new double[9];
    AdaptiveModel() {
        java.util.Arrays.fill(losses, 0.25);
        for (double[] row : regimeLosses) java.util.Arrays.fill(row, 0.25);
    }
    AdaptiveModel copy() {
        AdaptiveModel model = new AdaptiveModel();
        model.slow.copyFrom(slow);
        model.fast.copyFrom(fast);
        model.trend.copyFrom(trend);
        model.reversal.copyFrom(reversal);
        model.cross.copyFrom(cross);
        System.arraycopy(losses, 0, model.losses, 0, losses.length);
        System.arraycopy(regimeCounts, 0, model.regimeCounts, 0, regimeCounts.length);
        for (int regime = 0; regime < regimeLosses.length; regime++) {
            System.arraycopy(regimeLosses[regime], 0, model.regimeLosses[regime], 0, losses.length);
        }
        model.ups = ups;
        model.moves = moves;
        model.lessons = lessons;
        return model;
    }

    static int regime(double[] x) {
        double direction = 0.65 * x[2] + 0.35 * x[3];
        int trend = direction > 0.25 ? 2 : direction < -0.25 ? 0 : 1;
        double volatility = x.length > LearningModel.VOLATILITY ? x[LearningModel.VOLATILITY] : 0;
        int vol = volatility > 0.30 ? 2 : volatility < -0.30 ? 0 : 1;
        return trend * 3 + vol;
    }
    static String regimeLabel(double[] inputs) {
        int r = regime(inputs);
        return new String[]{"Bearish", "Sideways", "Bullish"}[r / 3] + " / "
            + new String[]{"low volatility", "normal volatility", "high volatility"}[r % 3];
    }
    private double ups = 6;
    private double moves = 12;
    int lessons;

    private static double[] expand(double[] inputs) {
        double momentum = inputs[1], trend = inputs[2], strength = inputs[3];
        double pressure = inputs[4], range = inputs[5];
        return new double[] {1, momentum, trend, strength, pressure, range,
            momentum * Math.abs(trend), range * Math.abs(pressure),
            pressure * Math.abs(momentum), trend * Math.abs(strength),
            inputs.length > LearningModel.VOLATILITY ? inputs[LearningModel.VOLATILITY] : 0,
            inputs.length > LearningModel.RELATIVE_VOLUME ? inputs[LearningModel.RELATIVE_VOLUME] : 0,
            inputs.length > LearningModel.LEADER ? inputs[LearningModel.LEADER] : 0};
    }

    double baseRate() {
        return (ups + 4) / (moves + 8);
    }

    Guess guess(double[] inputs) {
        double[] x = expand(inputs);
        double[] probabilities = {slow.predict(x), fast.predict(x), baseRate(), 0.5,
            trend.predict(x), reversal.predict(x), cross.predict(x)};
        double[] shares = new double[probabilities.length];
        int regime = regime(inputs);
        double local = regimeCounts[regime] / (regimeCounts[regime] + 24);
        double weighted = 0, total = 0;
        for (int i = 0; i < probabilities.length; i++) {
            if (i == 6 && x[12] == 0) continue;
            double loss = (1 - local) * losses[i] + local * regimeLosses[regime][i];
            double weight = PRIOR[i] * Math.exp(-24 * (loss - 0.25));
            shares[i] = weight;
            weighted += weight * probabilities[i];
            total += weight;
        }
        for (int i = 0; i < shares.length; i++) shares[i] /= total;
        return new Guess(weighted / total, probabilities, shares, regime);
    }

    void score(Guess guess, boolean up) {
        for (int i = 0; i < losses.length; i++) {
            if (guess.shares[i] == 0) continue;
            double error = guess.parts[i] - (up ? 1 : 0);
            losses[i] += 0.035 * (error * error - losses[i]);
            double[] local = regimeLosses[guess.regime];
            local[i] += 0.05 * (error * error - local[i]);
        }
        regimeCounts[guess.regime] = Math.min(200, regimeCounts[guess.regime] + 1);
    }

    void learn(double[] inputs, boolean up, double importance) {
        double[] x = expand(inputs);
        slow.learn(x, up, importance);
        fast.learn(x, up, importance);
        trend.learn(x, up, importance);
        reversal.learn(x, up, importance);
        if (x[12] != 0) cross.learn(x, up, importance);
        double memory = Math.pow(0.975, importance);
        ups = memory * ups + (up ? importance : 0);
        moves = memory * moves + importance;
        lessons++;
    }

    JSONObject json() throws JSONException {
        org.json.JSONArray regimes = new org.json.JSONArray();
        for (double[] row : regimeLosses) regimes.put(LearningModel.vector(row));
        return new JSONObject().put("regimeLosses", regimes).put("regimeCounts", LearningModel.vector(regimeCounts))
            .put("slow", slow.json()).put("fast", fast.json())
            .put("trend", trend.json()).put("reversal", reversal.json()).put("cross", cross.json())
            .put("losses", LearningModel.vector(losses)).put("ups", ups).put("moves", moves).put("lessons", lessons);
    }

    void read(JSONObject data) throws JSONException {
        slow.read(data.getJSONObject("slow"));
        fast.read(data.getJSONObject("fast"));
        if (data.has("cross")) {
            trend.read(data.getJSONObject("trend"));
            reversal.read(data.getJSONObject("reversal"));
            cross.read(data.getJSONObject("cross"));
        }
        readVector(data, "losses", losses);
        ups = data.getDouble("ups");
        moves = data.getDouble("moves");
        lessons = data.getInt("lessons");
        if (data.has("regimeCounts")) {
            readVector(data, "regimeCounts", regimeCounts);
            org.json.JSONArray rows = data.getJSONArray("regimeLosses");
            if (rows.length() != regimeLosses.length) throw new JSONException("Unsupported regimes");
            for (int i = 0; i < rows.length(); i++) {
                double[] row = LearningModel.vector(rows.getJSONArray(i));
                if (row.length != 4 && row.length != PRIOR.length) throw new JSONException("Unsupported regime dimensions");
                System.arraycopy(row, 0, regimeLosses[i], 0, row.length);
            }
        }
    }

    private static void readVector(JSONObject data, String key, double[] target) throws JSONException {
        double[] values = LearningModel.vector(data.getJSONArray(key));
        if (values.length != target.length && !(key.equals("losses") && values.length == 4)) {
            throw new JSONException("Unsupported adaptive model dimensions");
        }
        System.arraycopy(values, 0, target, 0, values.length);
    }

    static final class Guess {
        final double probability;
        final double[] parts;
        final double[] shares;
        final int regime;

        Guess(double probability, double[] parts, double[] shares, int regime) {
            this.regime = regime;
            this.probability = probability;
            this.parts = parts;
            this.shares = shares;
        }
    }

    private static final class Expert {
        private final double rate, memory;
        private final int[] indices;
        private final double[] weights;
        private final double[] squares;

        Expert(double rate, double memory) {
            this(rate, memory, null);
        }

        Expert(double rate, double memory, int[] indices) {
            this.rate = rate;
            this.memory = memory;
            this.indices = indices;
            this.weights = new double[indices == null ? 13 : indices.length];
            this.squares = new double[weights.length];
        }

        void copyFrom(Expert source) {
            System.arraycopy(source.weights, 0, weights, 0, weights.length);
            System.arraycopy(source.squares, 0, squares, 0, squares.length);
        }

        double predict(double[] x) {
            double logit = 0;
            for (int i = 0; i < weights.length; i++) logit += weights[i] * x[indices == null ? i : indices[i]];
            return 1 / (1 + Math.exp(-logit));
        }

        void learn(double[] x, boolean up, double importance) {
            double residual = (up ? 1 : 0) - predict(x);
            double decay = Math.pow(memory, importance);
            for (int i = 0; i < weights.length; i++) {
                double gradient = residual * x[indices == null ? i : indices[i]] - 0.04 * weights[i];
                squares[i] = decay * squares[i] + importance * gradient * gradient;
                weights[i] += importance * rate * gradient / Math.sqrt(0.5 + squares[i]);
            }
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("weights", LearningModel.vector(weights))
                .put("squares", LearningModel.vector(squares));
        }

        private static void readExpert(JSONObject data, String key, double[] target) throws JSONException {
            double[] old = LearningModel.vector(data.getJSONArray(key));
            if (old.length != target.length && !(target.length == 13 && (old.length == 10 || old.length == 12))) {
                throw new JSONException("Unsupported expert dimensions");
            }
            System.arraycopy(old, 0, target, 0, old.length);
        }

        void read(JSONObject data) throws JSONException {
            readExpert(data, "weights", weights);
            readExpert(data, "squares", squares);
        }
    }
}
