package com.signallab.core;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class TrainingProgress {
    private static final int GROUP_SIZE = 64;
    private final long started;
    private final int total;
    private final List<double[]> trace = new ArrayList<>();
    private final List<Run> runs = new ArrayList<>();
    private final List<Trial> recentTrials = new ArrayList<>();
    private String phase;
    private long ended;
    private int completed, examples, scored, trained, skipped, checkpoints, returnLabels;
    private double modelError, legacyError, baselineError;
    private Run current;
    private Trial trial;

    TrainingProgress(long started, int total) {
        this.started = started;
        this.total = total;
        phase = total > 0 ? "preparing" : "idle";
    }

    synchronized void focus(Market market, Horizon horizon) {
        phase = "replaying";
        current = new Run(market.name(), horizon.label);
        runs.add(current);
    }

    synchronized void returnLabels(int count) {
        returnLabels += count;
    }

    synchronized void trained(int count) {
        trained += count;
        current.trained += count;
    }

    synchronized void skipped() {
        skipped++;
        current.skipped++;
    }

    synchronized int currentLessons() {
        return current.trained;
    }

    synchronized int lessons() {
        return trained;
    }

    synchronized void saved() {
        checkpoints++;
    }

    synchronized void guess(ReplaySeries series, int reference, long target, AdaptiveModel.Guess guess, double[] inputs, int news) {
        trial = new Trial(current.market, current.horizon, series, reference, target, guess, inputs, news);
    }

    synchronized void updated(double probability) {
        if (trial != null) trial.updated = probability;
    }

    synchronized void reveal(double close, double model, double legacy, double baseline) {
        trial.revealed = close;
        examples++;
        current.examples++;
        if (!Double.isFinite(model) || close == trial.reference) return;
        double actual = close > trial.reference ? 1 : 0;
        double modelLoss = square(model - actual);
        scored++;
        modelError += modelLoss;
        legacyError += square(legacy - actual);
        baselineError += square(baseline - actual);
        current.scored++;
        current.error += modelLoss;
        if (scored % GROUP_SIZE == 0) trace.add(errors());
    }

    private static double square(double value) {
        return value * value;
    }

    private double[] errors() {
        return new double[] {modelError / scored, legacyError / scored, baselineError / scored};
    }

    synchronized void completedHorizon(String status) {
        if (trial != null && trial.revealed > 0 && (recentTrials.isEmpty() || recentTrials.get(recentTrials.size() - 1) != trial)) {
            trial.detach();
            recentTrials.add(trial);
            if (recentTrials.size() > 16) recentTrials.remove(0);
        }
        current.done = true;
        current.status = status;
        completed++;
    }

    synchronized void phase(String value) {
        phase = value;
        if ("complete".equals(value) || "empty".equals(value) || "failed".equals(value) || "superseded".equals(value)) {
            ended = System.currentTimeMillis();
            if (trial != null) trial.detach();
        }
    }

    synchronized String json() throws JSONException {
        JSONArray chart = new JSONArray();
        for (double[] point : trace) chart.put(LearningModel.vector(point));
        if (scored % GROUP_SIZE > 0) chart.put(LearningModel.vector(errors()));
        JSONArray activity = new JSONArray();
        for (Run run : runs) activity.put(run.json());
        JSONArray recent = new JSONArray();
        for (Trial sample : recentTrials) recent.put(sample.json());
        long elapsed = started == 0 ? 0 : Math.max(0, (ended > 0 ? ended : System.currentTimeMillis()) - started);
        return new JSONObject().put("started", started).put("phase", phase).put("elapsed", elapsed)
            .put("market", current == null ? "" : current.market).put("horizon", current == null ? "" : current.horizon)
            .put("completed", completed).put("total", total).put("examples", examples).put("scored", scored)
            .put("trained", trained).put("returnLabels", returnLabels).put("skipped", skipped).put("checkpoints", checkpoints)
            .put("meanError", scored == 0 ? JSONObject.NULL : modelError / scored)
            .put("legacyError", scored == 0 ? JSONObject.NULL : legacyError / scored)
            .put("baselineError", scored == 0 ? JSONObject.NULL : baselineError / scored)
            .put("trace", chart).put("activity", activity)
            .put("recentTrials", recent).put("models", new JSONArray(java.util.Arrays.asList(AdaptiveModel.MODEL_LABELS)))
            .put("trial", trial == null ? JSONObject.NULL : trial.json()).toString();
    }

    private static final class Run {
        final String market, horizon;
        int examples, scored, trained, skipped;
        String status = "running";
        double error;
        boolean done;

        Run(String market, String horizon) {
            this.market = market;
            this.horizon = horizon;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("market", market).put("horizon", horizon)
                .put("examples", examples).put("scored", scored).put("done", done)
                .put("trained", trained).put("skipped", skipped).put("status", status)
                .put("error", scored == 0 ? JSONObject.NULL : error / scored);
        }
    }

    private static final class Trial {
        ReplaySeries series;
        double[] graph;
        final int index;
        final String market, horizon;
        final long referenceAt, target;
        final double reference, up;
        final double[] parts, shares, inputs;
        final int news;
        double revealed;
        double updated = Double.NaN;

        Trial(String market, String horizon, ReplaySeries series, int index, long target, AdaptiveModel.Guess guess,
              double[] inputs, int news) {
            this.market = market;
            this.horizon = horizon;
            this.series = series;
            this.index = index;
            this.referenceAt = series.bars.get(index).at;
            this.reference = series.bars.get(index).close;
            this.target = target;
            this.up = guess.probability;
            this.parts = guess.parts;
            this.shares = guess.shares;
            this.inputs = inputs;
            this.news = news;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("market", market).put("horizon", horizon)
                .put("graph", LearningModel.vector(series == null ? graph : series.graphThrough(index))).put("referenceAt", referenceAt)
                .put("reference", reference).put("target", target).put("up", up).put("news", news)
                .put("revealed", revealed > 0 ? revealed : JSONObject.NULL)
                .put("parts", LearningModel.vector(parts)).put("shares", LearningModel.vector(shares))
                .put("inputs", LearningModel.vector(inputs))
                .put("updated", Double.isFinite(updated) ? updated : JSONObject.NULL);
        }

        void detach() {
            if (series == null) return;
            graph = series.graphThrough(index);
            series = null;
        }
    }
}
