package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A virtual account. Execution uses only observed source quotes and candles. */
final class PaperPortfolio {
    static final double START = 100;
    private static final int MAX_POSITIONS = 5;
    private static final int MAX_TRADES = 300;
    private static final int MAX_POINTS = 2_000;

    private final EnumMap<Market, Position> open = new EnumMap<>(Market.class);
    private final Map<String, Long> considered = new HashMap<>();
    private final List<JSONObject> closed = new ArrayList<>();
    private final List<double[]> curve = new ArrayList<>();
    private boolean enabled = true;
    private long since;
    private long lastCheck;
    private long lastMark;
    private int neutral, cost, expired, orders, wins, trades;
    private double cash = START, peak = START, worstDrawdown, paid, realised, benchmarkBase, benchmarkMark;
    private double lastEquity = START;

    PaperPortfolio(long now) {
        since = now;
        curve.add(new double[] {now, START, START});
    }

    boolean active() { return enabled || !open.isEmpty(); }

    void setEnabled(boolean enabled, long now) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        if (enabled) since = now;
    }

    boolean advance(EnumMap<Market, InstrumentState> instruments, long now) throws JSONException {
        if (!active()) return false;
        boolean fills = false, changed = false;
        for (Iterator<Map.Entry<Market, Position>> it = open.entrySet().iterator(); it.hasNext();) {
            Map.Entry<Market, Position> entry = it.next();
            InstrumentState state = instruments.get(entry.getKey());
            Position position = entry.getValue();
            Mark current = quote(state, now, false);
            Mark exit = null;
            if (position.target <= now) {
                Bar bar = firstAtOrAfter(source(state, position.horizon), position.target);
                if (bar != null && bar.at <= now) exit = new Mark(bar.at, bar.close, spread(state.market));
                else if (current != null && current.at >= position.target) exit = current;
            }
            if (exit == null && current != null && current.at >= position.markAt) {
                position.mark = current.price;
                position.markAt = current.at;
                if (position.value(current.price, current.spread) <= 0) exit = current;
            }
            if (exit != null) {
                close(position, exit, now);
                it.remove();
                changed = fills = true;
            }
        }
        List<Candidate> candidates = new ArrayList<>();
        if (enabled) {
            for (InstrumentState instrument : instruments.values()) {
                Mark available = quote(instrument, now, true);
                for (HorizonState state : instrument.horizons.values()) {
                    Forecast forecast = state.latest();
                    if (forecast == null || forecast.issued < since || forecast.issued > now) continue;
                    String key = instrument.market.name() + "/" + state.horizon.id;
                    if (considered.getOrDefault(key, 0L) >= forecast.issued) continue;
                    if ("neutral".equals(forecast.signal)) {
                        neutral++;
                    } else if (forecast.target <= now) {
                        expired++;
                    } else {
                        if (available == null || available.at <= forecast.issued || available.at >= forecast.target) continue;
                        int side = "up".equals(forecast.signal) ? 1 : -1;
                        double edge = side * (forecast.estimate / available.price - 1);
                        double roundTrip = 2 * (fee(instrument.market) + slippage(instrument.market) + available.spread);
                        if (Double.isFinite(edge) && edge > roundTrip) {
                            candidates.add(new Candidate(instrument.market, state.horizon, forecast, available, side, edge - roundTrip));
                        } else {
                            cost++;
                        }
                    }
                    considered.put(key, forecast.issued);
                    changed = true;
                }
            }
            candidates.sort(Comparator.comparingDouble((Candidate value) -> value.edge).reversed());
            for (Candidate candidate : candidates) {
                if (open.containsKey(candidate.market) || open.size() >= MAX_POSITIONS) continue;
                double collateral = Math.min(cash / (1 + fee(candidate.market)), equity() * 0.18);
                if (collateral < 1) continue;
                Position position = new Position(candidate, collateral);
                cash = Math.max(0, cash - collateral - position.entryFee);
                paid += position.entryFee;
                orders++;
                open.put(candidate.market, position);
                changed = fills = true;
            }
        }
        Mark btc = quote(instruments.get(Market.BTC), now, false);
        if (btc != null && (enabled || benchmarkBase > 0)) {
            if (benchmarkBase <= 0) benchmarkBase = btc.price;
            benchmarkMark = btc.price;
        }
        lastCheck = now;
        double equity = equity();
        peak = Math.max(peak, equity);
        worstDrawdown = Math.max(worstDrawdown, 1 - equity / peak);
        if (fills || now - lastMark >= 5 * Market.MINUTE && (Math.abs(lastEquity - equity) >= 0.005 || btc != null)) {
            curve.add(new double[] {now, equity, benchmark()});
            if (curve.size() > MAX_POINTS) {
                // Retain the starting point and spread older points further apart.
                int retain = curve.size() / 2;
                for (int i = retain - 1; i > 0; i -= 2) curve.remove(i);
            }
            lastMark = now;
            lastEquity = equity;
            changed = true;
        }
        return changed;
    }

    private static List<Bar> source(InstrumentState instrument, Horizon horizon) {
        return horizon.minute ? instrument.minuteBars : horizon.daily ? instrument.dailyBars : instrument.bars;
    }

    private static Bar firstAtOrAfter(List<Bar> bars, long time) {
        int low = 0, high = bars.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (bars.get(mid).at < time) low = mid + 1;
            else high = mid;
        }
        return low < bars.size() ? bars.get(low) : null;
    }

    private static Mark quote(InstrumentState state, long now, boolean entry) {
        if (state == null) return null;
        JSONObject quote = state.quote;
        Mark mark = null;
        if (quote != null && (!entry || state.market.crypto() || quote.optBoolean("open") && quote.optBoolean("realTime"))) {
            long time = quote.optLong("time");
            double price = quote.optDouble("price", Double.NaN);
            if (time > 0 && time <= now && Double.isFinite(price) && price > 0 &&
                (!entry || now - time <= (state.market.crypto() ? 120_000 : 90_000))) {
                double bid = quote.optDouble("bid", Double.NaN);
                double ask = quote.optDouble("ask", Double.NaN);
                double half = MarketFeeds.validBook(bid, ask) ? (ask - bid) / (ask + bid) : spread(state.market);
                mark = new Mark(time, price, Math.max(half, spread(state.market)));
            }
        }
        List<Bar> source = state.market.crypto() && !state.minuteBars.isEmpty() ? state.minuteBars : state.bars;
        if (!source.isEmpty() && (state.market.crypto() || !entry)) {
            Bar latest = source.get(source.size() - 1);
            if (latest.at <= now && (mark == null || latest.at > mark.at) &&
                (!entry || now - latest.at <= 120_000)) mark = new Mark(latest.at, latest.close, spread(state.market));
        }
        return mark;
    }

    private void close(Position position, Mark exit, long now) throws JSONException {
        double returned = position.value(exit.price, exit.spread);
        double exitFee = Math.min(returned, position.units * exit.price * fee(position.market));
        double net = returned - exitFee;
        double profit = net - position.collateral - position.entryFee;
        cash += net;
        paid += exitFee;
        realised += profit;
        trades++;
        if (profit > 0) wins++;
        closed.add(position.json().put("closed", exit.at).put("recorded", now)
            .put("exit", position.execution(exit.price, exit.spread)).put("exitFee", exitFee).put("profit", profit));
        if (closed.size() > MAX_TRADES) closed.remove(0);
    }

    private static double fee(Market market) { return market.crypto() ? 0.001 : 0.0001; }
    private static double spread(Market market) { return market.crypto() ? 0.00025 : 0.00015; }
    private static double slippage(Market market) { return market.crypto() ? 0.0002 : 0.0001; }

    private double equity() {
        double value = cash;
        for (Position position : open.values()) value += position.value(position.mark, spread(position.market));
        return value;
    }

    private double benchmark() {
        return benchmarkBase > 0 ? START * benchmarkMark / benchmarkBase : START;
    }

    JSONObject view() throws JSONException {
        JSONArray positions = new JSONArray(), ledger = new JSONArray(), points = new JSONArray();
        for (Position position : open.values()) {
            positions.put(position.json().put("unrealised", position.value(position.mark, spread(position.market))
                - position.collateral - position.entryFee));
        }
        for (int i = closed.size() - 1; i >= Math.max(0, closed.size() - 35); i--) ledger.put(closed.get(i));
        for (double[] point : curve) points.put(LearningModel.vector(point));
        return totals().put("equity", equity()).put("benchmark", benchmark()).put("open", positions)
            .put("recent", ledger).put("curve", points);
    }

    private JSONObject totals() throws JSONException {
        return new JSONObject().put("enabled", enabled).put("since", since).put("lastCheck", lastCheck)
            .put("start", START).put("cash", cash).put("paid", paid).put("peak", peak).put("drawdown", worstDrawdown)
            .put("trades", trades).put("wins", wins).put("orders", orders).put("realised", realised)
            .put("neutral", neutral).put("cost", cost).put("expired", expired);
    }

    JSONObject json() throws JSONException {
        JSONObject data = view();
        JSONArray ledger = new JSONArray();
        for (JSONObject row : closed) ledger.put(row);
        return data.put("ledger", ledger).put("considered", new JSONObject(considered))
            .put("benchmarkBase", benchmarkBase).put("benchmarkMark", benchmarkMark)
            .put("lastMark", lastMark).put("lastEquity", lastEquity);
    }

    static PaperPortfolio read(JSONObject data) throws JSONException {
        PaperPortfolio paper = new PaperPortfolio(data.getLong("since"));
        paper.enabled = data.getBoolean("enabled");
        paper.cash = data.getDouble("cash"); paper.paid = data.getDouble("paid");
        paper.peak = data.getDouble("peak"); paper.worstDrawdown = data.getDouble("drawdown");
        paper.trades = data.getInt("trades"); paper.wins = data.getInt("wins"); paper.orders = data.getInt("orders");
        paper.neutral = data.getInt("neutral"); paper.cost = data.getInt("cost"); paper.expired = data.getInt("expired");
        paper.realised = data.getDouble("realised"); paper.benchmarkBase = data.getDouble("benchmarkBase");
        paper.benchmarkMark = data.getDouble("benchmarkMark"); paper.lastCheck = data.getLong("lastCheck");
        paper.lastMark = data.getLong("lastMark"); paper.lastEquity = data.getDouble("lastEquity");
        JSONObject considered = data.getJSONObject("considered");
        for (Iterator<String> it = considered.keys(); it.hasNext();) {
            String key = it.next();
            paper.considered.put(key, considered.getLong(key));
        }
        JSONArray positions = data.getJSONArray("open");
        for (int i = 0; i < positions.length(); i++) {
            Position position = new Position(positions.getJSONObject(i));
            paper.open.put(position.market, position);
        }
        JSONArray ledger = data.getJSONArray("ledger"), points = data.getJSONArray("curve");
        for (int i = 0; i < ledger.length(); i++) paper.closed.add(ledger.getJSONObject(i));
        paper.curve.clear();
        for (int i = 0; i < points.length(); i++) paper.curve.add(LearningModel.vector(points.getJSONArray(i)));
        return paper;
    }

    private static final class Mark {
        final long at;
        final double price, spread;

        Mark(long at, double price, double spread) {
            this.at = at;
            this.price = price;
            this.spread = spread;
        }
    }

    private static final class Candidate {
        final Market market;
        final Horizon horizon;
        final Forecast forecast;
        final Mark mark;
        final int side;
        final double edge;

        Candidate(Market market, Horizon horizon, Forecast forecast, Mark mark, int side, double edge) {
            this.market = market;
            this.horizon = horizon;
            this.forecast = forecast;
            this.mark = mark;
            this.side = side;
            this.edge = edge;
        }
    }

    private static final class Position {
        final Market market;
        final Horizon horizon;
        final long at, target, issued;
        final int side;
        final double entry, collateral, entryFee, units, probability;
        double mark;
        long markAt;

        Position(Candidate candidate, double collateral) {
            market = candidate.market; horizon = candidate.horizon; side = candidate.side;
            at = markAt = candidate.mark.at; mark = candidate.mark.price;
            target = candidate.forecast.target; issued = candidate.forecast.issued;
            probability = candidate.forecast.probability;
            entry = mark * (1 + side * (candidate.mark.spread + slippage(market)));
            this.collateral = collateral;
            entryFee = collateral * fee(market);
            units = collateral / entry;
        }

        Position(JSONObject row) throws JSONException {
            market = Market.valueOf(row.getString("market"));
            horizon = Horizon.valueOf(row.getString("horizonKey"));
            side = row.getInt("side"); at = row.getLong("at"); target = row.getLong("target"); issued = row.getLong("issued");
            probability = row.getDouble("probability"); entry = row.getDouble("entry");
            collateral = row.getDouble("collateral"); entryFee = row.getDouble("entryFee");
            units = row.getDouble("units"); mark = row.getDouble("mark"); markAt = row.getLong("markAt");
        }

        double execution(double price, double halfSpread) {
            return price * (1 - side * (halfSpread + slippage(market)));
        }

        double value(double price, double halfSpread) {
            return Math.max(0, collateral + side * units * (execution(price, halfSpread) - entry));
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("market", market.name()).put("horizonKey", horizon.name()).put("horizon", horizon.label)
                .put("at", at).put("target", target).put("issued", issued).put("side", side)
                .put("probability", probability).put("entry", entry).put("collateral", collateral)
                .put("entryFee", entryFee).put("units", units).put("mark", mark).put("markAt", markAt);
        }
    }
}
