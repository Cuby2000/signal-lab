package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.PaperPortfolio.Candidate;
import com.signallab.core.PaperPortfolio.Mark;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Records live return forecasts and their baselines before their target prices are known. */
final class ForwardTest {
    private static final int MOMENTUM_BARS = 5;
    private static final int MAX_POINTS = 1_000;
    private static final int RECENT_PER_LANE = 4;
    private final long since;
    private final PaperPortfolio model, momentum;
    private final EnumMap<Market, EnumMap<Horizon, Lane>> lanes = new EnumMap<>(Market.class);
    private final List<double[]> curve = new ArrayList<>();

    ForwardTest(long since) {
        this(since, new PaperPortfolio(since), new PaperPortfolio(since));
        curve.add(new double[] {since, PaperPortfolio.START, PaperPortfolio.START});
    }

    private ForwardTest(long since, PaperPortfolio model, PaperPortfolio momentum) {
        this.since = since;
        this.model = model;
        this.momentum = momentum;
    }

    boolean advance(EnumMap<Market, InstrumentState> instruments, long now) throws JSONException {
        List<Candidate> modelOrders = new ArrayList<>(), trendOrders = new ArrayList<>();
        boolean changed = false;
        for (InstrumentState instrument : instruments.values()) {
            Market market = instrument.market;
            Mark available = PaperPortfolio.quote(instrument, now, true);
            for (HorizonState state : instrument.horizons.values()) {
                Horizon horizon = state.horizon;
                Forecast forecast = state.latest();
                Lane lane = lane(market, horizon);
                List<Bar> bars = PaperPortfolio.source(instrument, horizon);
                changed |= enroll(lane, horizon, forecast, bars, now);
                for (Iterator<Trial> pending = lane.pending.iterator(); pending.hasNext();) {
                    Trial trial = pending.next();
                    if (trial.entry == null && PaperPortfolio.eligibleEntry(available, horizon, trial.reference,
                            trial.issued, trial.target, now)) {
                        trial.entry = available;
                        trial.entryObserved = now;
                        changed = true;
                        if (!trial.spike) {
                            order(modelOrders, market, horizon, trial, trial.model, available);
                            order(trendOrders, market, horizon, trial, trial.momentum(), available);
                        }
                    }
                    if (trial.target > now) continue;
                    Bar close = PaperPortfolio.firstAtOrAfter(bars, trial.target);
                    if (close != null && close.at == trial.target) {
                        trial.actual = close.close;
                        lane.score(trial);
                    } else if (now - trial.target > horizon.closeGrace()) {
                        lane.missing++;
                        if (trial.entry == null) lane.noEntry++;
                    } else {
                        continue;
                    }
                    pending.remove();
                    changed = true;
                }
            }
        }
        boolean orders = model.advanceForward(instruments, now, modelOrders);
        orders |= momentum.advanceForward(instruments, now, trendOrders);
        double[] previous = curve.get(curve.size() - 1);
        double m = model.auditEquity(), t = momentum.auditEquity();
        if (orders || (m != previous[1] || t != previous[2]) && now - previous[0] >= Market.MINUTE) {
            recordCurve(previous, now, m, t);
            changed = true;
        }
        return changed;
    }

    boolean needsQuote(Market market, Horizon horizon, long now) {
        for (Trial trial : lane(market, horizon).pending) {
            if (trial.entry == null && now < trial.target && now - trial.issued <= 2 * Market.MINUTE &&
                now >= ReturnTraining.earliestCryptoEntry(horizon, trial.reference)) return true;
        }
        return false;
    }

    private boolean enroll(Lane lane, Horizon horizon, Forecast forecast, List<Bar> bars, long now) {
        if (forecast == null || forecast.netReturn == null || forecast.issued < since || forecast.issued > now ||
            forecast.target <= now || forecast.reference < lane.nextReference || !"pending".equals(forecast.status)) return false;
        double trend = momentumTarget(bars, horizon, forecast);
        if (!Double.isFinite(trend) || trend <= 0) return false;
        lane.pending.add(new Trial(forecast, trend));
        lane.nextReference = forecast.target;
        return true;
    }

