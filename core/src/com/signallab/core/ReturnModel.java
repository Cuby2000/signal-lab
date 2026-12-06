package com.signallab.core;

import java.util.Arrays;
import org.json.JSONException;
import org.json.JSONObject;

/** Predicts the size of a cost-adjusted return with a small, regularized online regression. */
final class ReturnModel {
    private static final int MIN_LABELS = 32;
    private static final int RESIDUALS = 128;
    private final double[] weights = new double[LearningModel.FEATURE_COUNT];
    private final double[] residuals = new double[RESIDUALS];
    private int samples;
    private double scale = 0.003;
    private double low, high;
    private boolean quantilesDirty;

    int samples() { return samples; }

    private double forecast(double[] features) {
        double result = 0;
        for (int i = 0; i < weights.length; i++) result += weights[i] * features[i];
        return Math.max(-0.9, Math.min(0.9, result));
    }

    void learn(Market market, double[] features, double reference, double entry, double exit) {
        double spread = TradeCosts.spread(market);
        double defaultEntry = TradeCosts.entry(market, 1, reference, spread);
        double actualEntry = TradeCosts.entry(market, 1, entry, spread);
        double realized = TradeCosts.net(market, 1, entry, spread, exit, spread);
        // The long payoff is affine in exit / entry before forced liquidation.
        // Convert the realized net return into units of the reference fill. At
        // execution, the inverse uses the new quote and its observed spread.
        double ratio = actualEntry / defaultEntry;
        double label = (1 + realized) * ratio - 1;
        double error = label - forecast(features);
        residuals[samples % RESIDUALS] = error;
        quantilesDirty = true;
        samples++;
        double clipped = Math.max(-4 * scale, Math.min(4 * scale, error));
        double length = 1;
        for (double feature : features) length += feature * feature;
        double rate = Math.max(0.035, 0.3 / Math.sqrt(1 + samples / 24.0));
        for (int i = 0; i < weights.length; i++) {
            double penalty = i == 0 ? 0.998 : i == LearningModel.NEWS || i == LearningModel.EVENT ? 0.988 : 0.996;
            weights[i] = weights[i] * penalty + rate * clipped * features[i] / length;
        }
        scale = Math.max(0.00025, scale + 0.04 * (Math.min(0.25, Math.abs(error)) - scale));
    }

    Estimate estimate(Market market, double reference, double[] features) {
        if (samples < MIN_LABELS) return null;
        if (quantilesDirty) {
            double[] sorted = Arrays.copyOf(residuals, Math.min(samples, RESIDUALS));
            Arrays.sort(sorted);
            low = Math.min(0, sorted[(int) (0.10 * (sorted.length - 1))]);
            high = Math.max(0, sorted[(int) Math.ceil(0.90 * (sorted.length - 1))]);
            quantilesDirty = false;
        }
        double spread = TradeCosts.spread(market);
        double fill = TradeCosts.entry(market, 1, reference, spread);
        double exitMultiplier = 1 - spread - TradeCosts.slippage(market) - TradeCosts.fee(market);
        double center = forecast(features);
        return new Estimate(price(center, market, fill, exitMultiplier),
            price(center + low, market, fill, exitMultiplier), price(center + high, market, fill, exitMultiplier));
    }

    private static double price(double net, Market market, double fill, double exitMultiplier) {
        return Math.max(0.01, (1 + net) * (1 + TradeCosts.fee(market))) * fill / exitMultiplier;
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("samples", samples).put("scale", scale)
            .put("weights", LearningModel.vector(weights)).put("errors", LearningModel.vector(residuals));
    }

    static ReturnModel read(JSONObject row) throws JSONException {
        ReturnModel model = new ReturnModel();
        if (row == null) return model;
        double[] weights = LearningModel.vector(row.getJSONArray("weights"));
        double[] residuals = LearningModel.vector(row.getJSONArray("errors"));
        if (weights.length != model.weights.length || residuals.length != RESIDUALS) {
            throw new JSONException("Invalid return model dimensions");
        }
        System.arraycopy(weights, 0, model.weights, 0, weights.length);
        System.arraycopy(residuals, 0, model.residuals, 0, residuals.length);
        model.samples = row.getInt("samples");
        model.scale = row.getDouble("scale");
        model.quantilesDirty = true;
        return model;
    }

    static final class Estimate {
        final double close, low, high;

        Estimate(double close, double low, double high) {
            this.close = close;
            this.low = low;
            this.high = high;
        }

        double net(Market market, int side, double quote, double spread) {
            return TradeCosts.net(market, side, quote, spread, close, TradeCosts.spread(market));
        }

        int side(Market market, double quote, double spread) {
            double up = net(market, 1, quote, spread);
            double down = net(market, -1, quote, spread);
            // Require a margin relative to the empirical error band, in addition to costs.
            double margin = Math.max(TradeCosts.spread(market), (high - low) / (12 * quote));
            return up > margin ? 1 : down > margin ? -1 : 0;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("close", close).put("low", low).put("high", high);
        }

        static Estimate read(JSONObject row) throws JSONException {
            return row == null ? null : new Estimate(row.getDouble("close"), row.getDouble("low"), row.getDouble("high"));
        }
    }
}
