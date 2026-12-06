package com.signallab.core;

import com.signallab.core.Market.Bar;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Forecast {
    final long reference, issued, target;
    final double price, probability;
    final double[] features, drivers;
    final int headlines;
    private final Evidence evidence;
    String status = "pending";
    double actual;

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model) {
        this(bar, issued, target, features, headlines, model.contributions(features), new Evidence(model, features));
    }

    private Forecast(Bar bar, long issued, long target, double[] features, int headlines, double[] drivers, Evidence evidence) {
        this(bar.at, issued, target, bar.close, 0.5 + (evidence.raw - 0.5) * evidence.weight,
            features, drivers, headlines, evidence);
    }

    private Forecast(long reference, long issued, long target, double price, double probability,
                     double[] features, double[] drivers, int headlines, Evidence evidence) {
        this.reference = reference;
        this.issued = issued;
        this.target = target;
        this.price = price;
        this.probability = probability;
        this.features = features;
        this.drivers = drivers;
        this.headlines = headlines;
        this.evidence = evidence;
    }

    void settle(double close, LearningModel model) {
        actual = close;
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
        return new JSONObject().put("reference", reference).put("issued", issued).put("target", target)
            .put("price", price).put("probability", probability).put("status", status)
            .put("actual", actual).put("headlines", headlines).put("factors", factors)
            .put("evidence", evidence == null ? JSONObject.NULL : evidence.json());
    }

    JSONObject json() throws JSONException {
        return view().put("features", LearningModel.vector(features))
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
            features, drivers, data.optInt("headlines"), Evidence.read(data.optJSONObject("evidence")));
        result.status = data.getString("status");
        result.actual = data.optDouble("actual", 0);
        return result;
    }

    private static final class Evidence {
        final double raw, weight;
        final int historical, live;

        Evidence(LearningModel model, double[] features) {
            this(model.raw(features), model.confidenceWeight(), model.validation.total, model.resolved.total);
        }

        Evidence(double raw, double weight, int historical, int live) {
            this.raw = raw;
            this.weight = weight;
            this.historical = historical;
            this.live = live;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("raw", raw).put("weight", weight)
                .put("historical", historical).put("live", live);
        }

        static Evidence read(JSONObject evidence) throws JSONException {
            if (evidence == null) return null;
            return new Evidence(evidence.getDouble("raw"), evidence.getDouble("weight"),
                evidence.getInt("historical"), evidence.getInt("live"));
        }
    }
}
