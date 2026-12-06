package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import com.signallab.core.Market.Readings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class InstrumentState {
    final Market market;
    List<Bar> bars = new ArrayList<>();
    List<Headline> news = new ArrayList<>();
    final EnumMap<Horizon, HorizonState> horizons = new EnumMap<>(Horizon.class);
    List<String> issues = new ArrayList<>();
    JSONObject quote;
    JSONArray intraday = new JSONArray();
    private List<Bar> archive = new ArrayList<>();
    long checkedAt;

    InstrumentState(Market market) {
        this.market = market;
        for (Horizon horizon : Horizon.forMarket(market)) horizons.put(horizon, new HorizonState(horizon));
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
            for (HorizonState state : horizons.values()) state.apply(bars, now);
            issue(now);
        }
    }

    List<Bar> trainingBars() {
        return archive.isEmpty() ? bars : archive;
    }

    void importTraining(List<Bar> imported) {
        archive = TrainingArchive.merge(market, trainingBars(), imported, bars);
    }

    void issue(long now) {
        if (bars.size() <= LearningModel.WARMUP || !historyFresh(now)) return;
        double[] inputs = LearningModel.inputs(bars, bars.size() - 1, Headline.signal(news, now));
        for (HorizonState state : horizons.values()) state.issue(bars, now, inputs, news.size());
    }

    HorizonState primary() {
        return horizons.get(Horizon.defaultFor(market));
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
        JSONArray choices = new JSONArray();
        JSONObject primaryView = null;
        for (HorizonState state : horizons.values()) {
            JSONObject choice = state.view();
            choices.put(choice);
            if (state == primary()) primaryView = choice;
        }
        JSONObject price = quote;
        if (price == null && !bars.isEmpty()) {
            Bar bar = bars.get(bars.size() - 1);
            price = MarketFeeds.quote(bar.close, null, bar.at, false, false, "", market.source);
        }
        return new JSONObject().put("symbol", market.name()).put("name", market.name).put("kind", market.kind)
            .put("source", market.source).put("quote", price == null ? JSONObject.NULL : price)
            .put("fresh", quoteFresh(now)).put("historyFresh", historyFresh(now)).put("checkedAt", checkedAt)
            .put("bars", series).put("intraday", intraday).put("news", headlines).put("issues", new JSONArray(issues))
            .put("forecast", primaryView.get("forecast")).put("horizons", choices).put("history", history())
            .put("training", primary().training.json().put("candles", trainingBars().size()))
            .put("stats", primaryView.get("stats"));
    }

    private JSONArray history() throws JSONException {
        List<RecordedForecast> recent = new ArrayList<>();
        for (HorizonState state : horizons.values()) {
            int visible = state == primary() ? 70 : 18;
            int floor = Math.max(0, state.forecasts.size() - visible);
            for (int i = state.forecasts.size() - 1; i >= floor; i--) {
                recent.add(new RecordedForecast(state, state.forecasts.get(i)));
            }
        }
        recent.sort(Comparator.comparingLong((RecordedForecast entry) -> entry.forecast.issued).reversed());
        JSONArray rows = new JSONArray();
        for (RecordedForecast entry : recent) rows.put(entry.state.forecastView(entry.forecast));
        return rows;
    }

    private static final class RecordedForecast {
        final HorizonState state;
        final Forecast forecast;

        RecordedForecast(HorizonState state, Forecast forecast) {
            this.state = state;
            this.forecast = forecast;
        }
    }

    JSONObject json() throws JSONException {
        JSONArray storedBars = new JSONArray();
        for (Bar bar : bars) storedBars.put(bar.json());
        JSONArray storedNews = new JSONArray();
        for (Headline item : news) storedNews.put(item.json());
        JSONObject extra = new JSONObject();
        for (HorizonState state : horizons.values()) {
            if (state != primary()) extra.put(state.horizon.id, state.write(new JSONObject()));
        }
        // Keep the original horizon in its existing keys so older signed builds can read it.
        return primary().write(new JSONObject().put("bars", storedBars).put("news", storedNews)
            .put("quote", quote).put("intraday", intraday).put("archive", TrainingArchive.rows(archive))
            .put("checkedAt", checkedAt).put("issues", new JSONArray(issues)).put("horizons", extra));
    }

    static InstrumentState read(Market market, JSONObject data) throws JSONException {
        InstrumentState state = new InstrumentState(market);
        JSONArray bars = data.getJSONArray("bars");
        for (int i = 0; i < bars.length(); i++) state.bars.add(Bar.read(bars.getJSONArray(i)));
        JSONArray headlines = data.getJSONArray("news");
        for (int i = 0; i < headlines.length(); i++) state.news.add(Headline.read(headlines.getJSONObject(i)));
        state.primary().read(data);
        JSONObject extra = data.optJSONObject("horizons");
        if (extra != null) {
            for (HorizonState horizon : state.horizons.values()) {
                if (horizon != state.primary() && extra.has(horizon.horizon.id)) {
                    horizon.read(extra.getJSONObject(horizon.horizon.id));
                }
            }
        }
        JSONArray issues = data.optJSONArray("issues");
        if (issues != null) for (int i = 0; i < issues.length(); i++) state.issues.add(issues.getString(i));
        state.quote = data.optJSONObject("quote");
        state.intraday = data.getJSONArray("intraday");
        JSONArray savedArchive = data.optJSONArray("archive");
        if (savedArchive != null) state.archive = TrainingArchive.readRows(savedArchive);
        state.checkedAt = data.getLong("checkedAt");
        return state;
    }
}
