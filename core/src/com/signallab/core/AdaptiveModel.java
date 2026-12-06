package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class AdaptiveModel {
    private static final double[] PRIOR = {0.32, 0.20, 0.26, 0.22};
    private final Expert slow = new Expert(0.045, 0.997);
    private final Expert fast = new Expert(0.085, 0.96);
    private final double[] losses = {0.25, 0.25, 0.25, 0.25};
    private final double[][] regimeLosses = new double[9][4];
    private final double[] regimeCounts = new double[9];
    AdaptiveModel() {
        for (double[] row : regimeLosses) java.util.Arrays.fill(row, 0.25);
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
            inputs.length > LearningModel.RELATIVE_VOLUME ? inputs[LearningModel.RELATIVE_VOLUME] : 0};
    }

    double baseRate() {
        return (ups + 4) / (moves + 8);
    }

    Guess guess(double[] inputs) {
        double[] x = expand(inputs);
        double[] probabilities = {slow.predict(x), fast.predict(x), baseRate(), 0.5};
        double[] shares = new double[probabilities.length];
        int regime = regime(inputs);
        double local = regimeCounts[regime] / (regimeCounts[regime] + 24);
        double weighted = 0, total = 0;
        for (int i = 0; i < probabilities.length; i++) {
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
            .put("losses", LearningModel.vector(losses)).put("ups", ups).put("moves", moves).put("lessons", lessons);
    }

    void read(JSONObject data) throws JSONException {
        slow.read(data.getJSONObject("slow"));
        fast.read(data.getJSONObject("fast"));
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
                if (row.length != 4) throw new JSONException("Unsupported regime dimensions");
                System.arraycopy(row, 0, regimeLosses[i], 0, row.length);
            }
        }
    }

    private static void readVector(JSONObject data, String key, double[] target) throws JSONException {
        double[] values = LearningModel.vector(data.getJSONArray(key));
        if (values.length != target.length) throw new JSONException("Unsupported adaptive model dimensions");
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
        private final double[] weights = new double[12];
        private final double[] squares = new double[weights.length];

        Expert(double rate, double memory) {
            this.rate = rate;
            this.memory = memory;
        }

        double predict(double[] x) {
            double logit = 0;
            for (int i = 0; i < weights.length; i++) logit += weights[i] * x[i];
            return 1 / (1 + Math.exp(-logit));
        }

        void learn(double[] x, boolean up, double importance) {
            double residual = (up ? 1 : 0) - predict(x);
            double decay = Math.pow(memory, importance);
            for (int i = 0; i < weights.length; i++) {
                double gradient = residual * x[i] - 0.04 * weights[i];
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
            if (old.length != 10 && old.length != target.length) throw new JSONException("Unsupported expert dimensions");
            System.arraycopy(old, 0, target, 0, old.length);
        }

        void read(JSONObject data) throws JSONException {
            readExpert(data, "weights", weights);
            readExpert(data, "squares", squares);
        }
    }
}