    private static double momentumTarget(List<Bar> bars, Horizon horizon, Forecast forecast) {
        // Forecasts can be restored while the chart already contains a later candle.
        // Start at the exact reference and walk backward through the five known intervals.
        int index = PaperPortfolio.indexAtOrAfter(bars, forecast.reference);
        if (index < MOMENTUM_BARS || index == bars.size() || bars.get(index).at != forecast.reference) return Double.NaN;
        for (int i = index - MOMENTUM_BARS + 1; i <= index; i++) {
            long previous = bars.get(i - 1).at;
            long next = horizon.crypto ? previous + horizon.step : Sessions.nextClose(previous);
            if (bars.get(i).at != next) return Double.NaN;
        }
        double change = Math.log(forecast.price / bars.get(index - MOMENTUM_BARS).close);
        double projection = change * Math.sqrt((double) horizon.bars / MOMENTUM_BARS);
        return forecast.price * Math.exp(Math.max(-0.25, Math.min(0.25, projection)));
    }

    private static void order(List<Candidate> orders, Market market, Horizon horizon, Trial trial, ReturnModel.Estimate estimate, Mark mark) {
        int side = estimate.side(market, mark.price, mark.spread);
        if (side != 0) orders.add(new Candidate(market, horizon, trial.issued, trial.target, trial.probability,
            mark, side, estimate.net(market, side, mark.price, mark.spread)));
    }

    private void recordCurve(double[] previous, long now, double m, double t) {
        if (now <= previous[0]) {
            previous[1] = m;
            previous[2] = t;
            return;
        }
        curve.add(new double[] {now, m, t});
        if (curve.size() > MAX_POINTS) {
            for (int i = curve.size() / 2 - 1; i > 0; i -= 2) curve.remove(i);
        }
    }

    private Lane lane(Market market, Horizon horizon) {
        return lanes.computeIfAbsent(market, ignored -> new EnumMap<>(Horizon.class))
            .computeIfAbsent(horizon, ignored -> new Lane());
    }

    JSONObject view() throws JSONException {
        Score all = new Score();
        JSONArray groups = new JSONArray();
        List<JSONObject> recent = new ArrayList<>();
        int pending = 0;
        for (Market market : lanes.keySet()) {
            for (Horizon horizon : lanes.get(market).keySet()) {
                Lane lane = lane(market, horizon);
                if (!lane.active()) continue;
                all.merge(lane);
                pending += lane.pending.size();
                groups.put(lane.view(lane.pending.size()).put("market", market.name())
                    .put("horizon", horizon.id).put("label", horizon.label));
                for (Trial trial : lane.recent) recent.add(trial.view().put("market", market.name())
                    .put("horizon", horizon.id).put("label", horizon.label));
            }
        }
        recent.sort(Comparator.comparingLong((JSONObject row) -> row.optLong("target")).reversed());
        return new JSONObject().put("since", since).put("start", PaperPortfolio.START)
            .put("all", all.view(pending)).put("groups", groups).put("recent", new JSONArray(recent))
            .put("model", model.forwardView()).put("momentum", momentum.forwardView()).put("curve", curve());
    }

    JSONObject json() throws JSONException {
        JSONArray saved = new JSONArray();
        for (Market market : lanes.keySet()) {
            for (Horizon horizon : lanes.get(market).keySet()) {
                Lane lane = lane(market, horizon);
                if (lane.active()) saved.put(lane.json().put("market", market.name()).put("horizon", horizon.name()));
            }
        }
        return new JSONObject().put("since", since).put("model", model.json())
            .put("momentum", momentum.json()).put("curve", curve()).put("lanes", saved);
    }

    private JSONArray curve() throws JSONException {
        JSONArray points = new JSONArray();
        for (double[] point : curve) points.put(LearningModel.vector(point));
        return points;
    }

    static ForwardTest read(JSONObject data) throws JSONException {
        ForwardTest test = new ForwardTest(data.getLong("since"), PaperPortfolio.read(data.getJSONObject("model")),
            PaperPortfolio.read(data.getJSONObject("momentum")));
        JSONArray points = data.getJSONArray("curve");
        for (int i = 0; i < points.length(); i++) {
            double[] point = LearningModel.vector(points.getJSONArray(i));
            if (point.length != 3) throw new JSONException("Invalid forward-test equity point");
            test.curve.add(point);
        }
        if (test.curve.isEmpty()) throw new JSONException("Missing forward-test equity");
        JSONArray saved = data.getJSONArray("lanes");
        for (int i = 0; i < saved.length(); i++) {
            JSONObject row = saved.getJSONObject(i);
            test.lane(Market.valueOf(row.getString("market")), Horizon.valueOf(row.getString("horizon"))).read(row);
        }
        return test;
    }

    private static class Score {
        int count, covered, missing, noEntry;
        double modelError, flatError, momentumError;

        void merge(Score other) {
            count += other.count;
            covered += other.covered;
            missing += other.missing;
            noEntry += other.noEntry;
            modelError += other.modelError;
            flatError += other.flatError;
            momentumError += other.momentumError;
        }

