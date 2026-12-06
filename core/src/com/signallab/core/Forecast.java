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
    String status = "pending";
    double actual;

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model) {
        this(bar.at, issued, target, bar.close, model.calibrate(model.raw(features)), features,
            model.contributions(features), headlines);
    }

    private Forecast(long reference, long issued, long target, double price, double probability,
                     double[] features, double[] drivers, int headlines) {
        this.reference = reference;
        this.issued = issued;
        this.target = target;
        this.price = price;
        this.probability = probability;
        this.features = features;
        this.drivers = drivers;
        this.headlines = headlines;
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
            .put("actual", actual).put("headlines", headlines).put("factors", factors);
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
            features, drivers, data.optInt("headlines"));
        result.status = data.getString("status");
        result.actual = data.optDouble("actual", 0);
        return result;
    }
}
