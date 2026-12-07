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
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import org.json.JSONObject;

/** Run with assertions enabled after compiling core/src and core/test with org.json. */
public final class TrainingCheck {
    public static void main(String[] args) throws Exception {
        guessesAreFrozenBeforeReveal();
        regimeAndFeatureCompatibility();
        rebuiltCandidateRequiresNewEvidence();
        secondaryQuoteValidation();
        batchCheckpointsResumeChronologically();
        comparisonsIgnoreOverlappingOutcomes();
        previousTrainingIsReadable();
        minutesUseTheirOwnCloses();
        chartCountUsesOnlyActualLessons();
        releasesRequireAnObservedTimestamp();
        dailyAndMinuteModelsUseDifferentCandles();
        interruptedMarketSaveKeepsEarlierCheckpoints();
        backupsRoundTripAcrossFormats();
        signalCalibrationUsesLaterOutcomes();
        crossMarketInputIsLagged();
        paperTradingUsesFutureObservedFills();
        provesTradeCostsAndFrozenBook();
        forwardTestKeepsOriginalPredictionsAndFirstFill();
        liveExperienceLearnsAndSurvivesCheckpoints();
        liveCandidateNeedsIndependentEvidence();
        hourlyReturnsWaitForMinuteEntry();
        savedForecastsUseFullExactHistory();
        sampleCallsUsePriorReplayEvidence();
        System.out.println("Signal Lab training checks passed");
    }

    private static void regimeAndFeatureCompatibility() throws Exception {
        double[] rising = {1, 0.4, 0.8, 0.7, 0.2, 0.3, 0, 0, 0.6, 0.5};
        double[] falling = {1, -0.4, -0.8, -0.7, 0.2, 0.3, 0, 0, -0.6, 0.5};
        assert AdaptiveModel.regime(rising) != AdaptiveModel.regime(falling);
        assert AdaptiveModel.regimeLabel(rising).equals("Bullish / high volatility");
        assert AdaptiveModel.regimeLabel(falling).equals("Bearish / low volatility");
        AdaptiveModel adaptive = new AdaptiveModel();
        for (int i = 0; i < 50; i++) {
            adaptive.score(adaptive.guess(rising), true);
            adaptive.learn(rising, true, 1);
        }
        AdaptiveModel restored = new AdaptiveModel();
        restored.read(adaptive.json());
        assert restored.guess(rising).probability == adaptive.guess(rising).probability;
        JSONObject old = adaptive.json();
        old.remove("regimeLosses");
        old.remove("regimeCounts");
        old.remove("trend");
        old.remove("reversal");
        old.remove("cross");
        while (old.getJSONArray("losses").length() > 4) {
            old.getJSONArray("losses").remove(old.getJSONArray("losses").length() - 1);
        }
        for (String key : new String[]{"slow", "fast"}) {
            for (String vector : new String[]{"weights", "squares"}) {
                org.json.JSONArray values = old.getJSONObject(key).getJSONArray(vector);
                while (values.length() > 10) values.remove(values.length() - 1);
            }
        }
        restored = new AdaptiveModel();
        restored.read(old);
        assert Double.isFinite(restored.guess(rising).probability);
    }

    private static void rebuiltCandidateRequiresNewEvidence() throws Exception {
        List<Bar> bars = candles(500);
        Horizon horizon = Horizon.FOUR_HOURS;
        long end = bars.get(bars.size() - 1).at;
        HistoricalTraining training = complete(bars, horizon, new HistoricalTraining(), end);
        String champion = training.model().json().toString();
        training.restart();
        training = complete(bars, horizon, training, end);
        assert champion.equals(training.model().json().toString());
        assert training.view().getBoolean("candidatePending");
        assert training.view().getInt("shadowChecks") == 0;
        List<Bar> extended = candles(540);
        training = complete(extended, horizon, training, extended.get(539).at);
        // The first new target overlaps the incumbent cutoff and is excluded.
        assert training.view().getInt("shadowChecks") == 9;
        assert training.view().getBoolean("candidatePending");
    }

