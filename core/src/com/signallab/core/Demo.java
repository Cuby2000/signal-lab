package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONException;

final class Demo {
    private static final double[] PRICES = { 67432.80, 3518.64, 228.68, 142.86, 148.31, 596.11,
        1.84, 0.18, 0.76, 21.73, 28.36, 86.24, 527.78, 440.29, 183.57, 221.33, 529.18, 305.77, 159.05, 518.69 };
    private static final double[] CHANGES = { 2.38, 1.24, 0.64, -1.18, 3.21, -0.31,
        1.15, -1.42, 0.68, 2.05, -0.49, 0.27, 1.53, 0.48, -0.71, 0.51, -0.39, 1.14, 0.65, -0.25 };
    private static final double[] PROFILE = {
        0, .13, .12, .29, .27, .34, .25, .14, .20, .16, .27, .43, .48, .39, .48,
        .45, .64, .60, .79, .72, .95, .91, 1.04, .97, 1
    };

    private Demo() {}

    static InstrumentState build(Market market, long now) throws JSONException {
        int index = market.ordinal();
        InstrumentState state = new InstrumentState(market);
        double price = PRICES[index];
        double change = CHANGES[index];
        long last = market.crypto() ? now / Market.HOUR * Market.HOUR : Sessions.completedClose(now);
        state.bars = bars(market, last, price, change, market.crypto() ? Market.HOUR : 0);
        if (market.crypto()) {
            state.minuteBars = bars(market, now / Market.MINUTE * Market.MINUTE, price, change / 6, Market.MINUTE);
            state.dailyBars = bars(market, now / Market.DAY * Market.DAY, price, change, Market.DAY);
        }
        List<Headline> sampleNews = new ArrayList<>();
        for (int i = 34; i < state.bars.size() - 30; i += market.crypto() ? 18 : 4) {
            long captured = state.bars.get(i).at - 10 * 60_000L;
            double tone = i % 3 == 0 ? -.65 : .65;
            sampleNews.add(new Headline(market.name + (tone > 0 ? " volume picks up in sample " : " sees pressure in sample ")
                + i, "Sample wire", "", captured - 20 * 60_000L, captured, tone));
        }
        state.timeline.capture(sampleNews, now);
        state.applyNews(news(market, now), now);
        for (HorizonState horizon : state.horizons.values()) replay(horizon,
            horizon.horizon.minute ? state.minuteBars : horizon.horizon.daily ? state.dailyBars : state.bars, state.timeline);
        state.quote = MarketFeeds.quote(price, change, market.crypto() ? now - 14_000 : last,
            market.crypto(), false, "", "Sample data");
        state.checkedAt = now;
        if (!market.crypto()) state.intraday = stockLine(last, price, change);
        state.issue(now);
        if (market.crypto()) state.issueMinutes(now, new ReplaySeries(true, true, state.minuteBars, state.timeline));
        if (market.crypto()) state.issueDaily(now, new ReplaySeries(Market.DAY, state.dailyBars, state.timeline));
        return state;
    }

