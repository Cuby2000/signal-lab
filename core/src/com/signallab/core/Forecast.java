package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Forecast {
    final long reference, issued, target, paperCutoff;
    final double price, probability, estimate, priceOnly, withNews;
    final double lower, upper, gate;
    final String signal;
    final boolean marketSpike;
    final ReturnModel.Estimate netReturn, paperReturn;
    final LiveLearning.Prediction experience;
    final double[] features, drivers;
    final int headlines, gateChecks;
    private final Evidence evidence;
    String status = "pending";
    double actual;

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Horizon horizon) {
        this(bar, issued, target, features, headlines, model, horizon, null, ForecastComparison.Preference.ORIGINAL);
    }

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Horizon horizon,
             AdaptiveModel adaptive, ForecastComparison.Preference preference) {
        this(bar, issued, target, features, headlines, model, horizon, adaptive, preference, null, null);
    }

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Horizon horizon,
             AdaptiveModel adaptive, ForecastComparison.Preference preference, ForecastQuality live, ForecastQuality historical) {
        this(bar, issued, target, features, headlines, model, horizon, adaptive, preference, live, historical, null, null, 0);
    }

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Horizon horizon,
             AdaptiveModel adaptive, ForecastComparison.Preference preference, ForecastQuality live, ForecastQuality historical,
             ReturnModel.Estimate netReturn, ReturnModel.Estimate paperReturn, long paperCutoff) {
        this(bar, issued, target, features, headlines, model, horizon, adaptive, preference, live, historical,
            netReturn, paperReturn, paperCutoff, null);
    }

    Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model, Horizon horizon,
             AdaptiveModel adaptive, ForecastComparison.Preference preference, ForecastQuality live, ForecastQuality historical,
             ReturnModel.Estimate netReturn, ReturnModel.Estimate paperReturn, long paperCutoff, LiveLearning learner) {
        this(bar, issued, target, features, headlines, model, live, historical, netReturn, paperReturn, paperCutoff,
            new IssuedCall(new Evidence(model, features, horizon, adaptive, preference), features, learner,
                signalQuality(live, historical)));
    }

    private Forecast(Bar bar, long issued, long target, double[] features, int headlines, LearningModel model,
                     ForecastQuality live, ForecastQuality historical, ReturnModel.Estimate netReturn, ReturnModel.Estimate paperReturn,
                     long paperCutoff, IssuedCall call) {
        this(bar.at, issued, target, bar.close, call.probability, model.estimateClose(bar.close, call.probability), features,
            model.contributions(features, call.evidence.newsInfluence), headlines, call.evidence,
            call.gate, call.gateChecks,
            interval(model.estimateClose(bar.close, call.probability), live, historical), null, netReturn, paperReturn, paperCutoff,
            call.experience);
    }

    private Forecast(long reference, long issued, long target, double price, double probability, double estimate,
                     double[] features, double[] drivers, int headlines, Evidence evidence, double gate, int gateChecks,
                     double[] interval, String savedSignal, ReturnModel.Estimate netReturn, ReturnModel.Estimate paperReturn,
                     long paperCutoff, LiveLearning.Prediction experience) {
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
        this.gate = gate;
        this.gateChecks = gateChecks;
        this.netReturn = netReturn;
        this.paperReturn = paperReturn;
        this.paperCutoff = paperCutoff;
        this.experience = experience;
        this.lower = interval == null ? Double.NaN : interval[0];
        this.upper = interval == null ? Double.NaN : interval[1];
        marketSpike = features.length > LearningModel.RELATIVE_VOLUME && ReturnTraining.marketSpike(features);
        signal = savedSignal != null ? savedSignal : marketSpike || ForecastQuality.confidence(probability) < gate ?
            "neutral" : probability > 0.5 ? "up" : "down";
        priceOnly = evidence == null ? Double.NaN : evidence.priceOnly;
        withNews = evidence == null ? Double.NaN : evidence.withNews;
    }

    static ForecastQuality signalQuality(ForecastQuality live, ForecastQuality historical) {
        if (live == null || live.count() >= ForecastQuality.MINIMUM_CHECKS || historical == null) return live;
        return historical;
    }

    private static double[] interval(double estimate, ForecastQuality live, ForecastQuality historical) {
        double[] verified = live == null ? null : live.interval(estimate);
        return verified != null || historical == null ? verified : historical.interval(estimate);
    }

    void recordQuality(ForecastQuality quality, double close) {
        quality.add(reference, target, probability, estimate, price, close, lower, upper);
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

    void compare(ForecastComparison comparison) {
        if (evidence != null && Double.isFinite(evidence.adaptive) && Double.isFinite(evidence.legacyPrice)
            && Double.isFinite(evidence.baseline) &&
            ("correct".equals(status) || "missed".equals(status))) {
            comparison.add(reference, target, evidence.adaptive, evidence.legacyPrice, evidence.baseline, actual > price);
        }
    }

    JSONObject view() throws JSONException {
        JSONArray factors = new JSONArray();
        for (int i = 0; i < drivers.length; i++) {
            factors.put(new JSONObject().put("label", LearningModel.SIGNALS[i])
                .put("value", drivers[i]).put("signal", features[i + 1]));
        }
        return fields().put("factors", factors).put("experience", experience == null ? JSONObject.NULL : experience.view());
    }

    private JSONObject fields() throws JSONException {
        return new JSONObject().put("reference", reference).put("issued", issued).put("target", target)
            .put("price", price).put("probability", probability).put("status", status)
            .put("estimate", Double.isFinite(estimate) ? estimate : JSONObject.NULL)
            .put("lower", Double.isFinite(lower) ? lower : JSONObject.NULL)
            .put("upper", Double.isFinite(upper) ? upper : JSONObject.NULL)
            .put("signal", signal).put("gate", gate < 1 ? gate : JSONObject.NULL).put("marketSpike", marketSpike)
            .put("gateChecks", gateChecks < 0 ? JSONObject.NULL : gateChecks)
            .put("minimumGateChecks", ForecastQuality.MINIMUM_CHECKS)
            .put("leaderSignal", features.length > LearningModel.LEADER ? features[LearningModel.LEADER] : 0)
            .put("actual", actual).put("headlines", headlines)
            .put("regime", AdaptiveModel.regimeLabel(features))
            .put("evidence", evidence == null ? JSONObject.NULL : evidence.json())
            .put("netReturn", netReturn == null ? JSONObject.NULL : netReturn.json());
    }

    JSONObject json() throws JSONException {
        return fields().put("features", LearningModel.vector(features))
            .put("drivers", LearningModel.vector(drivers))
            .put("paperReturn", paperReturn == null ? JSONObject.NULL : paperReturn.json()).put("paperCutoff", paperCutoff)
            .put("experience", experience == null ? JSONObject.NULL : experience.json());
    }

    static Forecast read(JSONObject data) throws JSONException {
        double[] features = LearningModel.vector(data.getJSONArray("features"));
        double[] drivers = LearningModel.vector(data.getJSONArray("drivers"));
        if (!((features.length == LearningModel.EVENT && drivers.length == LearningModel.SIGNALS.length - 1) ||
            ((features.length == LearningModel.EVENT + 1 || features.length == LearningModel.LEADER || features.length == LearningModel.FEATURE_COUNT)
                && drivers.length == LearningModel.SIGNALS.length))) {
            throw new JSONException("Unsupported forecast dimensions");
        }
        if (features.length == LearningModel.EVENT) {
            features = Arrays.copyOf(features, LearningModel.EVENT + 1);
            drivers = Arrays.copyOf(drivers, LearningModel.SIGNALS.length);
        }
        features = Arrays.copyOf(features, LearningModel.FEATURE_COUNT);
        Forecast result = new Forecast(data.getLong("reference"), data.getLong("issued"),
            data.getLong("target"), data.getDouble("price"), data.getDouble("probability"),
            data.optDouble("estimate", Double.NaN), features, drivers,
            data.optInt("headlines"), Evidence.read(data.optJSONObject("evidence")), data.optDouble("gate", 1), data.optInt("gateChecks", -1),
            data.isNull("lower") || data.isNull("upper") ? null : new double[] {data.getDouble("lower"), data.getDouble("upper")},
            data.optString("signal", "neutral"), ReturnModel.Estimate.read(data.optJSONObject("netReturn")),
            ReturnModel.Estimate.read(data.optJSONObject("paperReturn")), data.optLong("paperCutoff"),
            LiveLearning.Prediction.read(data.optJSONObject("experience")));
        result.status = data.getString("status");
        result.actual = data.optDouble("actual", 0);
        return result;
    }

    private static final class IssuedCall {
        final Evidence evidence;
        final LiveLearning.Prediction experience;
        final double probability, gate;
        final int gateChecks;

        IssuedCall(Evidence evidence, double[] features, LiveLearning learner, ForecastQuality quality) {
            this.evidence = evidence;
            double incumbent = evidence.calibrated();
            experience = learner == null ? null : learner.predict(features, incumbent);
            probability = experience == null ? incumbent : experience.probability();
            gate = quality == null ? 1 : quality.threshold();
            gateChecks = quality == null ? -1 : quality.count();
        }
    }

    private static final class Evidence {
        final double raw, weight;
        final double priceOnly, withNews, newsInfluence;
        final double adaptive, blendWeight, legacyPrice, baseline;
        final String blendMethod;
        final int historical, live;

        Evidence(LearningModel model, double[] features, Horizon horizon, AdaptiveModel candidate,
                 ForecastComparison.Preference preference) {
            this(model.newsProbability(features, model.newsScore.influence(horizon)), model.confidenceWeight(horizon),
                model.validation.total, model.resolved.total,
                LearningModel.hasNews(features) ? model.calibrate(model.priceProbability(features), horizon) : Double.NaN,
                LearningModel.hasNews(features) ? model.calibrate(model.newsProbability(features, 1), horizon) : Double.NaN,
                model.newsScore.influence(horizon), candidate == null ? Double.NaN : candidate.guess(features).probability,
                preference.weight, preference.method.name(), model.calibrate(model.priceProbability(features), horizon),
                candidate == null ? Double.NaN : candidate.baseRate());
        }

        double calibrated() {
            double legacy = 0.5 + (raw - 0.5) * weight;
            if (blendWeight == 0) return legacy;
            double alternative;
            switch (blendMethod) {
                case "ADAPTIVE": alternative = adaptive; break;
                case "UP_RATE": alternative = baseline; break;
                case "NEUTRAL": alternative = 0.5; break;
                default: return legacy;
            }
            return Math.max(0.01, Math.min(0.99, legacy + blendWeight * (alternative - legacyPrice)));
        }

        Evidence(double raw, double weight, int historical, int live, double priceOnly, double withNews, double newsInfluence,
                 double adaptive, double blendWeight, String blendMethod, double legacyPrice, double baseline) {
            this.raw = raw;
            this.weight = weight;
            this.historical = historical;
            this.live = live;
            this.priceOnly = priceOnly;
            this.withNews = withNews;
            this.newsInfluence = newsInfluence;
            this.adaptive = adaptive;
            this.blendWeight = blendWeight;
            this.blendMethod = blendMethod;
            this.legacyPrice = legacyPrice;
            this.baseline = baseline;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("raw", raw).put("weight", weight)
                .put("historical", historical).put("live", live)
                .put("priceOnly", Double.isFinite(priceOnly) ? priceOnly : JSONObject.NULL)
                .put("withNews", Double.isFinite(withNews) ? withNews : JSONObject.NULL).put("newsInfluence", newsInfluence)
                .put("adaptive", Double.isFinite(adaptive) ? adaptive : JSONObject.NULL)
                .put("blendWeight", blendWeight).put("blendMethod", blendMethod)
                .put("legacyPrice", Double.isFinite(legacyPrice) ? legacyPrice : JSONObject.NULL)
                .put("baseline", Double.isFinite(baseline) ? baseline : JSONObject.NULL);
        }

        static Evidence read(JSONObject evidence) throws JSONException {
            if (evidence == null) return null;
            return new Evidence(evidence.getDouble("raw"), evidence.getDouble("weight"),
                evidence.getInt("historical"), evidence.getInt("live"), evidence.optDouble("priceOnly", Double.NaN),
                evidence.optDouble("withNews", Double.NaN), evidence.optDouble("newsInfluence", 0),
                evidence.optDouble("adaptive", Double.NaN), evidence.optDouble("blendWeight", 0), evidence.optString("blendMethod"),
                evidence.optDouble("legacyPrice", Double.NaN), evidence.optDouble("baseline", Double.NaN));
        }
    }
}