        JSONObject view(int pending) throws JSONException {
            return new JSONObject().put("scored", count).put("pending", pending).put("missing", missing).put("noEntry", noEntry)
                .put("modelMae", count == 0 ? JSONObject.NULL : modelError / count)
                .put("flatMae", count == 0 ? JSONObject.NULL : flatError / count)
                .put("momentumMae", count == 0 ? JSONObject.NULL : momentumError / count)
                .put("coverage", count == 0 ? JSONObject.NULL : (double) covered / count);
        }
    }

    private static final class Lane extends Score {
        long nextReference;
        final List<Trial> pending = new ArrayList<>(), recent = new ArrayList<>();

        boolean active() { return nextReference > 0; }

        void score(Trial trial) {
            count++;
            if (trial.entry == null) noEntry++;
            modelError += Math.abs(trial.actual - trial.model.close) / trial.price;
            flatError += Math.abs(trial.actual - trial.price) / trial.price;
            momentumError += Math.abs(trial.actual - trial.trend) / trial.price;
            if (trial.actual >= trial.model.low && trial.actual <= trial.model.high) covered++;
            recent.add(trial);
            if (recent.size() > RECENT_PER_LANE) recent.remove(0);
        }

        JSONObject json() throws JSONException {
            JSONArray awaited = new JSONArray(), settled = new JSONArray();
            for (Trial trial : pending) awaited.put(trial.json());
            for (Trial trial : recent) settled.put(trial.json());
            return new JSONObject().put("nextReference", nextReference).put("scored", count).put("covered", covered)
                .put("missing", missing).put("noEntry", noEntry).put("modelError", modelError)
                .put("flatError", flatError).put("momentumError", momentumError)
                .put("pending", awaited).put("recent", settled);
        }

        void read(JSONObject json) throws JSONException {
            nextReference = json.getLong("nextReference");
            count = json.getInt("scored");
            covered = json.getInt("covered");
            missing = json.getInt("missing");
            noEntry = json.getInt("noEntry");
            modelError = json.getDouble("modelError");
            flatError = json.getDouble("flatError");
            momentumError = json.getDouble("momentumError");
            JSONArray savedPending = json.getJSONArray("pending"), savedRecent = json.getJSONArray("recent");
            for (int i = 0; i < savedPending.length(); i++) pending.add(new Trial(savedPending.getJSONObject(i)));
            for (int i = 0; i < savedRecent.length(); i++) recent.add(new Trial(savedRecent.getJSONObject(i)));
        }
    }

    private static final class Trial {
        final long reference, issued, target;
        final double price, trend, probability;
        final boolean spike;
        final ReturnModel.Estimate model;
        Mark entry;
        long entryObserved;
        double actual;

        Trial(Forecast forecast, double trend) {
            reference = forecast.reference;
            issued = forecast.issued;
            target = forecast.target;
            price = forecast.price;
            probability = forecast.probability;
            spike = forecast.marketSpike;
            model = forecast.netReturn;
            this.trend = trend;
        }

        Trial(JSONObject json) throws JSONException {
            reference = json.getLong("reference");
            issued = json.getLong("issued");
            target = json.getLong("target");
            price = json.getDouble("price");
            trend = json.getDouble("trend");
            probability = json.getDouble("probability");
            spike = json.getBoolean("spike");
            model = ReturnModel.Estimate.read(json.getJSONObject("model"));
            actual = json.getDouble("actual");
            if (!json.isNull("entry")) {
                JSONObject mark = json.getJSONObject("entry");
                entry = new Mark(mark.getLong("at"), mark.getDouble("price"), mark.getDouble("spread"), mark.optBoolean("quote"));
                entryObserved = mark.getLong("observed");
            }
        }

        ReturnModel.Estimate momentum() {
            return new ReturnModel.Estimate(trend, trend - (model.close - model.low), trend + (model.high - model.close));
        }

        JSONObject view() throws JSONException {
            return new JSONObject().put("issued", issued).put("target", target).put("referencePrice", price)
                .put("predicted", model.close).put("trend", trend).put("actual", actual)
                .put("entry", entry == null ? JSONObject.NULL :
                    new JSONObject().put("at", entry.at).put("observed", entryObserved)
                        .put("price", entry.price).put("spread", entry.spread).put("quote", entry.quote));
        }

        JSONObject json() throws JSONException {
            return view().put("reference", reference).put("price", price).put("spike", spike)
                .put("model", model.json()).put("probability", probability);
        }
    }
}
