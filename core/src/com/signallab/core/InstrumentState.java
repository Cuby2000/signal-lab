package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import com.signallab.core.Market.Readings;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class InstrumentState {
    final Market market;
    List<Bar> bars = new ArrayList<>();
    List<Headline> news = new ArrayList<>();
    final List<Forecast> forecasts = new ArrayList<>();
    List<String> issues = new ArrayList<>();
    JSONObject quote;
    JSONArray intraday = new JSONArray();
    private List<Bar> archive = new ArrayList<>();
    final HistoricalTraining training = new HistoricalTraining();
    LearningModel model;
    long checkedAt;

    InstrumentState(Market market) {
        this.market = market;
    }

    void apply(Readings input, long now) {
        checkedAt = input.obtainedAt;
        issues = input.issues;
        if (input.quote != null && (quote == null || input.quote.optLong("time") >= quote.optLong("time"))) {
            quote = input.quote;
        }
        if (input.intraday != null && input.intraday.length() > 0) intraday = input.intraday;
        if (input.news != null) news = input.news;
        news.removeIf(item -> item.at > now || item.at < now - 3 * Market.DAY);
        if (input.bars != null) {
            archive = TrainingArchive.merge(market, trainingBars(), new ArrayList<>(), input.bars);
            bars = input.bars;
            if (model == null || model.baselineSamples < 12 && model.resolved.total == 0 && forecasts.isEmpty()) {
                model = LearningModel.fit(market, bars, bars.size() - 1);
            }
            settle(now);
            issue(now);
        }
    }

    List<Bar> trainingBars() {
        return archive.isEmpty() ? bars : archive;
    }

    void importTraining(List<Bar> imported) {
        archive = TrainingArchive.merge(market, trainingBars(), imported, bars);
    }

    private void settle(long now) {
        for (Forecast forecast : forecasts) {
            if (!forecast.status.equals("pending") || forecast.target > now) continue;
            Bar actual = at(forecast.target);
            if (actual != null) {
                forecast.settle(actual.close, model);
            } else if (now - forecast.target > (market.crypto() ? Market.DAY : 4 * Market.DAY)) {
                forecast.status = "unavailable";
            }
        }
    }

    void issue(long now) {
        if (bars.size() <= LearningModel.WARMUP || model.baselineSamples < 12) return;
        Bar bar = bars.get(bars.size() - 1);
        if (!historyFresh(now)) return;
        Forecast previous = latest();
        if (previous != null && (previous.reference >= bar.at || previous.target > bar.at)) return;
        long target = market.target(bar.at);
        if (target - now < 5 * 60_000L) return;
        double[] inputs = LearningModel.inputs(bars, bars.size() - 1, Headline.signal(news, now));
        forecasts.add(new Forecast(bar, now, target, inputs, news.size(), model));
        if (forecasts.size() > 240) forecasts.remove(0);
    }

    private Bar at(long time) {
        for (int i = bars.size() - 1; i >= 0; i--) {
            Bar bar = bars.get(i);
            if (bar.at == time) return bar;
            if (bar.at < time) break;
        }
        return null;
    }

    private Forecast latest() {
        return forecasts.isEmpty() ? null : forecasts.get(forecasts.size() - 1);
    }

    private boolean historyFresh(long now) {
        if (bars.isEmpty()) return false;
        long latest = bars.get(bars.size() - 1).at;
        if (market.crypto()) return latest <= now && now - latest < Market.HOUR + 12 * 60_000L;
        return latest == Sessions.completedClose(now);
    }

    private boolean quoteFresh(long now) {
        if (quote == null) return false;
        long time = quote.optLong("time");
        if (time <= 0 || time > now + 60_000L) return false;
        if (market.crypto()) return now - time <= 15 * 60_000L;
        if (quote.optBoolean("open")) return now - time <= 35 * 60_000L;
        return Sessions.date(time).equals(Sessions.date(Sessions.completedClose(now)));
    }

    JSONObject view(long now) throws JSONException {
        JSONArray series = new JSONArray();
        for (Bar bar : bars) series.put(new JSONArray().put(bar.at).put(bar.close));
        JSONArray headlines = new JSONArray();
        for (Headline article : news) {
            if (article.at <= now && article.at >= now - 3 * Market.DAY) headlines.put(article.json());
        }
        JSONArray history = new JSONArray();
        int floor = Math.max(0, forecasts.size() - 70);
        for (int i = forecasts.size() - 1; i >= floor; i--) history.put(forecasts.get(i).view());
        JSONObject price = quote;
        if (price == null && !bars.isEmpty()) {
            Bar bar = bars.get(bars.size() - 1);
            price = MarketFeeds.quote(bar.close, null, bar.at, false, false, "", market.source);
        }
        return new JSONObject().put("symbol", market.name()).put("name", market.name).put("kind", market.kind)
            .put("source", market.source).put("quote", price == null ? JSONObject.NULL : price)
            .put("fresh", quoteFresh(now)).put("historyFresh", historyFresh(now)).put("checkedAt", checkedAt)
            .put("bars", series).put("intraday", intraday).put("news", headlines).put("issues", new JSONArray(issues))
            .put("forecast", latest() != null ? latest().view() : JSONObject.NULL).put("history", history)
            .put("training", training.json().put("candles", trainingBars().size()))
            .put("stats", model != null ? model.stats() : new LearningModel().stats());
    }

    JSONObject json() throws JSONException {
        JSONArray storedBars = new JSONArray();
        for (Bar bar : bars) storedBars.put(bar.json());
        JSONArray storedNews = new JSONArray();
        for (Headline item : news) storedNews.put(item.json());
        JSONArray storedForecasts = new JSONArray();
        for (Forecast forecast : forecasts) storedForecasts.put(forecast.json());
        return new JSONObject().put("bars", storedBars).put("news", storedNews).put("forecasts", storedForecasts)
            .put("quote", quote).put("intraday", intraday).put("model", model == null ? null : model.json())
            .put("archive", TrainingArchive.rows(archive)).put("training", training.json())
            .put("checkedAt", checkedAt).put("issues", new JSONArray(issues));
    }

    static InstrumentState read(Market market, JSONObject data) throws JSONException {
        InstrumentState state = new InstrumentState(market);
        JSONArray bars = data.getJSONArray("bars");
        for (int i = 0; i < bars.length(); i++) state.bars.add(Bar.read(bars.getJSONArray(i)));
        JSONArray headlines = data.getJSONArray("news");
        for (int i = 0; i < headlines.length(); i++) state.news.add(Headline.read(headlines.getJSONObject(i)));
        JSONArray forecasts = data.getJSONArray("forecasts");
        for (int i = 0; i < forecasts.length(); i++) state.forecasts.add(Forecast.read(forecasts.getJSONObject(i)));
        JSONArray issues = data.optJSONArray("issues");
        if (issues != null) for (int i = 0; i < issues.length(); i++) state.issues.add(issues.getString(i));
        state.quote = data.optJSONObject("quote");
        state.intraday = data.getJSONArray("intraday");
        JSONArray savedArchive = data.optJSONArray("archive");
        if (savedArchive != null) state.archive = TrainingArchive.readRows(savedArchive);
        state.training.read(data.optJSONObject("training"));
        if (data.optJSONObject("model") != null) state.model = LearningModel.read(data.getJSONObject("model"));
        state.checkedAt = data.getLong("checkedAt");
        return state;
    }
}
