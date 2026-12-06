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
    List<Bar> minuteBars = Collections.emptyList();
    private List<Bar> minuteArchive = Collections.emptyList();
    List<Bar> dailyBars = Collections.emptyList();
    private List<Bar> dailyArchive = Collections.emptyList();
    long minuteCheckedAt;
    boolean minuteUnavailable;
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
        apply(input, now, null);
    }

    void apply(Readings input, long now, InstrumentState leader) {
        checkedAt = input.obtainedAt;
        issues = input.issues;
        if (input.quote != null && (quote == null || input.quote.optLong("time") >= quote.optLong("time"))) {
            quote = input.quote;
        }
        if (input.intraday != null && input.intraday.length() > 0) intraday = input.intraday;
        if (input.archive != null || input.bars != null) {
            List<Bar> previous = trainingBars();
            archive = TrainingArchive.merge(market, previous,
                input.archive == null ? Collections.emptyList() : input.archive,
                input.bars == null ? bars : input.bars);
            if (filledGap(previous, archive)) {
                for (HorizonState state : horizons.values()) {
                    if (!state.horizon.minute && !state.horizon.daily) state.training.archiveChanged();
                }
            }
        }
        if (input.bars != null) {
            bars = input.bars;
            ReplaySeries bootstrap = null;
            for (HorizonState state : horizons.values()) {
                if (state.horizon.minute || state.horizon.daily) continue;
                if (state.needsBootstrap()) {
                    if (bootstrap == null) bootstrap = new ReplaySeries(market.crypto(), trainingBars(), timeline);
                    state.model = LearningModel.fit(state.horizon, bootstrap, bootstrap.bars.size() - 1);
                }
                state.settle(bars, now);
            }
            issue(now, leader);
        }
        if (input.daily != null) applyDaily(input.daily, now, leader);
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
        updated.minuteBars = minuteBars;
        updated.minuteArchive = minuteArchive;
        updated.dailyBars = dailyBars;
        updated.dailyArchive = dailyArchive;
        updated.minuteCheckedAt = minuteCheckedAt;
        updated.minuteUnavailable = minuteUnavailable;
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
            HorizonState previous = horizons.get(horizon);
            HistoricalTraining replacement = updates.get(horizon);
            if (previous.training.sameArchive(replacement)) {
                updated.horizons.put(horizon, previous.withTraining(replacement));
            }
        }
        return updated;
    }

    InstrumentState withMinuteCandles(List<Bar> candles, long now) throws JSONException {
        return withMinuteCandles(candles, now, null);
    }

    InstrumentState withMinuteCandles(List<Bar> candles, long now, InstrumentState leader) throws JSONException {
        InstrumentState updated = copy();
        updated.minuteUnavailable = candles == null;
        if (candles == null) return updated;
        updated.minuteCheckedAt = now;
        List<Bar> merged = TrainingArchive.merge(Market.MINUTE_HISTORY, minuteBars, candles, Collections.emptyList());
        if (sameCandles(minuteBars, merged)) return updated;
        updated.minuteBars = merged;
        if (!minuteArchive.isEmpty()) {
            updated.minuteArchive = TrainingArchive.merge(Market.MINUTE_HISTORY, minuteArchive, Collections.emptyList(), merged);
        }
        boolean repaired = filledGap(minuteTrainingBars(), updated.minuteTrainingBars());
        ReplaySeries series = new ReplaySeries(Market.MINUTE, merged, timeline,
            leader == null ? Collections.emptyList() : leader.minuteBars);
        for (HorizonState state : horizons.values()) {
            if (!state.horizon.minute) continue;
            HorizonState fresh = new HorizonState(state.horizon);
            fresh.read(state.write(new JSONObject()));
            if (repaired) fresh.training.archiveChanged();
            if (fresh.needsBootstrap()) fresh.model = LearningModel.fit(fresh.horizon, series, merged.size() - 1);
            fresh.settle(merged, now);
            updated.horizons.put(fresh.horizon, fresh);
        }
        updated.issueMinutes(now, series);
        return updated;
    }

    private void applyDaily(List<Bar> candles, long now, InstrumentState leader) {
        List<Bar> previous = dailyTrainingBars();
        dailyBars = TrainingArchive.merge(Market.DAILY_HISTORY, dailyBars, candles, Collections.emptyList());
        if (!dailyArchive.isEmpty()) dailyArchive = TrainingArchive.merge(Market.DAILY_HISTORY,
            dailyArchive, Collections.emptyList(), dailyBars);
        boolean repaired = filledGap(previous, dailyTrainingBars());
        ReplaySeries series = new ReplaySeries(Market.DAY, dailyBars, timeline,
            leader == null ? Collections.emptyList() : leader.dailyBars);
        for (HorizonState state : horizons.values()) {
            if (!state.horizon.daily) continue;
            if (repaired) state.training.archiveChanged();
            if (state.needsBootstrap()) state.model = LearningModel.fit(state.horizon, series, dailyBars.size() - 1);
            state.settle(dailyBars, now);
        }
        issueDaily(now, series);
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

    List<Bar> minuteTrainingBars() {
        return minuteArchive.isEmpty() ? minuteBars : minuteArchive;
    }

    List<Bar> dailyTrainingBars() {
        return dailyArchive.isEmpty() ? dailyBars : dailyArchive;
    }

    List<Bar> trainingBars(Horizon horizon) {
        return horizon.minute ? minuteTrainingBars() : horizon.daily ? dailyTrainingBars() : trainingBars();
    }

    boolean importTraining(List<Bar> imported, boolean minute) {
        List<Bar> previous = minute ? minuteTrainingBars() : trainingBars();
        int limit = minute ? Market.MINUTE_HISTORY : market.historyLimit();
        List<Bar> updated = TrainingArchive.merge(limit, previous, imported, minute ? minuteBars : bars);
        if (sameCandles(previous, updated)) return false;
        if (minute) minuteArchive = updated;
        else archive = updated;
        for (HorizonState horizon : horizons.values()) {
            if (!horizon.horizon.daily && horizon.horizon.minute == minute) horizon.training.archiveChanged();
            if (minute && horizon.horizon == Horizon.ONE_HOUR) horizon.training.returns.hourlyMinutesChanged();
        }
        return true;
    }

    boolean importDaily(List<Bar> imported) {
        List<Bar> previous = dailyTrainingBars();
        List<Bar> updated = TrainingArchive.merge(Market.DAILY_HISTORY, previous, imported, dailyBars);
        if (sameCandles(previous, updated)) return false;
        dailyArchive = updated;
        for (HorizonState state : horizons.values()) {
            if (state.horizon.daily) state.training.archiveChanged();
        }
        return true;
    }

    private static boolean sameCandles(List<Bar> before, List<Bar> after) {
        if (before.size() != after.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            if (!before.get(i).sameValues(after.get(i))) return false;
        }
        return true;
    }

    private static boolean filledGap(List<Bar> previous, List<Bar> now) {
        if (previous.size() < 2 || now.size() < 2) return false;
        int i = 0;
        long oldest = previous.get(0).at;
        long latest = previous.get(previous.size() - 1).at;
        for (Bar incoming : now) {
            if (incoming.at <= oldest) continue;
            if (incoming.at >= latest) break;
            while (previous.get(i).at < incoming.at) i++;
            if (previous.get(i).at > incoming.at) return true;
        }
        return false;
    }

    void issue(long now) {
        issue(now, null);
    }

    private void issue(long now, InstrumentState leader) {
        if (bars.size() <= LearningModel.WARMUP || !historyFresh(now)) return;
        double[] priceInputs = LearningModel.inputs(bars, bars.size() - 1, 0);
        if (leader != null) priceInputs[LearningModel.LEADER] = ReplaySeries.leaderSignal(leader.bars,
            bars.get(bars.size() - 1).at, market.crypto() ? Market.HOUR : 0);
        for (HorizonState state : horizons.values()) {
            if (state.horizon.minute || state.horizon.daily) continue;
            NewsTimeline.Signal signal = timeline.knownAt(state.horizon, now);
            double[] inputs = priceInputs.clone();
            inputs[LearningModel.NEWS] = signal.value;
            inputs[LearningModel.EVENT] = signal.event;
            state.issue(market, bars, now, inputs, signal.count);
        }
    }

    void issueMinutes(long now, ReplaySeries series) {
        if (!series.continuousAtEnd() || now - minuteBars.get(minuteBars.size() - 1).at >= 2 * Market.MINUTE) return;
        issueCryptoClose(now, series, true);
    }

    void issueDaily(long now, ReplaySeries series) {
        if (!series.continuousAtEnd() || dailyBars.get(dailyBars.size() - 1).at != now / Market.DAY * Market.DAY) return;
        issueCryptoClose(now, series, false);
    }

    private void issueCryptoClose(long now, ReplaySeries series, boolean minute) {
        for (HorizonState state : horizons.values()) {
            if (minute ? !state.horizon.minute : !state.horizon.daily) continue;
            NewsTimeline.Signal signal = timeline.knownAt(state.horizon, now);
            state.issue(market, series.bars, now, series.inputs(series.bars.size() - 1, signal), signal.count);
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

    JSONObject view(long now, boolean detail) throws JSONException {
        JSONArray series = new JSONArray();
        List<Bar> chartBars = detail && !market.crypto() ? trainingBars() : bars;
        for (int i = Math.max(0, chartBars.size() - (detail ? 1_100 : 40)); i < chartBars.size(); i++) {
            Bar bar = chartBars.get(i);
            series.put(new JSONArray().put(bar.at).put(bar.close));
        }
        JSONArray minutes = new JSONArray();
        for (int i = Math.max(0, minuteBars.size() - (detail ? 240 : 12)); i < minuteBars.size(); i++) {
            Bar bar = minuteBars.get(i);
            minutes.put(new JSONArray().put(bar.at).put(bar.close));
        }
        JSONArray daily = new JSONArray();
        for (int i = Math.max(0, dailyBars.size() - (detail ? 1_100 : 12)); i < dailyBars.size(); i++) {
            Bar bar = dailyBars.get(i);
            daily.put(new JSONArray().put(bar.at).put(bar.close));
        }
        JSONArray headlines = new JSONArray();
        for (Headline article : news) {
            if (article.at <= now && article.at >= now - 3 * Market.DAY) headlines.put(article.json());
        }
        JSONArray choices = new JSONArray();
        JSONObject primaryView = null;
        for (HorizonState state : horizons.values()) {
            JSONObject choice = state.view();
            choice.put("coverage", state.training.coverage(trainingBars(state.horizon), state.horizon));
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
            .put("minuteChart", minutes).put("minuteCheckedAt", minuteCheckedAt).put("minuteUnavailable", minuteUnavailable)
            .put("dailyChart", daily)
            .put("newsCheckedAt", newsCheckedAt).put("newsUnavailable", newsUnavailable)
            .put("newsImpact", timeline.reactions(market, bars, minuteBars))
            .put("forecast", primaryView.get("forecast")).put("horizons", choices).put("history", history(detail))
            .put("training", primary().training.view().put("candles", trainingBars().size())
                .put("minuteCandles", minuteTrainingBars().size()).put("dailyCandles", dailyTrainingBars().size()))
            .put("stats", primaryView.get("stats"));
    }

    private JSONArray history(boolean detail) throws JSONException {
        List<RecordedForecast> recent = new ArrayList<>();
        for (HorizonState state : horizons.values()) {
            int visible = detail ? (state == primary() ? 70 : 18) : 2;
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
        // Keep the original horizon in its existing keys for backups from earlier versions.
        return primary().write(new JSONObject().put("bars", storedBars).put("news", storedNews)
            .put("newsTimeline", timeline.json()).put("newsCheckedAt", newsCheckedAt).put("newsUnavailable", newsUnavailable)
            .put("quote", quote).put("intraday", intraday).put("archive", archivedOnly(bars, archive))
            .put("minuteBars", TrainingArchive.rows(minuteBars)).put("minuteArchive", archivedOnly(minuteBars, minuteArchive))
            .put("dailyBars", TrainingArchive.rows(dailyBars)).put("dailyArchive", archivedOnly(dailyBars, dailyArchive))
            .put("minuteCheckedAt", minuteCheckedAt)
            .put("checkedAt", checkedAt).put("issues", new JSONArray(issues)).put("horizons", extra));
    }

    private static JSONArray archivedOnly(List<Bar> bars, List<Bar> archive) throws JSONException {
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
        JSONArray savedDaily = data.optJSONArray("dailyBars");
        if (market.crypto() && savedDaily != null) {
            state.dailyBars = TrainingArchive.readRows(savedDaily);
            JSONArray extraDaily = data.optJSONArray("dailyArchive");
            if (extraDaily != null && extraDaily.length() > 0) {
                state.dailyArchive = TrainingArchive.merge(Market.DAILY_HISTORY, TrainingArchive.readRows(extraDaily),
                    Collections.emptyList(), state.dailyBars);
            }
        }
        JSONArray savedMinutes = data.optJSONArray("minuteBars");
        if (market.crypto() && savedMinutes != null) {
            state.minuteBars = TrainingArchive.readRows(savedMinutes);
            JSONArray extraMinutes = data.optJSONArray("minuteArchive");
            if (extraMinutes != null && extraMinutes.length() > 0) {
                state.minuteArchive = TrainingArchive.merge(Market.MINUTE_HISTORY, TrainingArchive.readRows(extraMinutes),
                    Collections.emptyList(), state.minuteBars);
            }
            state.minuteCheckedAt = data.optLong("minuteCheckedAt");
        }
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
