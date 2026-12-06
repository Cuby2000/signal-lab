package com.signallab.core;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class TrainingProgress {
    private static final int GROUP_SIZE = 4;
    private final long started;
    private final int total;
    private final List<Double> errors = new ArrayList<>();
    private String phase;
    private String market = "";
    private String horizon = "";
    private int completed;
    private int examples;
    private int scored;
    private double errorSum;
    private double groupSum;
    private int groupCount;
    private Trial trial;

    TrainingProgress(long started, int total) {
        this.started = started;
        this.total = total;
        phase = total > 0 ? "replaying" : "idle";
    }

    synchronized void focus(Market market, Horizon horizon) {
        this.market = market.name();
        this.horizon = horizon.label;
    }

    synchronized void guess(double[] graph, long referenceAt, double reference, long target, double up, int news) {
        trial = new Trial(market, horizon, graph, referenceAt, reference, target, up, news);
    }

    synchronized void reveal(double close, double error) {
        if (trial != null) trial.revealed = close;
        examples++;
        if (!Double.isFinite(error)) return;
        scored++;
        errorSum += error;
        groupSum += error;
        groupCount++;
        if (groupCount == GROUP_SIZE) {
            errors.add(groupSum / groupCount);
            groupSum = 0;
            groupCount = 0;
        }
    }

    synchronized void completedHorizon() {
        completed++;
    }

    synchronized void phase(String value) {
        phase = value;
    }

    synchronized String json() throws JSONException {
        JSONArray trace = new JSONArray();
        for (double error : errors) trace.put(error);
        if (groupCount > 0) trace.put(groupSum / groupCount);
        return new JSONObject().put("started", started).put("phase", phase)
            .put("market", market).put("horizon", horizon)
            .put("completed", completed).put("total", total).put("examples", examples)
            .put("meanError", scored == 0 ? JSONObject.NULL : errorSum / scored)
            .put("trace", trace).put("trial", trial == null ? JSONObject.NULL : trial.json()).toString();
    }

    private static final class Trial {
        final double[] graph;
        final String market, horizon;
        final long referenceAt, target;
        final double reference, up;
        final int news;
        double revealed;

        Trial(String market, String horizon, double[] graph, long referenceAt, double reference, long target, double up, int news) {
            this.market = market;
            this.horizon = horizon;
            this.graph = graph;
            this.referenceAt = referenceAt;
            this.reference = reference;
            this.target = target;
            this.up = up;
            this.news = news;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("market", market).put("horizon", horizon)
                .put("graph", LearningModel.vector(graph)).put("referenceAt", referenceAt)
                .put("reference", reference).put("target", target).put("up", up).put("news", news)
                .put("revealed", revealed > 0 ? revealed : JSONObject.NULL);
        }
    }
}
