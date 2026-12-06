package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class HorizonState {
    final Horizon horizon;
    final List<Forecast> forecasts = new ArrayList<>();
    final HistoricalTraining training = new HistoricalTraining();
    LearningModel model;

    HorizonState(Horizon horizon) {
        this.horizon = horizon;
    }

    boolean needsBootstrap() {
        return model == null || model.baselineSamples < 12 && model.resolved.total == 0 && forecasts.isEmpty();
    }

    void issue(List<Bar> bars, long now, double[] inputs, int headlines) {
        if (model == null || model.baselineSamples < 12) return;
        Bar reference = bars.get(bars.size() - 1);
        Forecast previous = latest();
        if (previous != null && previous.reference >= reference.at) return;
        long target = horizon.target(reference.at);
        if (target - now < 5 * 60_000L) return;
        if (model.moveSamples == 0) model.seedMoves(horizon, bars, bars.size() - 1);
        forecasts.add(new Forecast(reference, now, target, inputs, headlines, model, horizon));
        while (forecasts.size() > 240 && !forecasts.get(0).status.equals("pending")) forecasts.remove(0);
    }

    void settle(List<Bar> bars, long now) {
        for (Forecast forecast : forecasts) {
            if (!forecast.status.equals("pending") || forecast.target > now) continue;
            Bar actual = at(bars, forecast.target);
            if (actual != null) {
                forecast.settle(actual.close, model);
            } else if (now - forecast.target > (horizon.crypto ? Market.DAY : 4 * Market.DAY)) {
                forecast.status = "unavailable";
            }
        }
    }

    private static Bar at(List<Bar> bars, long time) {
        for (int i = bars.size() - 1; i >= 0; i--) {
            Bar bar = bars.get(i);
            if (bar.at == time) return bar;
            if (bar.at < time) break;
        }
        return null;
    }

    Forecast latest() {
        return forecasts.isEmpty() ? null : forecasts.get(forecasts.size() - 1);
    }

    JSONObject forecastView(Forecast forecast) throws JSONException {
        return forecast.view().put("horizon", horizon.id).put("horizonLabel", horizon.label);
    }

    JSONObject view() throws JSONException {
        Forecast forecast = latest();
        return new JSONObject().put("id", horizon.id).put("label", horizon.label)
            .put("forecast", forecast == null ? JSONObject.NULL : forecastView(forecast))
            .put("stats", model == null ? new LearningModel().stats() : model.stats())
            .put("newsInfluence", model == null ? 0 : model.newsScore.influence(horizon))
            .put("replayNewsScore", training.newsComparison())
            .put("training", training.json());
    }

    JSONObject write(JSONObject data) throws JSONException {
        JSONArray history = new JSONArray();
        for (Forecast forecast : forecasts) history.put(forecast.json());
        return data.put("forecasts", history).put("training", training.json())
            .put("model", model == null ? null : model.json());
    }

    void read(JSONObject data) throws JSONException {
        JSONArray history = data.getJSONArray("forecasts");
        for (int i = 0; i < history.length(); i++) forecasts.add(Forecast.read(history.getJSONObject(i)));
        training.read(data.optJSONObject("training"));
        JSONObject savedModel = data.optJSONObject("model");
        if (savedModel != null) model = LearningModel.read(savedModel);
        if (model == null && !forecasts.isEmpty()) throw new JSONException("Missing model for forecast horizon");
    }
}
