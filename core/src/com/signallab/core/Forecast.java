package com.signallab.core;

import com.signallab.core.Market.Bar;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Forecast {
    final long reference, issued, target;
    final double price, probability, estimate, priceOnly, withNews;
    final double[] features, drivers;
    final int headlines;
    private final Evidence evidence;
    String status = "pending";
    double actual;

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Horizon horizon) {
        this(bar, issued, target, features, headlines, model, new Evidence(model, features, horizon));
    }

    private Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Evidence evidence) {
        this(bar.at, issued, target, bar.close, evidence.calibrated(),
            model.estimateClose(bar.close, evidence.calibrated()), features,
            model.contributions(features, evidence.newsInfluence), headlines, evidence);
    }

    private Forecast(long reference, long issued, long target, double price, double probability, double estimate,
                     double[] features, double[] drivers, int headlines, Evidence evidence) {
        this.reference = reference;
        this.issued = issued;
        this.target = target;
        this.price = price;
        this.probability = probability;
        this.estimate = estimate;
        this.features = features;
        this.drivers = drivers;
        this.headlines = headlines;
        this.evidence = evidence;
        priceOnly = evidence == null ? Double.NaN : evidence.priceOnly;
        withNews = evidence == null ? Double.NaN : evidence.withNews;
    }

    void settle(double close, LearningModel model) {
        actual = close;
        model.observeClose(this, close);
        if (price == close) {
            status = "flat";
            return;
        }
        boolean up = close > price;
        status = (probability >= 0.5) == up ? "correct" : "missed";
        model.learn(this, up);
    }

    JSONObject view() throws JSONException {
        JSONArray factors = new JSONArray();
        for (int i = 0; i < drivers.length; i++) {
            factors.put(new JSONObject().put("label", LearningModel.SIGNALS[i])
                .put("value", drivers[i]).put("signal", features[i + 1]));
        }
        return fields().put("factors", factors);
    }

    private JSONObject fields() throws JSONException {
        return new JSONObject().put("reference", reference).put("issued", issued).put("target", target)
            .put("price", price).put("probability", probability).put("status", status)
            .put("estimate", Double.isFinite(estimate) ? estimate : JSONObject.NULL)
            .put("actual", actual).put("headlines", headlines)
            .put("evidence", evidence == null ? JSONObject.NULL : evidence.json());
    }

    JSONObject json() throws JSONException {
        return fields().put("features", LearningModel.vector(features))
            .put("drivers", LearningModel.vector(drivers));
    }

    static Forecast read(JSONObject data) throws JSONException {
        double[] features = LearningModel.vector(data.getJSONArray("features"));
        double[] drivers = LearningModel.vector(data.getJSONArray("drivers"));
        if (drivers.length != LearningModel.SIGNALS.length || features.length != drivers.length + 1) {
            throw new JSONException("Unsupported forecast dimensions");
        }
        Forecast result = new Forecast(data.getLong("reference"), data.getLong("issued"),
            data.getLong("target"), data.getDouble("price"), data.getDouble("probability"),
            data.optDouble("estimate", Double.NaN), features, drivers,
            data.optInt("headlines"), Evidence.read(data.optJSONObject("evidence")));
        result.status = data.getString("status");
        result.actual = data.optDouble("actual", 0);
        return result;
    }

    private static final class Evidence {
        final double raw, weight;
        final double priceOnly, withNews, newsInfluence;
        final int historical, live;

        Evidence(LearningModel model, double[] features, Horizon horizon) {
            this(model.newsProbability(features, model.newsScore.influence(horizon)), model.confidenceWeight(horizon),
                model.validation.total, model.resolved.total,
                Math.abs(features[LearningModel.NEWS]) >= 0.02 ? model.calibrate(model.priceProbability(features), horizon) : Double.NaN,
                Math.abs(features[LearningModel.NEWS]) >= 0.02 ? model.calibrate(model.newsProbability(features, 1), horizon) : Double.NaN,
                model.newsScore.influence(horizon));
        }

        double calibrated() {
            return 0.5 + (raw - 0.5) * weight;
        }

        Evidence(double raw, double weight, int historical, int live, double priceOnly, double withNews, double newsInfluence) {
            this.raw = raw;
            this.weight = weight;
            this.historical = historical;
            this.live = live;
            this.priceOnly = priceOnly;
            this.withNews = withNews;
            this.newsInfluence = newsInfluence;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("raw", raw).put("weight", weight)
                .put("historical", historical).put("live", live)
                .put("priceOnly", Double.isFinite(priceOnly) ? priceOnly : JSONObject.NULL)
                .put("withNews", Double.isFinite(withNews) ? withNews : JSONObject.NULL).put("newsInfluence", newsInfluence);
        }

        static Evidence read(JSONObject evidence) throws JSONException {
            if (evidence == null) return null;
            return new Evidence(evidence.getDouble("raw"), evidence.getDouble("weight"),
                evidence.getInt("historical"), evidence.getInt("live"), evidence.optDouble("priceOnly", Double.NaN),
                evidence.optDouble("withNews", Double.NaN), evidence.optDouble("newsInfluence", 0));
        }
    }
}
