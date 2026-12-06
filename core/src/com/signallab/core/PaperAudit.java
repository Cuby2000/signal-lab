package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.PaperPortfolio.Candidate;
import com.signallab.core.PaperPortfolio.Mark;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.json.JSONException;
import org.json.JSONObject;

/** Runs the paper book on the overlap of untouched verification blocks, after qualification. */
final class PaperAudit {
    private final EnumMap<Market, EnumMap<Horizon, Long>> cutoffs = new EnumMap<>(Market.class);
    private long start, end;
    private int validated, qualified, candidates, trades;
    private double equity = PaperPortfolio.START, drawdown;
    private double stockBenchmark = Double.NaN, cryptoBenchmark = Double.NaN;
    private boolean equities, crypto;

    static PaperAudit run(EnumMap<Market, InstrumentState> instruments) throws JSONException {
        PaperAudit audit = new PaperAudit();
        long fallbackStart = 0, fallbackEnd = 0;
        long earliestEnd = Long.MAX_VALUE;
        for (InstrumentState instrument : instruments.values()) {
            for (HorizonState state : instrument.horizons.values()) {
                ReturnTraining training = state.training.returns;
                ReturnTraining.Result check = training.verification();
                if (check == null) continue;
                audit.validated++;
                if (check.end - check.start > fallbackEnd - fallbackStart) {
                    fallbackStart = check.start;
                    fallbackEnd = check.end;
                }
                if (!training.qualified()) continue;
                audit.qualified++;
                audit.cutoffs.computeIfAbsent(instrument.market, ignored -> new EnumMap<>(Horizon.class)).put(state.horizon, check.end);
                audit.equities |= !instrument.market.crypto();
                audit.crypto |= instrument.market.crypto();
                audit.start = Math.max(audit.start, check.start);
                earliestEnd = Math.min(earliestEnd, check.end);
            }
        }
        if (audit.qualified == 0) {
            audit.start = fallbackStart;
            audit.end = fallbackEnd;
        } else {
            audit.end = earliestEnd;
        }
        if (audit.start >= audit.end) return audit;

        audit.stockBenchmark = benchmark(instruments.get(Market.SPY), audit.start, audit.end, Horizon.NEXT_SESSION);
        InstrumentState bitcoin = instruments.get(Market.BTC);
        audit.cryptoBenchmark = benchmark(bitcoin, audit.start, audit.end, Horizon.THREE_DAYS);
        if (!Double.isFinite(audit.cryptoBenchmark)) {
            audit.cryptoBenchmark = benchmark(bitcoin, audit.start, audit.end, Horizon.FOUR_HOURS);
        }
        if (!Double.isFinite(audit.cryptoBenchmark)) {
            audit.cryptoBenchmark = benchmark(bitcoin, audit.start, audit.end, Horizon.FIVE_MINUTES);
        }

        TreeMap<Long, Frame> frames = new TreeMap<>();
        for (InstrumentState instrument : instruments.values()) {
            Set<Long> marked = new HashSet<>();
            double spread = TradeCosts.spread(instrument.market);
            for (HorizonState state : instrument.horizons.values()) {
                ReturnTraining training = state.training.returns;
                if (!training.qualified()) continue;
                boolean hasOrders = false;
                for (ReturnTraining.Trade order : training.heldOutTrades()) {
                    if (order.issued < audit.start || order.target > audit.end) continue;
                    Mark fill = new Mark(order.entryAt, order.entry, spread);
                    frames.computeIfAbsent(order.entryAt, ignored -> new Frame()).orders.add(
                        new Candidate(instrument.market, state.horizon, order.issued, order.target, 0.5, fill, order.side, order.edge));
                    frames.computeIfAbsent(order.target, ignored -> new Frame()).exits
                        .computeIfAbsent(instrument.market, ignored -> new EnumMap<>(Horizon.class))
                        .put(state.horizon, new Mark(order.target, order.exit, spread));
                    audit.candidates++;
                    hasOrders = true;
                }
                if (hasOrders && marked.add(state.horizon.step)) {
                    for (Bar bar : instrument.trainingBars(state.horizon)) {
                        if (bar.at < audit.start || bar.at > audit.end) continue;
                        frames.computeIfAbsent(bar.at, ignored -> new Frame()).marks
                            .put(instrument.market, new Mark(bar.at, bar.close, spread));
                    }
                }
            }
        }
        PaperPortfolio portfolio = new PaperPortfolio(audit.start);
        for (Map.Entry<Long, Frame> entry : frames.entrySet()) portfolio.replay(entry.getKey(), entry.getValue());
        audit.equity = portfolio.auditEquity();
        audit.drawdown = portfolio.auditDrawdown();
        audit.trades = portfolio.auditTrades();
        return audit;
    }

    private static double benchmark(InstrumentState instrument, long start, long end, Horizon horizon) {
        if (instrument == null) return Double.NaN;
        List<Bar> bars = instrument.trainingBars(horizon);
        Bar first = null, last = null;
        for (Bar bar : bars) {
            if (bar.at <= start) continue;
            if (bar.at > end) break;
            if (first == null) first = bar;
            last = bar;
        }
        if (first == null || first == last) return Double.NaN;
        long tolerance = horizon.crypto ? horizon.step * 2 : 4 * Market.DAY;
        if (first.at - start > tolerance || end - last.at > tolerance) return Double.NaN;
        double spread = TradeCosts.spread(instrument.market);
        double entry = !horizon.crypto && Sessions.open(Sessions.date(first.at)) > start ? first.open : first.close;
        return PaperPortfolio.START * (1 + TradeCosts.net(instrument.market, 1, entry, spread, last.close, spread));
    }

    boolean passed() {
        return trades >= 16 && equity > PaperPortfolio.START && start < end &&
            (!equities || equity > stockBenchmark) && (!crypto || equity > cryptoBenchmark);
    }

    boolean allows(Market market, Horizon horizon, long cutoff) {
        EnumMap<Horizon, Long> approved = cutoffs.get(market);
        return passed() && approved != null && approved.getOrDefault(horizon, 0L) == cutoff && cutoff > 0;
    }

    JSONObject view() throws JSONException {
        return new JSONObject().put("start", start).put("end", end).put("validated", validated)
            .put("qualified", qualified).put("candidates", candidates).put("trades", trades).put("equity", equity)
            .put("drawdown", drawdown).put("cash", PaperPortfolio.START).put("passed", passed())
            .put("stockBenchmark", Double.isFinite(stockBenchmark) ? stockBenchmark : JSONObject.NULL)
            .put("cryptoBenchmark", Double.isFinite(cryptoBenchmark) ? cryptoBenchmark : JSONObject.NULL);
    }

    static final class Frame {
        final List<Candidate> orders = new ArrayList<>();
        final EnumMap<Market, Mark> marks = new EnumMap<>(Market.class);
        final EnumMap<Market, Map<Horizon, Mark>> exits = new EnumMap<>(Market.class);
    }
}
