package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class AdaptiveModel {
    private static final double[] PRIOR = {0.32, 0.20, 0.26, 0.22};
    private final Expert slow = new Expert(0.045, 0.997);
    private final Expert fast = new Expert(0.085, 0.96);
    private final double[] losses = {0.25, 0.25, 0.25, 0.25};
    private double ups = 6;
    private double moves = 12;
    int lessons;

    private static double[] expand(double[] inputs) {
        double momentum = inputs[1], trend = inputs[2], strength = inputs[3];
        double pressure = inputs[4], range = inputs[5];
        return new double[] {1, momentum, trend, strength, pressure, range,
            momentum * Math.abs(trend), range * Math.abs(pressure),
            pressure * Math.abs(momentum), trend * Math.abs(strength),
            momentum * trend, momentum * strength, pressure * trend,
            range * strength, momentum * Math.abs(range), strength * Math.abs(momentum)};
    }

    double baseRate() {
        return (ups + 4) / (moves + 8);
    }

    Guess guess(double[] inputs) {
        double[] x = expand(inputs);
        double[] probabilities = {slow.predict(x), fast.predict(x), baseRate(), 0.5};
        double[] shares = new double[probabilities.length];
        double weighted = 0, total = 0;
        for (int i = 0; i < probabilities.length; i++) {
            double weight = PRIOR[i] * Math.exp(-32 * (losses[i] - 0.25));
            shares[i] = weight;
            weighted += weight * probabilities[i];
            total += weight;
        }
        for (int i = 0; i < shares.length; i++) shares[i] /= total;
        return new Guess(weighted / total, probabilities, shares);
    }

    void score(Guess guess, boolean up) {
        for (int i = 0; i < losses.length; i++) {
            double error = guess.parts[i] - (up ? 1 : 0);
            losses[i] += 0.035 * (error * error - losses[i]);
        }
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
        return new JSONObject().put("slow", slow.json()).put("fast", fast.json())
            .put("losses", LearningModel.vector(losses)).put("ups", ups).put("moves", moves).put("lessons", lessons);
    }

    void read(JSONObject data) throws JSONException {
        slow.read(data.getJSONObject("slow"));
        fast.read(data.getJSONObject("fast"));
        readVector(data, "losses", losses);
        ups = data.getDouble("ups");
        moves = data.getDouble("moves");
        lessons = data.getInt("lessons");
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

        Guess(double probability, double[] parts, double[] shares) {
            this.probability = probability;
            this.parts = parts;
            this.shares = shares;
        }
    }

    private static final class Expert {
        private final double rate, memory;
        private final double[] weights = new double[16];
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
                weights[i] = Math.max(-6, Math.min(6, weights[i] + importance * rate * gradient / Math.sqrt(0.5 + squares[i])));
            }
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("weights", LearningModel.vector(weights))
                .put("squares", LearningModel.vector(squares));
        }

        private static void readExpertVector(JSONObject data, String key, double[] target) throws JSONException {
            double[] values = LearningModel.vector(data.getJSONArray(key));
            if (values.length != 10 && values.length != target.length)
                throw new JSONException("Unsupported expert dimensions");
            java.util.Arrays.fill(target, 0);
            System.arraycopy(values, 0, target, 0, values.length);
        }

        void read(JSONObject data) throws JSONException {
            // Existing 10-feature checkpoints remain readable; new interactions start at zero.
            readExpertVector(data, "weights", weights);
            readExpertVector(data, "squares", squares);
        }
    }
}
