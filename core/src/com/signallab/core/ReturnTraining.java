package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ReturnTraining {
    private static final int MIN_TRAIN = 48, MIN_EVALUATION = 20, MIN_TRADES = 16;
    private ReturnModel current = new ReturnModel();
    private ReturnModel locked;
    private long cursor, checkedAt, minuteAt;
    private Result qualification, verification;
    private int archiveRevision;
    private boolean redoMinutes;
    private final List<Trade> heldOutTrades = new ArrayList<>();

    void hourlyMinutesChanged() {
        redoMinutes = true;
    }

    static boolean supports(Horizon horizon) {
        return horizon != Horizon.ONE_MINUTE;
    }

    boolean needed(List<Bar> bars, List<Bar> minutes, Horizon horizon, int revision) {
        return supports(horizon) && bars.size() > LearningModel.WARMUP + horizon.bars &&
            (redoMinutes || revision != archiveRevision || checkedAt < bars.get(bars.size() - 1).at ||
                horizon == Horizon.ONE_HOUR && !minutes.isEmpty() && minuteAt < minutes.get(minutes.size() - 1).at &&
                    minuteAt < bars.get(bars.size() - 1).at);
    }

    int update(Market market, Horizon horizon, ReplaySeries series, List<Bar> minutes, int revision, TrainingProgress progress) {
        List<Bar> bars = series.bars;
        int limit = bars.size() - 1;
        if (redoMinutes || revision != archiveRevision) {
            redoMinutes = false;
            current = new ReturnModel();
            cursor = checkedAt = 0;
            archiveRevision = revision;
        }
        int learned = 0;
        long availableMinutes = minutes.isEmpty() ? 0 : minutes.get(minutes.size() - 1).at;
        int ref = Math.max(LearningModel.WARMUP, series.atOrAfter(cursor));
        for (; ref + horizon.bars <= limit; ref++) {
            // The hourly close can arrive before its minute entry archive. Keep
            // this window pending so the next update can learn from it.
            if (horizon == Horizon.ONE_HOUR && availableMinutes < earliestCryptoEntry(horizon, bars.get(ref).at)) break;
            Sample sample = sample(horizon, series, minutes, ref, limit);
            if (sample == null) continue;
            current.learn(market, sample.features, sample.reference, sample.entry, sample.exit);
            if (++learned % 64 == 0) progress.returnLabels(64);
            ref += horizon.bars - 1;
        }
        progress.returnLabels(learned % 64);
        cursor = bars.get(ref).at;
        checkedAt = bars.get(limit).at;
        minuteAt = availableMinutes;
        long interval = (horizon.minute ? 1 : horizon.crypto ? 14 : 30) * Market.DAY;
        if ((verification == null || checkedAt - verification.end >= interval) &&
            current.samples() >= MIN_TRAIN + 2 * MIN_EVALUATION) {
            int first = LearningModel.WARMUP + (limit - LearningModel.WARMUP) * 55 / 100;
            if (verification != null) first = Math.max(first, series.atOrAfter(verification.end + 1));
            int second = verification == null ? LearningModel.WARMUP + (limit - LearningModel.WARMUP) * 75 / 100 :
                first + (limit - first) / 2;
            if (limit - second < MIN_EVALUATION * horizon.bars || second - first <= MIN_EVALUATION * horizon.bars) return learned;
            ReturnModel candidate = new ReturnModel();
            for (int i = LearningModel.WARMUP; i + horizon.bars < first; i++) {
                Sample sample = sample(horizon, series, minutes, i, first - 1);
                if (sample == null) continue;
                candidate.learn(market, sample.features, sample.reference, sample.entry, sample.exit);
                i += horizon.bars - 1;
            }
            if (candidate.samples() >= MIN_TRAIN) {
                Result earlier = evaluate(market, horizon, series, minutes, candidate, first, second - 1);
                Result later = evaluate(market, horizon, series, minutes, candidate, second, limit);
                if (earlier.windows >= MIN_EVALUATION && later.windows >= MIN_EVALUATION) {
                    locked = candidate;
                    qualification = earlier;
                    verification = later;
                    heldOutTrades.clear();
                    if (qualified()) {
                        double spread = TradeCosts.spread(market);
                        for (int i = second; i + horizon.bars <= limit; i++) {
                            Sample sample = sample(horizon, series, minutes, i, limit);
                            if (sample == null || marketSpike(sample.features)) continue;
                            ReturnModel.Estimate estimate = candidate.estimate(market, sample.reference, sample.features);
                            int side = estimate.side(market, sample.entry, spread);
                            if (side != 0) heldOutTrades.add(new Trade(series.bars.get(i).at, sample.entryAt, sample.target, sample.entry,
                                sample.exit, side, estimate.net(market, side, sample.entry, spread)));
                        }
                    }
                }
            }
        }
        return learned;
    }

    ReturnModel.Estimate forecast(Market market, double reference, double[] features) {
        return current.estimate(market, reference, features);
    }

    ReturnModel.Estimate paper(Market market, double reference, double[] features, long now) {
        return qualified() && now > verification.end ? locked.estimate(market, reference, features) : null;
    }

    boolean qualified() { return qualification != null && qualification.passed(); }
    Result verification() { return verification; }
    long verificationEnd() { return verification == null ? 0 : verification.end; }
    List<Trade> heldOutTrades() { return heldOutTrades; }

    static boolean marketSpike(double[] features) {
        return features[LearningModel.VOLATILITY] > 0.52 && features[LearningModel.RELATIVE_VOLUME] > 0.62 &&
            Math.abs(features[1]) > 0.70;
    }

    static long earliestCryptoEntry(Horizon horizon, long reference) {
        return reference + (horizon == Horizon.ONE_HOUR ? 2 * Market.MINUTE : horizon.step);
    }

    private static Sample sample(Horizon horizon, ReplaySeries series, List<Bar> minutes, int ref, int limit) {
        if (!series.hasTarget(ref, horizon, limit)) return null;
        List<Bar> bars = series.bars;
        Bar reference = bars.get(ref);
        Bar target = bars.get(ref + horizon.bars);
        Bar first = bars.get(ref + 1);
        long entryAt;
        double entry;
        if (!horizon.crypto) {
            entryAt = Sessions.open(Sessions.date(first.at));
            entry = first.open;
            if (!series.continuousTarget(ref, horizon)) return null;
        } else {
            entryAt = earliestCryptoEntry(horizon, reference.at);
            if (entryAt >= target.at) return null;
            if (horizon == Horizon.ONE_HOUR) {
                Bar minute = PaperPortfolio.firstAtOrAfter(minutes, entryAt);
                if (minute == null || minute.at != entryAt) return null;
                entry = minute.close;
            } else {
                entry = first.close;
            }
        }
        if (entryAt <= reference.at || entryAt >= target.at) return null;
        return new Sample(entryAt, target.at, reference.close, entry, target.close,
            series.inputs(ref, series.newsAt(ref, horizon)));
    }

    private static Result evaluate(Market market, Horizon horizon, ReplaySeries series, List<Bar> minutes,
                                   ReturnModel model, int start, int end) {
        Result result = new Result(series.bars.get(start).at, series.bars.get(end).at);
        double spread = TradeCosts.spread(market);
        double benchmarkEntry = 0, benchmarkExit = 0;
        for (int i = start; i + horizon.bars <= end; i++) {
            Sample sample = sample(horizon, series, minutes, i, end);
            if (sample == null) continue;
            if (benchmarkEntry == 0) benchmarkEntry = sample.entry;
            benchmarkExit = sample.exit;
            ReturnModel.Estimate forecast = model.estimate(market, sample.reference, sample.features);
            double actual = TradeCosts.net(market, 1, sample.entry, spread, sample.exit, spread);
            double flat = TradeCosts.net(market, 1, sample.entry, spread, sample.entry, spread);
            result.windows++;
            result.error += Math.abs(forecast.net(market, 1, sample.entry, spread) - actual);
            result.flatError += Math.abs(flat - actual);
            if (sample.exit >= forecast.low && sample.exit <= forecast.high) result.covered++;
            int side = marketSpike(sample.features) ? 0 : forecast.side(market, sample.entry, spread);
            if (side != 0) {
                double payoff = TradeCosts.net(market, side, sample.entry, spread, sample.exit, spread);
                result.trade(payoff, market);
            }
            i += horizon.bars - 1;
        }
        if (benchmarkEntry > 0) result.benchmark = PaperPortfolio.START *
            (1 + TradeCosts.net(market, 1, benchmarkEntry, spread, benchmarkExit, spread));
        return result;
    }

    JSONObject view(Horizon horizon) throws JSONException {
        return new JSONObject().put("labels", current.samples()).put("supported", supports(horizon))
            .put("qualified", qualified()).put("qualification", qualification == null ? JSONObject.NULL : qualification.view())
            .put("verification", verification == null ? JSONObject.NULL : verification.view());
    }

    JSONObject json() throws JSONException {
        JSONArray trades = new JSONArray();
        for (Trade trade : heldOutTrades) trades.put(trade.json());
        return new JSONObject().put("current", current.json()).put("locked", locked == null ? JSONObject.NULL : locked.json())
            .put("redoMinutes", redoMinutes).put("cursor", cursor).put("checkedAt", checkedAt).put("minuteAt", minuteAt).put("revision", archiveRevision)
            .put("qualification", qualification == null ? JSONObject.NULL : qualification.json())
            .put("verification", verification == null ? JSONObject.NULL : verification.json()).put("trades", trades);
    }

    static ReturnTraining read(JSONObject row) throws JSONException {
        ReturnTraining state = new ReturnTraining();
        if (row == null) return state;
        state.current = ReturnModel.read(row.optJSONObject("current"));
        if (row.optJSONObject("locked") != null) state.locked = ReturnModel.read(row.getJSONObject("locked"));
        state.redoMinutes = row.optBoolean("redoMinutes");
        state.cursor = row.getLong("cursor");
        state.checkedAt = row.getLong("checkedAt");
        state.minuteAt = row.getLong("minuteAt");
        state.archiveRevision = row.getInt("revision");
        state.qualification = Result.read(row.optJSONObject("qualification"));
        state.verification = Result.read(row.optJSONObject("verification"));
        JSONArray trades = row.getJSONArray("trades");
        for (int i = 0; i < trades.length(); i++) state.heldOutTrades.add(Trade.read(trades.getJSONArray(i)));
        return state;
    }

    private static final class Sample {
        final long entryAt, target;
        final double reference, entry, exit;
        final double[] features;

        Sample(long entryAt, long target, double reference, double entry, double exit, double[] features) {
            this.entryAt = entryAt;
            this.target = target;
            this.reference = reference;
            this.entry = entry;
            this.exit = exit;
            this.features = features;
        }
    }

    static final class Trade {
        final long issued, entryAt, target;
        final double entry, exit, edge;
        final int side;

        Trade(long issued, long entryAt, long target, double entry, double exit, int side, double edge) {
            this.issued = issued;
            this.entryAt = entryAt;
            this.target = target;
            this.entry = entry;
            this.exit = exit;
            this.side = side;
            this.edge = edge;
        }

        JSONArray json() throws JSONException {
            return new JSONArray().put(issued).put(entryAt).put(target).put(entry).put(exit).put(side).put(edge);
        }

        static Trade read(JSONArray row) throws JSONException {
            return new Trade(row.getLong(0), row.getLong(1), row.getLong(2), row.getDouble(3), row.getDouble(4), row.getInt(5), row.getDouble(6));
        }
    }

    static final class Result {
        final long start, end;
        int windows, trades, covered;
        double error, flatError, mean, squares;
        double equity = PaperPortfolio.START, peak = equity, drawdown, benchmark = equity;

        Result(long start, long end) {
            this.start = start;
            this.end = end;
        }

        void trade(double payoff, Market market) {
            trades++;
            double delta = payoff - mean;
            mean += delta / trades;
            squares += delta * (payoff - mean);
            double stake = TradeCosts.collateral(equity, equity, market) * (1 + TradeCosts.fee(market));
            if (stake >= 1) equity += stake * payoff;
            peak = Math.max(peak, equity);
            drawdown = Math.max(drawdown, 1 - equity / peak);
        }

        boolean passed() {
            if (trades < MIN_TRADES || error >= flatError) return false;
            double standardError = Math.sqrt(Math.max(0, squares) / (trades * (trades - 1.0)));
            return mean > 1.282 * standardError && equity > Math.max(PaperPortfolio.START, benchmark);
        }

        JSONObject view() throws JSONException {
            return new JSONObject().put("start", start).put("end", end).put("windows", windows).put("trades", trades)
                .put("mae", error / windows).put("flatMae", flatError / windows).put("coverage", (double) covered / windows)
                .put("equity", equity).put("benchmark", benchmark).put("drawdown", drawdown);
        }

        JSONObject json() throws JSONException {
            return view().put("error", error).put("flatError", flatError).put("covered", covered)
                .put("mean", mean).put("squares", squares).put("peak", peak);
        }

        static Result read(JSONObject row) throws JSONException {
            if (row == null) return null;
            Result result = new Result(row.getLong("start"), row.getLong("end"));
            result.windows = row.getInt("windows");
            result.trades = row.getInt("trades");
            result.covered = row.getInt("covered");
            result.error = row.getDouble("error");
            result.flatError = row.getDouble("flatError");
            result.mean = row.getDouble("mean");
            result.squares = row.getDouble("squares");
            result.equity = row.getDouble("equity");
            result.peak = row.getDouble("peak");
            result.benchmark = row.getDouble("benchmark");
            result.drawdown = row.getDouble("drawdown");
            return result;
        }
    }
}
