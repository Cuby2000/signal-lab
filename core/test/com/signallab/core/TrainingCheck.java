package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Run with assertions enabled after compiling core/src and core/test with org.json. */
public final class TrainingCheck {
    public static void main(String[] args) throws Exception {
        guessesAreFrozenBeforeReveal();
        batchCheckpointsResumeChronologically();
        comparisonsIgnoreOverlappingOutcomes();
        previousTrainingIsReadable();
        System.out.println("Signal Lab training checks passed");
    }

    private static void guessesAreFrozenBeforeReveal() throws Exception {
        List<Bar> first = candles(55);
        List<Bar> second = new ArrayList<>(first);
        Bar reference = second.get(second.size() - 5);
        int target = second.size() - 1;
        Bar old = second.get(target);
        double close = first.get(target).close > reference.close ? reference.close * 0.9 : reference.close * 1.1;
        second.set(target, new Bar(old.at, old.open, 130, 70, close, old.volume));

        TrainingProgress a = monitor(Horizon.FOUR_HOURS);
        TrainingProgress b = monitor(Horizon.FOUR_HOURS);
        HistoricalTraining left = new HistoricalTraining();
        HistoricalTraining right = new HistoricalTraining();
        int leftTrials = left.replay(Horizon.FOUR_HOURS, series(first), first.get(target).at, a);
        int rightTrials = right.replay(Horizon.FOUR_HOURS, series(second), old.at, b);
        assert leftTrials == rightTrials && leftTrials > 0;
        JSONObject guessA = new JSONObject(a.json()).getJSONObject("trial");
        JSONObject guessB = new JSONObject(b.json()).getJSONObject("trial");
        assert guessA.getLong("target") == old.at;
        assert guessA.getDouble("up") == guessB.getDouble("up");
        assert guessA.getJSONArray("graph").toString().equals(guessB.getJSONArray("graph").toString());
        assert guessA.getDouble("revealed") != guessB.getDouble("revealed");
        assert !left.json().getJSONObject("walkForward").getJSONObject("adaptive").toString()
            .equals(right.json().getJSONObject("walkForward").getJSONObject("adaptive").toString());
    }

    private static void batchCheckpointsResumeChronologically() throws Exception {
        Horizon horizon = Horizon.FOUR_HOURS;
        List<Bar> bars = candles(2509);
        long end = bars.get(bars.size() - 1).at;
        HistoricalTraining uninterrupted = complete(bars, horizon, new HistoricalTraining(), end);

        HistoricalTraining resumed = complete(bars.subList(0, 1248), horizon, new HistoricalTraining(), end);
        resumed = complete(bars, horizon, resumed.copy(), end);
        JSONObject full = uninterrupted.json().getJSONObject("walkForward");
        JSONObject resumedWalk = resumed.json().getJSONObject("walkForward");
        assert full.getInt("trials") == resumedWalk.getInt("trials");
        assert full.getJSONObject("adaptive").toString().equals(resumedWalk.getJSONObject("adaptive").toString());
        assert full.getJSONObject("comparison").toString().equals(resumedWalk.getJSONObject("comparison").toString());
        assert !resumed.needed(bars, horizon);
        String persisted = resumed.json().toString();
        assert resumed.replay(horizon, series(bars), end, monitor(horizon)) == 0;
        assert persisted.equals(resumed.json().toString());
    }

    private static HistoricalTraining complete(List<Bar> bars, Horizon horizon, HistoricalTraining training, long end)
            throws Exception {
        int batches = 0;
        while (training.needed(bars, horizon) && batches++ < 10) {
            training.replay(horizon, series(bars), end, monitor(horizon));
            training = training.copy();
        }
        assert !training.needed(bars, horizon);
        return training;
    }

    private static void comparisonsIgnoreOverlappingOutcomes() throws Exception {
        ForecastComparison scores = new ForecastComparison();
        for (int i = 1; i <= 100; i++) scores.add(i, i + 4, 0.7, 0.4, 0.55, true);
        assert scores.total == 25;
        assert scores.preference(30, 0.6).weight == 0;
        assert scores.preference(10, 0.6).method == ForecastComparison.Method.ADAPTIVE;

        ForecastComparison neutral = new ForecastComparison();
        for (int i = 1; i <= 48; i++) {
            boolean up = i % 2 == 0;
            neutral.add(i, i + 1, up ? 0.4 : 0.6, up ? 0.35 : 0.65, up ? 0.45 : 0.55, up);
        }
        assert neutral.preference(24, 0.6).method == ForecastComparison.Method.NEUTRAL;
        assert neutral.preference(24, 0.6).weight > 0;
    }

    private static void previousTrainingIsReadable() throws Exception {
        HistoricalTraining old = new HistoricalTraining();
        old.read(new JSONObject().put("examples", 124).put("passes", 2).put("lastCount", 24));
        assert old.model() == null;
        assert old.view().getLong("examples") == 124;
        assert old.view().getInt("passes") == 2;
    }

    private static TrainingProgress monitor(Horizon horizon) {
        TrainingProgress monitor = new TrainingProgress(1, 1);
        monitor.focus(Market.BTC, horizon);
        return monitor;
    }

    private static ReplaySeries series(List<Bar> bars) {
        return new ReplaySeries(true, bars, new NewsTimeline());
    }

    private static List<Bar> candles(int count) {
        List<Bar> bars = new ArrayList<>();
        double previous = 100;
        for (int i = 0; i < count; i++) {
            double close = 100 + 8 * Math.sin(i * 0.19) + 3 * Math.cos(i * 0.047);
            bars.add(new Bar((1000 + i) * Market.HOUR, previous,
                Math.max(previous, close) + 1, Math.min(previous, close) - 1, close, 4000 + i % 29));
            previous = close;
        }
        return bars;
    }
}