    private static void secondaryQuoteValidation() throws Exception {
        JSONObject parsed = MarketFeeds.parseSecondary(new JSONObject(
            "{\"error\":[],\"result\":{\"XBTUSD\":{\"b\":[\"99\",\"1\",\"3\"],\"a\":[\"101\",\"1\",\"1\"]}}}"), 123);
        assert parsed.getDouble("mid") == 100;
        assert parsed.getDouble("imbalance") == 0.5;
        assert !MarketFeeds.validBook(101, 99);
        assert !MarketFeeds.validBook(Double.NaN, 99);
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

    private static void signalCalibrationUsesLaterOutcomes() throws Exception {
        ForecastQuality qualified = new ForecastQuality();
        ForecastQuality rejected = new ForecastQuality();
        for (int i = 1; i <= 60; i++) {
            qualified.add(i, i + 1, 0.59, 100, 100, i % 5 == 0 ? 98 : 102, 97, 103);
            rejected.add(i, i + 1, 0.59, 100, 100, i <= 40 ? 102 : 98, 97, 103);
        }
        assert qualified.threshold() <= 0.59;
        assert rejected.threshold() == 1;
        assert qualified.interval(100)[0] < 100 && qualified.interval(100)[1] > 100;
        assert qualified.view().getDouble("coverage") == 1;
        qualified.add(59, 61, 0.99, 100, 100, 88, 97, 103);
        assert qualified.count() == 60;
    }

    private static void crossMarketInputIsLagged() {
        List<Bar> leader = candles(40);
        long cutoff = leader.get(38).at;
        double before = ReplaySeries.leaderSignal(leader, cutoff, Market.HOUR);
        Bar current = leader.get(38);
        leader.set(38, new Bar(current.at, 99, 1_500, 95, 999, 1_000));
        assert before != 0 && before == ReplaySeries.leaderSignal(leader, cutoff, Market.HOUR);
        assert ReplaySeries.leaderSignal(leader, cutoff + 6 * Market.HOUR, Market.HOUR) == 0;
    }

    private static void paperTradingUsesFutureObservedFills() throws Exception {
        long start = 50 * Market.DAY;
        long issued = start + 5_000;
        long target = start + Market.HOUR;
        EnumMap<Market, InstrumentState> live = new EnumMap<>(Market.class);
        InstrumentState btc = new InstrumentState(Market.BTC);
        live.put(Market.BTC, btc);
        Forecast setup = new Forecast(new Bar(start, 100, 101, 99, 100, 1), issued, target,
            new double[LearningModel.FEATURE_COUNT], 0, new LearningModel(), Horizon.ONE_HOUR);
        JSONObject frozen = setup.json().put("probability", 0.68).put("gate", 0.56).put("signal", "up").put("estimate", 108)
            .put("paperReturn", new ReturnModel.Estimate(108, 106, 110).json());
        btc.horizons.get(Horizon.ONE_HOUR).forecasts.add(Forecast.read(frozen));
        PaperPortfolio paper = new PaperPortfolio(start);
        btc.quote = MarketFeeds.quote(100, null, issued, true, true, "", "Coinbase Exchange");
        paper.advance(live, issued + 500, (market, horizon, version) -> true);
        assert paper.view().getInt("orders") == 0;
        btc.quote = MarketFeeds.quote(101, null, issued + 1_000, true, true, "", "Coinbase Exchange");
        paper.advance(live, issued + 1_500, (market, horizon, version) -> true);
        assert paper.view().getInt("orders") == 0;
        long entry = start + 2 * Market.MINUTE;
        btc.quote = MarketFeeds.quote(101, null, entry, true, true, "", "Coinbase Exchange");
        PaperPortfolio notApproved = new PaperPortfolio(start);
        notApproved.advance(live, entry + 500, (market, horizon, version) -> false);
        assert notApproved.view().getInt("orders") == 0;
        paper.advance(live, entry + 500, (market, horizon, version) -> true);
        assert paper.view().getInt("orders") == 1;
        JSONObject position = paper.view().getJSONArray("open").getJSONObject(0);
        assert position.getLong("at") > issued && position.getDouble("entry") > 101;
        paper = PaperPortfolio.read(paper.json());
        paper.setEnabled(false, entry + 1_000);
        btc.bars.add(new Bar(target, 105, 113, 104, 110, 100));
        paper.advance(live, target + 2_000, (market, horizon, version) -> false);
        paper.advance(live, target + 4_000, (market, horizon, version) -> false);
        JSONObject closed = paper.view();
        assert closed.getInt("orders") == 1 && closed.getInt("trades") == 1;
        assert closed.getDouble("equity") > 100 && closed.getDouble("paid") > 0;
        assert closed.getJSONArray("recent").getJSONObject(0).getLong("closed") == target;
        double predictedPayoff = TradeCosts.net(Market.BTC, 1, 101, TradeCosts.spread(Market.BTC), 110, TradeCosts.spread(Market.BTC));
        double stake = position.getDouble("collateral") + position.getDouble("entryFee");
        assert Math.abs(closed.getDouble("equity") - PaperPortfolio.START - predictedPayoff * stake) < 1e-9;
    }

    private static void provesTradeCostsAndFrozenBook() throws Exception {
        double[] inputs = new double[LearningModel.FEATURE_COUNT];
        inputs[0] = 1;
        ReturnModel model = new ReturnModel();
        for (int i = 0; i < 240; i++) model.learn(Market.SPY, inputs, 100, i % 2 == 0 ? 99 : 101, 104);
        ReturnModel.Estimate estimate = model.estimate(Market.SPY, 100, inputs);
        assert Math.abs(estimate.close - 104) < 0.3;
        assert estimate.low <= estimate.close && estimate.close <= estimate.high;
        assert estimate.side(Market.SPY, 100, TradeCosts.spread(Market.SPY)) == 1;
        assert estimate.side(Market.SPY, 111, TradeCosts.spread(Market.SPY)) == -1;

        List<Bar> bars = new ArrayList<>();
        long day = 1_640_995_200_000L;
        double price = 150;
        for (int i = 0; i < 520; i++) {
            day = Sessions.nextClose(day);
            double close = price * (0.99 + 0.0005 * Math.sin(i * 0.13));
            bars.add(new Bar(day, price, price * 1.002, close * 0.998, close, 5000));
            price = close;
        }
        Horizon horizon = Horizon.NEXT_SESSION;
        InstrumentState spy = new InstrumentState(Market.SPY);
        spy.bars.addAll(bars);
        ReturnTraining training = spy.horizons.get(horizon).training.returns;
        training.update(Market.SPY, horizon, new ReplaySeries(0, bars, new NewsTimeline()), Collections.emptyList(), 0, monitor(horizon));
        assert training.qualified();
        ReturnTraining.Result verification = training.verification();
        assert verification.windows >= 20 && verification.error < verification.flatError;
        assert training.heldOutTrades().stream().allMatch(trade -> trade.issued >= verification.start &&
            trade.entryAt > trade.issued && trade.target > trade.entryAt && trade.target <= verification.end);
        assert training.paper(Market.SPY, 100, inputs, verification.end) == null;
        EnumMap<Market, InstrumentState> instruments = new EnumMap<>(Market.class);
        instruments.put(Market.SPY, spy);
        PaperAudit audit = PaperAudit.run(instruments);
        assert audit.passed();
        assert audit.allows(Market.SPY, horizon, verification.end);
        assert !audit.allows(Market.SPY, horizon, verification.end + 1);
        assert !audit.allows(Market.BTC, horizon, verification.end);
        assert audit.view().getInt("trades") >= 16;
        assert audit.view().getDouble("equity") > PaperPortfolio.START;

        ReturnTraining restored = ReturnTraining.read(training.json());
        double expected = training.paper(Market.SPY, 100, inputs, verification.end + 1).close;
        assert restored.paper(Market.SPY, 100, inputs, verification.end + 1).close == expected;
        for (int i = 0; i < 22; i++) {
            day = Sessions.nextClose(day);
            double close = price * 1.03;
            bars.add(new Bar(day, price, close * 1.002, price * 0.998, close, 5000));
            price = close;
        }
        restored.update(Market.SPY, horizon, new ReplaySeries(0, bars, new NewsTimeline()), Collections.emptyList(), 0, monitor(horizon));
        assert restored.verification().json().toString().equals(verification.json().toString());
        assert restored.paper(Market.SPY, 100, inputs, day).close == expected;
        assert restored.forecast(Market.SPY, 100, inputs).close > expected;
        for (int i = 0; i < 68; i++) {
            day = Sessions.nextClose(day);
            double close = price * 1.03;
            bars.add(new Bar(day, price, close * 1.002, price * 0.998, close, 5000));
            price = close;
        }
        restored.update(Market.SPY, horizon, new ReplaySeries(0, bars, new NewsTimeline()), Collections.emptyList(), 0, monitor(horizon));
        assert restored.verification().start > verification.end;
        assert restored.verification().end == day;
        assert !ReturnTraining.supports(Horizon.ONE_MINUTE);
    }

    private static void forwardTestKeepsOriginalPredictionsAndFirstFill() throws Exception {
        long reference = 50 * Market.DAY;
        long issued = reference + 5_000;
        long target = reference + Market.HOUR;
        long entry = reference + 2 * Market.MINUTE;
        Horizon horizon = Horizon.ONE_HOUR;
        EnumMap<Market, InstrumentState> universe = new EnumMap<>(Market.class);
        InstrumentState btc = new InstrumentState(Market.BTC);
        universe.put(Market.BTC, btc);
        for (int i = 5; i >= 0; i--) {
            double price = 100 - i * 2;
            btc.bars.add(new Bar(reference - i * Market.HOUR, price, price, price, price, 100));
        }
        HorizonState state = btc.horizons.get(horizon);
        JSONObject first = forwardForecast(btc.bars.get(5), issued, target, horizon, 108);
        state.forecasts.add(Forecast.read(first));
        assert !new ForwardTest(issued + 1).advance(universe, issued + 1);
        ForwardTest forward = new ForwardTest(issued - 1);
        btc.quote = MarketFeeds.quote(100, null, issued, true, true, "", "Coinbase Exchange");
        assert forward.advance(universe, issued);
        assert forward.view().getJSONObject("all").getInt("pending") == 1;
        assert forward.view().getJSONObject("model").getInt("open") == 0;
        forward = ForwardTest.read(forward.json());

        state.forecasts.set(0, Forecast.read(first.put("netReturn", new ReturnModel.Estimate(82, 80, 84).json())));
        btc.quote = MarketFeeds.quote(101, null, entry, true, true, "", "Coinbase Exchange").put("bid", 100.8).put("ask", 101.2);
        assert forward.advance(universe, entry + 500);
        assert forward.view().getJSONObject("model").getInt("open") == 1;
        assert forward.view().getJSONObject("momentum").getInt("open") == 1;
        assert !forward.advance(universe, entry + 500);
        forward = ForwardTest.read(forward.json());
        btc.quote = MarketFeeds.quote(103, null, entry + 1_000, true, true, "", "Coinbase Exchange");
        forward.advance(universe, entry + 1_000);

        Bar actual = new Bar(target, 103, 112, 102, 110, 100);
        btc.bars.add(actual);
        assert forward.advance(universe, target);
        JSONObject report = forward.view();
        JSONObject scored = report.getJSONObject("all");
        assert scored.getInt("scored") == 1;
        assert Math.abs(scored.getDouble("modelMae") - 0.02) < 1e-9;
        assert Math.abs(scored.getDouble("flatMae") - 0.10) < 1e-9;
        JSONObject trace = report.getJSONArray("recent").getJSONObject(0);
        assert trace.getDouble("predicted") == 108;
        assert trace.getJSONObject("entry").getLong("at") == entry;
        assert trace.getJSONObject("entry").getLong("observed") == entry + 500;
        assert trace.getJSONObject("entry").getDouble("price") == 101;
        assert trace.getJSONObject("entry").getBoolean("quote");
        assert report.getJSONObject("model").getInt("trades") == 1;
        assert report.getJSONObject("momentum").getInt("trades") == 1;
        assert report.getJSONObject("model").getDouble("realised") > 0;
        assert report.getJSONObject("momentum").getDouble("paid") > 0;

        long secondIssued = target + 5_000, secondTarget = target + Market.HOUR;
        state.forecasts.add(Forecast.read(forwardForecast(actual, secondIssued, secondTarget, horizon, 120)));
        assert forward.advance(universe, secondIssued);
        // The old quote appears only after the target. The close is scoreable,
        // but an observed entry would have been too late to place a trade.
        btc.quote = MarketFeeds.quote(111, null, secondTarget - 1_000, true, true, "", "Coinbase Exchange");
        Bar secondActual = new Bar(secondTarget, 110, 113, 109, 112, 100);
        btc.bars.add(secondActual);
        assert forward.advance(universe, secondTarget + 500);
        assert !forward.advance(universe, secondTarget + 501);
        report = forward.view();
        assert report.getJSONObject("all").getInt("scored") == 2;
        assert report.getJSONObject("all").getInt("noEntry") == 1;
        assert report.getJSONObject("model").getInt("trades") == 1;

        long missingTarget = secondTarget + Market.HOUR;
        state.forecasts.add(Forecast.read(forwardForecast(secondActual, secondTarget + 5_000, missingTarget, horizon, 121)));
        assert forward.advance(universe, secondTarget + 5_000);
        btc.bars.add(new Bar(missingTarget + Market.HOUR, 112, 115, 109, 113, 100));
        assert forward.advance(universe, missingTarget + horizon.closeGrace() + 1);
        report = forward.view();
        assert report.getJSONObject("all").getInt("missing") == 1;
        assert report.getJSONObject("all").getInt("scored") == 2;
        assert report.getJSONObject("all").getInt("noEntry") == 2;
    }

    private static JSONObject forwardForecast(Bar reference, long issued, long target, Horizon horizon, double close)
            throws Exception {
        Forecast forecast = new Forecast(reference, issued, target, new double[LearningModel.FEATURE_COUNT], 0,
            new LearningModel(), horizon);
        return forecast.json().put("netReturn", new ReturnModel.Estimate(close, close - 2, close + 2).json());
    }

    private static void liveExperienceLearnsAndSurvivesCheckpoints() throws Exception {
        Horizon horizon = Horizon.FOUR_HOURS;
        long firstAt = 80 * Market.DAY;
        Bar first = new Bar(firstAt, 100, 101, 99, 100, 1);
        Bar second = new Bar(firstAt + Market.HOUR, 100, 102, 99, 101, 1);
        double[] features = new double[LearningModel.FEATURE_COUNT];
        features[0] = 1;
        features[1] = 0.8;
        HorizonState state = new HorizonState(horizon);
        state.model = new LearningModel();
        state.model.baselineSamples = 40;
        state.issue(Market.BTC, Collections.singletonList(first), first.at + 1000, features, 0);
        Forecast issued = state.latest();
        assert issued.experience.guess.probability == 0.5;
        state.issue(Market.BTC, Collections.singletonList(second), second.at + 1000, features, 0);

        HorizonState restored = new HorizonState(horizon);
        restored.read(state.write(new JSONObject()));
        assert restored.forecasts.get(0).experience.guess.probability == issued.experience.guess.probability;
        Bar firstActual = new Bar(horizon.target(firstAt), 102, 109, 102, 108, 1);
        restored.settle(Collections.singletonList(firstActual), firstActual.at);
        restored.settle(Collections.singletonList(firstActual), firstActual.at + 1);
        JSONObject learning = restored.view().getJSONObject("quality").getJSONObject("experience");
        assert learning.getInt("lessons") == 1 && learning.getInt("checks") == 1;
        assert learning.getDouble("after") > learning.getDouble("before");
        assert restored.forecasts.get(0).probability == issued.probability;

        Bar secondActual = new Bar(horizon.target(second.at), 108, 110, 106, 109, 1);
        restored.settle(Collections.singletonList(secondActual), secondActual.at);
        assert restored.model.resolved.total == 2;
        assert restored.model.recentWeight < 1.3;

        HorizonState checkpoint = restored.withTraining(restored.training.copy());
        checkpoint.issue(Market.BTC, Collections.singletonList(secondActual), secondActual.at + 1000, features, 0);
        assert checkpoint.latest().experience.guess.probability > issued.experience.guess.probability;
        assert checkpoint.view().getJSONObject("quality").getJSONObject("experience").getInt("lessons") == 1;
        HorizonState reloaded = new HorizonState(horizon);
        reloaded.read(checkpoint.write(new JSONObject()));
        assert reloaded.view().getJSONObject("quality").getJSONObject("experience").toString()
            .equals(checkpoint.view().getJSONObject("quality").getJSONObject("experience").toString());

        JSONObject older = checkpoint.write(new JSONObject());
        older.remove("liveExperience");
        for (int i = 0; i < older.getJSONArray("forecasts").length(); i++) {
            older.getJSONArray("forecasts").getJSONObject(i).remove("experience");
        }
        HorizonState migrated = new HorizonState(horizon);
        migrated.read(older);
        JSONObject migratedExperience = migrated.view().getJSONObject("quality").getJSONObject("experience");
        assert migratedExperience.getInt("lessons") == 1;
        assert migratedExperience.getInt("checks") == 0;
        assert migrated.model.resolved.total == restored.model.resolved.total;
    }

    private static void liveCandidateNeedsIndependentEvidence() throws Exception {
        Horizon horizon = Horizon.ONE_HOUR;
        double[] inputs = new double[LearningModel.FEATURE_COUNT];
        inputs[0] = 1;
        inputs[1] = 0.8;
        long start = 90 * Market.DAY;
        LiveLearning learner = new LiveLearning(null, 0L);
        for (int i = 0; i < LiveLearning.MIN_CHECKS; i++) {
            long reference = start + i * Market.HOUR;
            Bar anchor = new Bar(reference, 100, 101, 99, 100, 1);
            Forecast forecast = new Forecast(anchor, reference + 1000, horizon.target(reference), inputs, 0,
                new LearningModel(), horizon, null, ForecastComparison.Preference.ORIGINAL, null, null, null, null, 0, learner);
            assert !forecast.experience.used;
            forecast.status = "correct";
            forecast.actual = 102;
            assert learner.learn(forecast);
            assert !learner.learn(forecast);
        }
        LiveLearning.Prediction accepted = learner.predict(inputs, 0.5);
        assert accepted.used && accepted.candidate > accepted.incumbent;
        assert LiveLearning.read(learner.json()).predict(inputs, 0.5).probability() == accepted.probability();
    }

    private static void hourlyReturnsWaitForMinuteEntry() throws Exception {
        List<Bar> hourly = candles(32);
        Horizon horizon = Horizon.ONE_HOUR;
        ReplaySeries replay = series(hourly);
        ReturnTraining returns = new ReturnTraining();
        assert returns.update(Market.BTC, horizon, replay, Collections.emptyList(), 0, monitor(horizon)) == 0;
        returns = ReturnTraining.read(returns.json());
        Bar anchor = hourly.get(LearningModel.WARMUP);
        long entryAt = anchor.at + 2 * Market.MINUTE;
        List<Bar> minutes = Collections.singletonList(new Bar(entryAt, 99, 103, 98, 100, 3));
        assert returns.needed(hourly, minutes, horizon, 0);
        assert returns.update(Market.BTC, horizon, replay, minutes, 0, monitor(horizon)) == 1;
        assert returns.view(horizon).getInt("labels") == 1;
        assert !returns.needed(hourly, minutes, horizon, 0);
        assert returns.update(Market.BTC, horizon, replay, minutes, 0, monitor(horizon)) == 0;
    }

    private static void savedForecastsUseFullExactHistory() throws Exception {
        InstrumentState btc = new InstrumentState(Market.BTC);
        Horizon horizon = Horizon.FOUR_HOURS;
        HorizonState holder = btc.horizons.get(horizon);
        holder.model = new LearningModel();
        double[] features = new double[LearningModel.FEATURE_COUNT];
        features[0] = 1;
        long start = 90 * Market.DAY;
        for (int i = 0; i < 8; i++) {
            long reference = start + i * Market.HOUR;
            Bar bar = new Bar(reference, 100, 103, 98, 100, 3);
            Forecast forecast = new Forecast(bar, reference + 1000, horizon.target(reference), features, 0, holder.model, horizon);
            if (i < 4) forecast.settle(102, holder.model);
            holder.forecasts.add(forecast);
        }

        ForecastEngine engine = new ForecastEngine(new ForecastEngine.Store() {
            @Override public String read() { return null; }
            @Override public void write(String value) {}
        });
        engine.restoreLearning(new JSONObject().put("version", 1).put("BTC", btc.json()).toString());
        String oldest = "BTC:4h:" + start + ":" + (start + 1000);
        long lastRef = start + 7 * Market.HOUR;
        String pending = "BTC:4h:" + lastRef + ":" + (lastRef + 1000);
        String wrongIssued = "BTC:4h:" + start + ":" + start;
        assert btc.view(System.currentTimeMillis(), false).getJSONArray("history").length() == 2;
        JSONObject found = new JSONObject(engine.savedForecastOutcomes(false, oldest + "," + pending + "," + wrongIssued));
        assert found.length() == 2;
        assert found.getJSONObject(oldest).getDouble("actual") == 102;
        assert "pending".equals(found.getJSONObject(pending).getString("status"));
        assert new JSONObject(engine.savedForecastOutcomes(true, oldest)).length() == 0;
        assert new JSONObject(engine.savedForecastOutcomes(false, String.join(",", Collections.nCopies(51, oldest)))).length() == 0;
    }

    private static void sampleCallsUsePriorReplayEvidence() throws Exception {
        long now = java.time.Instant.parse("2026-12-07T00:49:00Z").toEpochMilli();
        InstrumentState sample = Demo.build(Market.XRP, now);
        HorizonState fourHours = sample.horizons.get(Horizon.FOUR_HOURS);
        Forecast sampleCall = fourHours.latest();
        assert "up".equals(sampleCall.signal);
        assert sampleCall.probability > 0.65 && sampleCall.probability < 0.75;
        assert sampleCall.gate < 1 && sampleCall.gateChecks == fourHours.liveQuality.count();
        assert sampleCall.gateChecks >= ForecastQuality.MINIMUM_CHECKS;
        Forecast earliestShown = fourHours.forecasts.get(0);
        assert earliestShown.gateChecks < sampleCall.gateChecks;
        assert Forecast.read(sampleCall.json()).gateChecks == sampleCall.gateChecks;

        HorizonState days = sample.horizons.get(Horizon.THIRTY_DAYS);
        assert days.latest().gateChecks < ForecastQuality.MINIMUM_CHECKS;
        assert "neutral".equals(days.latest().signal) && days.latest().gate == 1;
        assert days.view().getJSONObject("quality").getBoolean("gateUsesLive");

        HorizonState live = new HorizonState(Horizon.FOUR_HOURS);
        Bar reference = sample.bars.get(sample.bars.size() - 1);
        live.model = fourHours.model;
        live.issue(Market.XRP, sample.bars, now, sampleCall.features, 0);
        assert live.latest().reference == reference.at && live.latest().probability > 0.65;
        assert live.latest().gateChecks == 0 && "neutral".equals(live.latest().signal);

        JSONObject earlierVersion = live.latest().json();
        earlierVersion.remove("gateChecks");
        assert Forecast.read(earlierVersion).gateChecks == -1;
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
