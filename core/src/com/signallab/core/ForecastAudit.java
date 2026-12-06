package com.signallab.core;

import java.util.List;
import com.signallab.core.Market.Bar;
import org.json.JSONException;
import org.json.JSONObject;

/** Scores a frozen learner on a later test block. Audit labels never update that learner. */
final class ForecastAudit {
    private ForecastAudit() {}

    static boolean enough(int candles, Horizon horizon) {
        return candles >= LearningModel.WARMUP + 31 * horizon.bars;
    }

    static JSONObject run(ReplaySeries series, Horizon horizon) throws JSONException {
        List<Bar> bars = series.bars;
        int end = bars.size() - 1;
        int split = end - Math.max(9 * horizon.bars, (end - LearningModel.WARMUP) / 4);
        AdaptiveModel frozen = new AdaptiveModel();
        int train = 0, checks = 0;
        double error = 0, baseError = 0;
        for (int i = LearningModel.WARMUP; i + horizon.bars <= end; i++) {
            if (i < split && i + horizon.bars > split) continue;
            if (!series.hasTarget(i, horizon, end)) continue;
            double price = bars.get(i).close;
            double[] inputs = series.technicalAt(i);
            AdaptiveModel.Guess guess = frozen.guess(inputs);
            double close = bars.get(i + horizon.bars).close;
            if (close != price) {
                boolean up = close > price;
                if (i < split) {
                    frozen.score(guess, up);
                    frozen.learn(inputs, up, 1);
                    train++;
                } else {
                    double outcome = up ? 1 : 0;
                    error += Math.pow(guess.probability - outcome, 2);
                    baseError += Math.pow(guess.parts[2] - outcome, 2);
                    checks++;
                }
            }
            i += horizon.bars - 1;
        }
        return new JSONObject().put("trained", train).put("checks", checks).put("cutoff", bars.get(split).at)
            .put("end", bars.get(end).at).put("model", checks == 0 ? JSONObject.NULL : error / checks)
            .put("baseline", checks == 0 ? JSONObject.NULL : baseError / checks);
    }
}