    private static List<Bar> bars(Market market, long last, double price, double change, long step) {
        boolean crypto = market.crypto();
        boolean minute = step == Market.MINUTE;
        int count = minute ? 900 : step == Market.DAY ? 1_240 : crypto ? 810 : 1_620;
        List<Long> dates = new ArrayList<>();
        LocalDate date = Sessions.date(last);
        for (int i = 0; i < count; i++) {
            if (crypto) {
                dates.add(last - i * step);
            } else {
                while (!Sessions.isSession(date)) date = date.minusDays(1);
                dates.add(Sessions.close(date));
                date = date.minusDays(1);
            }
        }
        Collections.reverse(dates);
        Random random = new Random(81L + 32 * market.ordinal());
        double[] prices = new double[count];
        prices[0] = price * .92;
        double momentum = 0;
        for (int i = 1; i < count; i++) {
            momentum = 0.86 * momentum + (minute ? .00024 : .0024) * (random.nextDouble() - 0.47);
            prices[i] = prices[i - 1] * (1 + momentum + (minute ? .00014 : .0014) * (random.nextDouble() - 0.5));
        }
        if (crypto) {
            double base = price / (1 + change / 100);
            double ratio = base / prices[count - PROFILE.length];
            for (int i = 0; i < count - PROFILE.length; i++) prices[i] *= ratio;
            for (int i = 0; i < PROFILE.length; i++) {
                prices[count - PROFILE.length + i] = base + (price - base) * PROFILE[i];
            }
        } else {
            double ratio = price / ((1 + change / 100) * prices[count - 2]);
            for (int i = 0; i < count - 1; i++) prices[i] *= ratio;
            prices[count - 1] = price;
        }
        List<Bar> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double close = prices[i];
            double open = i > 0 ? prices[i - 1] : close;
            double width = close * (.0008 + .0011 * random.nextDouble());
            result.add(new Bar(dates.get(i), open, Math.max(open, close) + width,
                Math.min(open, close) - width, close, 200 + random.nextDouble() * 500));
        }
        return result;
    }

    private static void replay(HorizonState state, List<Bar> bars, NewsTimeline timeline) {
        Horizon horizon = state.horizon;
        int available = (bars.size() - 1 - LearningModel.WARMUP) / horizon.bars;
        int fitWindows = Math.max(12, available / 3);
        int replayWindows = Math.max(0, Math.min(96, available - fitWindows));
        int start = bars.size() - 1 - replayWindows * horizon.bars;
        int firstShown = bars.size() - 1 - 24 * horizon.bars;
        ReplaySeries series = new ReplaySeries(horizon.step, bars, timeline);
        state.model = LearningModel.fit(horizon, series, start);
        for (int i = start; i + horizon.bars < bars.size(); i += horizon.bars) {
            Bar base = bars.get(i);
            Bar end = bars.get(i + horizon.bars);
            NewsTimeline.Signal signal = series.newsAt(i, horizon);
            Forecast forecast = new Forecast(base, base.at + (horizon.minute ? 5_000 : 120_000), end.at,
                series.inputs(i, signal), signal.count, state.model, horizon, null, ForecastComparison.Preference.ORIGINAL,
                state.liveQuality, null);
            forecast.recordQuality(state.liveQuality, end.close);
            forecast.settle(end.close, state.model);
            if (i >= firstShown) state.forecasts.add(forecast);
        }
    }

    private static JSONArray stockLine(long close, double price, double change) throws JSONException {
        JSONArray points = new JSONArray();
        long start = Sessions.date(close).atTime(9, 30).atZone(Sessions.NEW_YORK).toInstant().toEpochMilli();
        double base = price / (1 + change / 100);
        for (int i = 0; i < PROFILE.length; i++) {
            points.put(new JSONArray().put(start + (close - start) * i / (PROFILE.length - 1))
                .put(base + (price - base) * PROFILE[i]));
        }
        return points;
    }

    private static List<Headline> news(Market market, long now) {
        List<Headline> news = new ArrayList<>();
        if (market == Market.BTC) {
            news.add(new Headline("Spot Bitcoin ETFs record a third day of net inflows", "Sample wire", "",
                now - 2 * Market.HOUR, now - 2 * Market.HOUR + 120_000L, 0.76));
            news.add(new Headline("Bitcoin trading volume rises as the U.S. session opens", "Sample wire", "",
                now - 5 * Market.HOUR, now - 5 * Market.HOUR + 120_000L, 0.61));
            news.add(new Headline("Investors await the next U.S. inflation release", "Sample wire", "",
                now - 8 * Market.HOUR, now - 8 * Market.HOUR + 120_000L, 0));
        } else {
            String name = market.name;
            news.add(new Headline(name + " trading activity picks up after a quiet session", "Sample wire", "",
                now - Market.HOUR, now - Market.HOUR + 120_000L, 0.34));
            news.add(new Headline("Markets focus on the upcoming U.S. jobs report", "Sample wire", "",
                now - 5 * Market.HOUR, now - 5 * Market.HOUR + 120_000L, 0));
            news.add(new Headline(name + " sees a dip in daily volume", "Sample wire", "",
                now - 9 * Market.HOUR, now - 9 * Market.HOUR + 120_000L, -0.31));
        }
        return news;
    }
}
