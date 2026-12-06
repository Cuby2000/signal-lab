package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import org.json.JSONObject;

/** Run with assertions enabled after compiling core/src and core/test with org.json. */
public final class TrainingCheck {
    public static void main(String[] args) throws Exception {
        guessesAreFrozenBeforeReveal();
        batchCheckpointsResumeChronologically();
        comparisonsIgnoreOverlappingOutcomes();
        previousTrainingIsReadable();
        modelPromotionRequiresConsistentEvidence();
        adaptiveCheckpointMigrationPreservesPredictions();
        corporateActionCannotBecomeATrainingLabel();
        minutesUseTheirOwnCloses();
        chartCountUsesOnlyActualLessons();
        releasesRequireAnObservedTimestamp();
        dailyAndMinuteModelsUseDifferentCandles();
        interruptedMarketSaveKeepsEarlierCheckpoints();
        backupsRoundTripAcrossFormats();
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
        double reconstructed = 0;
        for (int i = 0; i < guessA.getJSONArray("parts").length(); i++) {
            reconstructed += guessA.getJSONArray("parts").getDouble(i) * guessA.getJSONArray("shares").getDouble(i);
        }
        assert Math.abs(reconstructed - guessA.getDouble("up")) < 1e-12;
        assert guessA.getDouble("updated") != guessB.getDouble("updated");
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

    private static void modelPromotionRequiresConsistentEvidence() throws Exception {
        ForecastComparison uncertain = new ForecastComparison();
        for (int i = 1; i <= 40; i++) {
            boolean up = i % 2 == 0;
            uncertain.add(i, i + 1, 0.7, 0.51, 0.5, up);
        }
        assert uncertain.preference(36, 0.8).weight == 0;
        uncertain.add(100, 101, Double.NaN, 0.5, 0.5, true);
        assert uncertain.total == 40;

        ForecastComparison strong = new ForecastComparison();
        for (int i = 1; i <= 60; i++) {
            boolean up = i % 2 == 0;
            strong.add(i, i + 1, up ? 0.8 : 0.2, 0.5, 0.5, up);
        }
        assert strong.preference(36, 0.8).method == ForecastComparison.Method.ADAPTIVE;
        ForecastComparison reopened = new ForecastComparison();
        reopened.read(strong.json());
        assert reopened.freshChecks() == 60;
        assert reopened.preference(36, 0.8).weight == strong.preference(36, 0.8).weight;
        JSONObject legacy = strong.json();
        legacy.remove("pairedCount");
        legacy.remove("meanGain");
        legacy.remove("gainM2");
        ForecastComparison migrated = new ForecastComparison();
        migrated.read(legacy);
        assert migrated.total == 60 && migrated.freshChecks() == 0;
        assert migrated.preference(36, 0.8).weight == 0;
    }

    private static void adaptiveCheckpointMigrationPreservesPredictions() throws Exception {
        AdaptiveModel model = new AdaptiveModel();
        JSONObject original = model.json();
        for (String name : new String[] {"slow", "fast"}) {
            for (String field : new String[] {"weights", "squares"}) {
                org.json.JSONArray vector = original.getJSONObject(name).getJSONArray(field);
                while (vector.length() > 10) vector.remove(vector.length() - 1);
            }
        }
        AdaptiveModel migrated = new AdaptiveModel();
        migrated.read(original);
        double[] features = {1, 0.6, 0.4, -0.3, 0.5, 0.2, 0, 0};
        assert migrated.guess(features).probability == model.guess(features).probability;
        for (int i = 0; i < 100; i++) {
            migrated.score(migrated.guess(features), true);
            migrated.learn(features, true, 1);
        }
        assert migrated.guess(features).probability > 0.5;
        assert migrated.json().getJSONObject("slow").getJSONArray("weights").length() == 16;
        AdaptiveModel roundTrip = new AdaptiveModel();
        roundTrip.read(migrated.json());
        assert roundTrip.guess(features).probability == migrated.guess(features).probability;
    }

    private static void corporateActionCannotBecomeATrainingLabel() {
        List<Bar> bars = new ArrayList<>();
        long at = 1735833600000L;
        // Use the same calendar as the production replay.
        for (int i = 0; i < 40; i++) {
            double price = i < 35 ? 100 : 50;
            bars.add(new Bar(at, price, price + 1, price - 1, price, 1000));
            at = Sessions.nextClose(at);
        }
        ReplaySeries replay = new ReplaySeries(0L, bars, new NewsTimeline());
        assert replay.hasTarget(33, Horizon.NEXT_SESSION, 39);
        assert !replay.hasTarget(34, Horizon.NEXT_SESSION, 39);
        assert !replay.hasTarget(33, Horizon.THREE_SESSIONS, 39);
    }

    private static void previousTrainingIsReadable() throws Exception {
        HistoricalTraining old = new HistoricalTraining();
        old.read(new JSONObject().put("examples", 124).put("passes", 2).put("lastCount", 24));
        assert old.model() == null;
        assert old.view().getLong("examples") == 124;
        assert old.view().getInt("passes") == 2;
        LearningModel original = new LearningModel();
        JSONObject oldModel = original.json();
        oldModel.getJSONArray("weights").remove(LearningModel.EVENT);
        oldModel.getJSONArray("gradient").remove(LearningModel.EVENT);
        LearningModel migrated = LearningModel.read(oldModel);
        assert migrated.weights[LearningModel.NEWS] == original.weights[LearningModel.NEWS];
        assert migrated.weights[LearningModel.EVENT] == 0;
    }

    private static void minutesUseTheirOwnCloses() throws Exception {
        List<Bar> minuteBars = new ArrayList<>();
        long start = 1000 * Market.HOUR;
        for (Bar bar : candles(370)) {
            minuteBars.add(new Bar(start + minuteBars.size() * Market.MINUTE, bar.open, bar.high, bar.low, bar.close, bar.volume));
        }
        long latest = minuteBars.get(369).at;
        InstrumentState state = new InstrumentState(Market.BTC);
        InstrumentState ready = state.withMinuteCandles(minuteBars.subList(0, 369), latest - Market.MINUTE + 10_000);
        Forecast shortForecast = ready.horizons.get(Horizon.ONE_MINUTE).latest();
        Forecast longerForecast = ready.horizons.get(Horizon.FIFTEEN_MINUTES).latest();
        assert shortForecast != null && shortForecast.target == latest;
        assert longerForecast != null && longerForecast.target == latest + 14 * Market.MINUTE;
        assert ready.primary().latest() == null;
        InstrumentState advanced = ready.withMinuteCandles(Collections.singletonList(minuteBars.get(369)), latest + 10_000);
        Forecast settled = advanced.horizons.get(Horizon.ONE_MINUTE).forecasts.get(0);
        assert settled.actual == minuteBars.get(369).close;
        assert shortForecast.status.equals("pending");
        InstrumentState migrated = InstrumentState.read(Market.BTC, advanced.json());
        assert migrated.minuteTrainingBars().size() == 370;
        assert migrated.horizons.get(Horizon.ONE_MINUTE).forecasts.get(0).actual == settled.actual;
        assert migrated.bars.isEmpty();
    }

    private static void chartCountUsesOnlyActualLessons() throws Exception {
        List<Bar> bars = candles(120);
        for (int i = 40; i < 55; i++) {
            Bar bar = bars.get(i);
            bars.set(i, new Bar(bar.at, 100, 101, 99, 100, bar.volume));
        }
        bars.remove(66);
        Horizon horizon = Horizon.ONE_HOUR;
        HistoricalTraining training = new HistoricalTraining();
        TrainingProgress progress = monitor(horizon);
        training.replay(horizon, series(bars), bars.get(bars.size() - 1).at, progress);
        JSONObject report = new JSONObject(progress.json());
        assert report.getInt("trained") == training.view().getInt("uniqueLessons");
        assert report.getInt("trained") < report.getInt("examples");
        assert report.getInt("skipped") > 0;
    }

    private static void releasesRequireAnObservedTimestamp() throws Exception {
        long now = System.currentTimeMillis();
        NewsTimeline timeline = new NewsTimeline();
        timeline.capture(Collections.singletonList(new Headline("Payroll employment increases", "Bureau of Labor Statistics",
            "https://www.bls.gov/news.release/empsit.nr0.htm", now - Market.MINUTE, now, 0)), now);
        assert timeline.knownAt(Horizon.FIFTEEN_MINUTES, now - 1).event == 0;
        assert timeline.knownAt(Horizon.FIFTEEN_MINUTES, now).event > 0;
        assert NewsFeeds.permittedLink("https://www.ecb.europa.eu//press/pr/example.html");
        assert !NewsFeeds.permittedLink("https://www.bls.gov.example.org/news.release/empsit.nr0.htm");
        assert NewsFeeds.macroRelease("Bureau of Economic Analysis", "Gross domestic product and personal income");
        assert !NewsFeeds.macroRelease("Bureau of Economic Analysis", "GDP by county and metro area");
    }

    private static void dailyAndMinuteModelsUseDifferentCandles() throws Exception {
        long start = 1_000 * Market.DAY;
        List<Bar> daily = new ArrayList<>();
        for (Bar bar : candles(820)) {
            daily.add(new Bar(start + daily.size() * Market.DAY, bar.open, bar.high, bar.low, bar.close, bar.volume));
        }
        InstrumentState state = new InstrumentState(Market.DOGE);
        Market.Readings readings = new Market.Readings();
        readings.daily = daily;
        long end = daily.get(daily.size() - 1).at;
        state.apply(readings, end + Market.MINUTE);
        Forecast prediction = state.horizons.get(Horizon.THIRTY_DAYS).latest();
        assert prediction != null && prediction.target - prediction.reference == 30 * Market.DAY;
        assert state.horizons.get(Horizon.FIVE_MINUTES).latest() == null;
        assert state.trainingBars(Horizon.THIRTY_DAYS).size() == daily.size();
        assert state.trainingBars(Horizon.THIRTY_MINUTES).isEmpty();
        InstrumentState reopened = InstrumentState.read(Market.DOGE, state.json());
        assert reopened.horizons.get(Horizon.THIRTY_DAYS).latest().target == prediction.target;
    }

    private static void interruptedMarketSaveKeepsEarlierCheckpoints() throws Exception {
        Path directory = Files.createTempDirectory("signal-market-check");
        try {
            MarketFileStore store = new MarketFileStore(directory, memoryStore());
            assert !store.hasMarkets();
            store.writeMarkets(EnumSet.of(Market.BTC, Market.ETH), market -> "initial-" + market.name());
            try {
                store.writeMarkets(EnumSet.of(Market.BTC, Market.ETH), market -> {
                    if (market == Market.ETH) throw new org.json.JSONException("Interrupted market save");
                    return "uncommitted";
                });
                throw new AssertionError("Write should have been interrupted");
            } catch (org.json.JSONException expected) {
                // The manifest still points to the earlier market files.
            }
            MarketFileStore reopened = new MarketFileStore(directory, memoryStore());
            assert reopened.hasMarkets();
            assert reopened.readMarket(Market.BTC).equals("initial-BTC");
            reopened.writeMarkets(EnumSet.of(Market.ETH), market -> "committed-ETH");
            assert reopened.readMarket(Market.BTC).equals("initial-BTC");
            assert reopened.readMarket(Market.ETH).equals("committed-ETH");
        } finally {
            try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
                for (Path file : files) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(directory);
        }
    }

    private static void backupsRoundTripAcrossFormats() throws Exception {
        ForecastEngine original = new ForecastEngine(memoryStore());
        JSONObject file = new JSONObject().put("format", "signal-lab-training").put("version", 1)
            .put("markets", new JSONObject().put("BTC", TrainingArchive.rows(candles(90))));
        original.importTrainingData(file.toString());
        ByteArrayOutputStream saved = new ByteArrayOutputStream();
        original.exportLearning(saved);
        byte[] zip = saved.toByteArray();
        ForecastEngine restored = new ForecastEngine(memoryStore());
        restored.restoreLearning(new ByteArrayInputStream(zip));
        assert new JSONObject(restored.exportTrainingData()).getJSONObject("markets").getJSONArray("BTC").length() == 90;
        restored.restoreLearning(original.exportLearning());
        try {
            restored.restoreLearning(new ByteArrayInputStream(zip, 0, zip.length / 2));
            throw new AssertionError("Truncated backups should fail");
        } catch (IOException expected) {
            assert new JSONObject(restored.exportTrainingData()).getJSONObject("markets").getJSONArray("BTC").length() == 90;
        }
    }

    private static ForecastEngine.Store memoryStore() {
        return new ForecastEngine.Store() {
            private String value;
            @Override public String read() { return value; }
            @Override public void write(String saved) { value = saved; }
        };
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
