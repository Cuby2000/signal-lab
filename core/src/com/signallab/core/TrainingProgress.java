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
    private double errorSum;
    private double groupSum;
    private int groupCount;

    TrainingProgress(long started, int total) {
        this.started = started;
        this.total = total;
        phase = total > 0 ? "replaying" : "idle";
    }

    synchronized void focus(Market market, Horizon horizon) {
        this.market = market.name();
        this.horizon = horizon.label;
    }

    synchronized void example(double error) {
        examples++;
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
            .put("meanError", examples == 0 ? JSONObject.NULL : errorSum / examples)
            .put("trace", trace).toString();
    }
}
