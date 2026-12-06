package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import com.signallab.core.Market.Readings;
import java.util.ArrayList;
import java.util.Collections;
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
    final NewsTimeline timeline = new NewsTimeline();
    long newsCheckedAt;
    boolean newsUnavailable;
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
        if (input.archive != null || input.bars != null) {
            archive = TrainingArchive.merge(market, trainingBars(),
                input.archive == null ? Collections.emptyList() : input.archive,
                input.bars == null ? bars : input.bars);
        }
        if (input.bars != null) {
            bars = input.bars;
            ReplaySeries bootstrap = null;
            for (HorizonState state : horizons.values()) {
                if (state.needsBootstrap()) {
                    if (bootstrap == null) bootstrap = new ReplaySeries(market.crypto(), bars, timeline);
                    state.model = LearningModel.fit(state.horizon, bootstrap, bars.size() - 1);
                }
                state.settle(bars, now);
            }
            issue(now);
        }
    }

    void applyNews(List<Headline> headlines, long now) {
        newsUnavailable = headlines == null;
        if (headlines == null) return;
        news = timeline.capture(headlines, now);
        newsCheckedAt = now;
    }

    private InstrumentState copy() {
        InstrumentState updated = new InstrumentState(market);
        updated.bars = bars;
        updated.archive = archive;
        updated.horizons.putAll(horizons);
        updated.issues = issues;
        updated.quote = quote;
        updated.intraday = intraday;
        updated.checkedAt = checkedAt;
        updated.news = news;
        updated.newsCheckedAt = newsCheckedAt;
        updated.timeline.copyFrom(timeline);
        return updated;
    }

    InstrumentState withNews(List<Headline> headlines, long now) {
        InstrumentState updated = copy();
        updated.applyNews(headlines, now);
        return updated;
    }

    InstrumentState withTraining(EnumMap<Horizon, HistoricalTraining> updates) {
        InstrumentState updated = copy();
        for (Horizon horizon : updates.keySet()) {
            updated.horizons.put(horizon, horizons.get(horizon).withTraining(updates.get(horizon)));
        }
        return updated;
    }

    boolean sameNews(InstrumentState other) {
        if (!timeline.unchangedFrom(other.timeline) || news.size() != other.news.size()) return false;
        for (int i = 0; i < news.size(); i++) {
            if (!news.get(i).title.equals(other.news.get(i).title)) return false;
        }
        return true;
    }

    List<Bar> trainingBars() {
        return archive.isEmpty() ? bars : archive;
    }

    boolean importTraining(List<Bar> imported) {
        List<Bar> previous = trainingBars();
        List<Bar> updated = TrainingArchive.merge(market, previous, imported, bars);
        if (sameCandles(previous, updated)) return false;
        archive = updated;
        for (HorizonState horizon : horizons.values()) horizon.training.archiveChanged();
        return true;
    }

    private static boolean sameCandles(List<Bar> before, List<Bar> after) {
        if (before.size() != after.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            if (!before.get(i).sameValues(after.get(i))) return false;
        }
        return true;
    }

    void issue(long now) {
        if (bars.size() <= LearningModel.WARMUP || !historyFresh(now)) return;
        double[] priceInputs = LearningModel.inputs(bars, bars.size() - 1, 0);
        for (HorizonState state : horizons.values()) {
            NewsTimeline.Signal signal = timeline.knownAt(state.horizon, now);
            double[] inputs = priceInputs.clone();
            inputs[LearningModel.NEWS] = signal.value;
            state.issue(bars, now, inputs, signal.count);
        }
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
        for (int i = Math.max(0, bars.size() - 900); i < bars.size(); i++) {
            Bar bar = bars.get(i);
            series.put(new JSONArray().put(bar.at).put(bar.close));
        }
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
            .put("newsCheckedAt", newsCheckedAt).put("newsUnavailable", newsUnavailable)
            .put("newsImpact", timeline.reactions(market, bars))
            .put("forecast", primaryView.get("forecast")).put("horizons", choices).put("history", history())
            .put("training", primary().training.view().put("candles", trainingBars().size()))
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
            .put("newsTimeline", timeline.json()).put("newsCheckedAt", newsCheckedAt).put("newsUnavailable", newsUnavailable)
            .put("quote", quote).put("intraday", intraday).put("archive", archivedOnly())
            .put("checkedAt", checkedAt).put("issues", new JSONArray(issues)).put("horizons", extra));
    }

    private JSONArray archivedOnly() throws JSONException {
        JSONArray older = new JSONArray();
        int current = 0;
        for (Bar bar : archive) {
            while (current < bars.size() && bars.get(current).at < bar.at) current++;
            if (current == bars.size() || bars.get(current).at != bar.at) older.put(bar.json());
        }
        return older;
    }

    static InstrumentState read(Market market, JSONObject data) throws JSONException {
        InstrumentState state = new InstrumentState(market);
        JSONArray bars = data.getJSONArray("bars");
        for (int i = 0; i < bars.length(); i++) state.bars.add(Bar.read(bars.getJSONArray(i)));
        JSONArray headlines = data.getJSONArray("news");
        for (int i = 0; i < headlines.length(); i++) state.news.add(Headline.read(headlines.getJSONObject(i)));
        state.timeline.read(data.optJSONArray("newsTimeline"));
        state.newsCheckedAt = data.optLong("newsCheckedAt");
        state.newsUnavailable = data.optBoolean("newsUnavailable");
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
        if (savedArchive != null && savedArchive.length() > 0) {
            state.archive = TrainingArchive.merge(market, TrainingArchive.readRows(savedArchive), new ArrayList<>(), state.bars);
        }
        state.checkedAt = data.getLong("checkedAt");
        return state;
    }
}
