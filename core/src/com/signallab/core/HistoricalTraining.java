package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;
import org.json.JSONException;
import org.json.JSONObject;

final class HistoricalTraining {
    private static final int BATCH_SIZE = 16;
    private static final int HOLDOUT_BARS = 5;
    long cursor;
    long examples;
    int passes;
    long lastAt;
    int lastCount;

    int replay(HorizonState state, List<Bar> history, long now, DoubleConsumer observe) {
        Horizon horizon = state.horizon;
        int limit = history.size() - 1 - HOLDOUT_BARS;
        if (limit < LearningModel.WARMUP + horizon.bars) return 0;
        List<Integer> anchors = new ArrayList<>();
        for (int i = LearningModel.WARMUP; i + horizon.bars <= limit; i++) {
            if (eligible(horizon, history, i, history.get(i), history.get(i + horizon.bars))) anchors.add(i);
        }
        if (anchors.isEmpty()) return 0;
        if (state.model == null || (state.model.baselineSamples == 0 && state.model.resolved.total == 0)) {
            state.model = LearningModel.fit(horizon, history, limit);
        }
        int start = 0;
        while (start < anchors.size() && history.get(anchors.get(start)).at <= cursor) start++;
        if (start == anchors.size()) start = 0;
        int end = Math.min(anchors.size(), start + BATCH_SIZE);
        for (int position = start; position < end; position++) {
            int i = anchors.get(position);
            Bar anchor = history.get(i);
            Bar outcome = history.get(i + horizon.bars);
            cursor = anchor.at;
            observe.accept(state.model.replay(LearningModel.inputs(history, i, 0), outcome.close > anchor.close, horizon));
        }
        if (end == anchors.size()) {
            passes++;
            cursor = 0;
        }
        int count = end - start;
        examples += count;
        lastCount = count;
        lastAt = now;
        return count;
    }

    private static boolean eligible(Horizon horizon, List<Bar> history, int index, Bar anchor, Bar outcome) {
        if (horizon.target(anchor.at) != outcome.at || anchor.close == outcome.close) return false;
        if (horizon.crypto) {
            return anchor.at / Market.HOUR % horizon.bars == 0
                && anchor.at - history.get(index - 28).at == 28 * Market.HOUR;
        }
        for (int i = index - 27; i <= index; i++) {
            if (Sessions.nextClose(history.get(i - 1).at) != history.get(i).at) return false;
        }
        return true;
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("cursor", cursor).put("examples", examples)
            .put("passes", passes).put("lastAt", lastAt).put("lastCount", lastCount);
    }

    void read(JSONObject data) {
        if (data == null) return;
        cursor = data.optLong("cursor");
        examples = data.optLong("examples");
        passes = data.optInt("passes");
        lastAt = data.optLong("lastAt");
        lastCount = data.optInt("lastCount");
    }
}
