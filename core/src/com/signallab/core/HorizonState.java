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
    HistoricalTraining training = new HistoricalTraining();
    ForecastComparison liveComparison = new ForecastComparison();
    ForecastQuality liveQuality = new ForecastQuality();
    LearningModel model;
    private ForwardReturns returnQuality = new ForwardReturns();
    private LiveLearning experience;

    HorizonState(Horizon horizon) {
        this.horizon = horizon;
    }

    HorizonState withTraining(HistoricalTraining updated) {
        HorizonState copy = new HorizonState(horizon);
        copy.forecasts.addAll(forecasts);
        copy.model = model;
        copy.liveComparison = liveComparison;
        copy.liveQuality = liveQuality;
        copy.returnQuality = returnQuality;
        copy.experience = experience;
        copy.training = updated;
        return copy;
    }

    boolean needsBootstrap() {
        return model == null || model.baselineSamples < 12 && model.resolved.total == 0 && forecasts.isEmpty();
    }

    void issue(Market market, List<Bar> bars, long now, double[] inputs, int headlines) {
        if (model == null || model.baselineSamples < 12) return;
        Bar reference = bars.get(bars.size() - 1);
        Forecast previous = latest();
        if (previous != null && previous.reference >= reference.at) return;
        long target = horizon.target(reference.at);
        if (target - now < (horizon.minute ? 8_000 : 5 * Market.MINUTE)) return;
        if (model.moveSamples == 0) model.seedMoves(horizon, bars, bars.size() - 1);
        prepareExperience();
        forecasts.add(new Forecast(reference, now, target, inputs, headlines, model, horizon,
            training.model(), training.preference(liveComparison), liveQuality, training.quality(),
            training.returns.forecast(market, reference.close, inputs), training.returns.paper(market, reference.close, inputs, now),
            training.returns.verificationEnd(), experience));
        while (forecasts.size() > 240 && !forecasts.get(0).status.equals("pending")) forecasts.remove(0);
    }

    private void prepareExperience() {
        if (experience != null) return;
        experience = new LiveLearning(training.model(), training.modelThrough());
        for (Forecast forecast : forecasts) experience.learn(forecast);
    }

    void settle(List<Bar> bars, long now) {
        for (Forecast forecast : forecasts) {
            if (!forecast.status.equals("pending") || forecast.target > now) continue;
            Bar actual = at(bars, forecast.target);
            if (actual != null) {
                liveQuality.add(forecast.reference, forecast.target, forecast.probability, forecast.estimate, forecast.price,
                    actual.close, forecast.lower, forecast.upper);
                returnQuality.add(forecast, actual.close);
                prepareExperience();
                forecast.settle(actual.close, model);
                experience.learn(forecast);
                forecast.compare(liveComparison);
            } else if (now - forecast.target > horizon.closeGrace()) {
                forecast.status = "unavailable";
            }
        }
    }

    private static Bar at(List<Bar> bars, long time) {
        int start = 0;
        int end = bars.size() - 1;
        while (start <= end) {
            int middle = (start + end) >>> 1;
            Bar bar = bars.get(middle);
            if (bar.at == time) return bar;
            if (bar.at < time) start = middle + 1;
            else end = middle - 1;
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
        ForecastComparison.Preference preference = training.preference(liveComparison);
        return new JSONObject().put("id", horizon.id).put("label", horizon.label).put("bars", horizon.bars)
            .put("minute", horizon.minute).put("daily", horizon.daily)
            .put("forecast", forecast == null ? JSONObject.NULL : forecastView(forecast))
            .put("stats", model == null ? new LearningModel().stats() : model.stats())
            .put("newsInfluence", model == null ? 0 : model.newsScore.influence(horizon))
            .put("replayNewsScore", training.newsComparison())
            .put("adaptive", new JSONObject().put("history", training.comparison())
                .put("live", liveComparison.view()).put("influence", preference.weight).put("method", preference.method.name()))
            .put("quality", training.qualityView().put("live", liveQuality.view())
                .put("experience", experience == null ? JSONObject.NULL : experience.view()))
            .put("training", training.view()).put("returnModel", training.returns.view(horizon).put("live", returnQuality.view()));
    }

    JSONObject write(JSONObject data) throws JSONException {
        JSONArray history = new JSONArray();
        for (Forecast forecast : forecasts) history.put(forecast.json());
        return data.put("forecasts", history).put("training", training.json())
            .put("adaptiveLive", liveComparison.json())
            .put("liveQuality", liveQuality.json()).put("returnQuality", returnQuality.json())
            .put("model", model == null ? null : model.json())
            .put("liveExperience", experience == null ? JSONObject.NULL : experience.json());
    }

    void read(JSONObject data) throws JSONException {
        JSONArray history = data.getJSONArray("forecasts");
        for (int i = 0; i < history.length(); i++) forecasts.add(Forecast.read(history.getJSONObject(i)));
        training.read(data.optJSONObject("training"));
        liveComparison.read(data.optJSONObject("adaptiveLive"));
        liveQuality.read(data.optJSONObject("liveQuality"));
        returnQuality.read(data.optJSONObject("returnQuality"));
        JSONObject savedModel = data.optJSONObject("model");
        if (savedModel != null) model = LearningModel.read(savedModel);
        if (model == null && !forecasts.isEmpty()) throw new JSONException("Missing model for forecast horizon");
        JSONObject savedExperience = data.optJSONObject("liveExperience");
        if (savedExperience != null) experience = LiveLearning.read(savedExperience);
        else if (!forecasts.isEmpty()) prepareExperience();
    }

    private static final class ForwardReturns {
        private int count, covered;
        private long through;
        private double error, baseline;

        void add(Forecast forecast, double actual) {
            if (forecast.netReturn == null || forecast.reference < through) return;
            error += Math.abs(forecast.netReturn.close - actual) / forecast.price;
            baseline += Math.abs(forecast.price - actual) / forecast.price;
            if (forecast.netReturn.low <= actual && actual <= forecast.netReturn.high) covered++;
            through = forecast.target;
            count++;
        }

        JSONObject view() throws JSONException {
            return new JSONObject().put("windows", count)
                .put("mae", count == 0 ? JSONObject.NULL : error / count)
                .put("flatMae", count == 0 ? JSONObject.NULL : baseline / count)
                .put("coverage", count == 0 ? JSONObject.NULL : (double) covered / count);
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("count", count).put("covered", covered).put("through", through)
                .put("error", error).put("baseline", baseline);
        }

        void read(JSONObject data) {
            if (data == null) return;
            count = data.optInt("count");
            covered = data.optInt("covered");
            through = data.optLong("through");
            error = data.optDouble("error", 0);
            baseline = data.optDouble("baseline", 0);
        }
    }
}
