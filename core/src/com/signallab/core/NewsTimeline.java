package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class NewsTimeline {
    private static final int MAX_HEADLINES = 850;
    private static final Pattern TITLE_PUNCTUATION = Pattern.compile("[^a-z0-9]");
    private final List<Headline> records = new ArrayList<>();

    void copyFrom(NewsTimeline source) {
        records.addAll(source.records);
    }

    boolean unchangedFrom(NewsTimeline source) {
        return records.equals(source.records);
    }

    static String key(String title) {
        return TITLE_PUNCTUATION.matcher(title.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    List<Headline> capture(List<Headline> incoming, long now) {
        Map<String, Headline> archive = new LinkedHashMap<>();
        for (Headline item : records) {
            if (now - item.observed <= 125 * Market.DAY) archive.put(key(item.title), item);
        }
        List<Headline> visible = new ArrayList<>();
        for (Headline item : incoming) {
            String key = key(item.title);
            Headline original = archive.get(key);
            if (original == null) {
                long observed = item.observed > 0 ? item.observed : now;
                original = new Headline(item.title, item.source, "", item.at, observed, item.score);
                archive.put(key, original);
            }
            visible.add(new Headline(original.title, original.source, item.url, original.at, original.observed, original.score));
        }
        records.clear();
        records.addAll(archive.values());
        records.sort(Comparator.comparingLong(item -> item.observed));
        if (records.size() > MAX_HEADLINES) records.subList(0, records.size() - MAX_HEADLINES).clear();
        visible.sort(Comparator.comparingLong((Headline item) -> item.at).reversed());
        return new ArrayList<>(visible.subList(0, Math.min(24, visible.size())));
    }

    Signal knownAt(Horizon horizon, long time) {
        double scale = Market.HOUR * (horizon.crypto ? Math.max(3, horizon.bars * 1.4) : 24 * Math.sqrt(horizon.bars));
        double weightedScore = 0;
        double totalWeight = 0;
        int count = 0;
        int i = lastObservedBy(time);
        for (; i >= 0; i--) {
            Headline item = records.get(i);
            if (time - item.observed > 4 * scale) break;
            long age = time - item.at;
            if (age < 0 || age > 4 * scale) continue;
            double weight = Math.exp(-age / scale);
            if (item.source.equals("Federal Reserve")) weight *= 0.7;
            weightedScore += weight * item.score;
            totalWeight += weight;
            count++;
        }
        return new Signal(weightedScore / Math.max(1, totalWeight), count);
    }

    private int lastObservedBy(long time) {
        int low = 0, high = records.size();
        while (low < high) {
            int mid = (low + high) / 2;
            if (records.get(mid).observed <= time) low = mid + 1;
            else high = mid;
        }
        return low - 1;
    }

    JSONObject reactions(Market market, List<Bar> observedBars) throws JSONException {
        Horizon shortHorizon = market.crypto() ? Horizon.ONE_HOUR : Horizon.NEXT_SESSION;
        Horizon longHorizon = market.crypto() ? Horizon.ONE_DAY : Horizon.FIVE_SESSIONS;
        JSONArray result = new JSONArray();
        int recent = Math.max(0, records.size() - 200);
        for (int i = records.size() - 1; i >= recent && result.length() < 10; i--) {
            Headline item = records.get(i);
            Object longMove = reaction(observedBars, item.observed, longHorizon);
            if (records.size() - 1 - i >= 6 && longMove == JSONObject.NULL) continue;
            result.put(new JSONObject().put("title", item.title).put("source", item.source)
                .put("at", item.observed).put("score", item.score)
                .put("shortMove", reaction(observedBars, item.observed, shortHorizon))
                .put("longMove", longMove));
        }
        return new JSONObject().put("shortLabel", shortHorizon.label).put("longLabel", longHorizon.label)
            .put("items", result).put("tracked", records.size());
    }

    private static Object reaction(List<Bar> bars, long observed, Horizon horizon) {
        int reference = firstBarAtOrAfter(bars, observed);
        if (reference >= bars.size()) return JSONObject.NULL;
        Bar anchor = bars.get(reference);
        if (anchor.at - observed > (horizon.crypto ? 2 * Market.HOUR : 5 * Market.DAY)) return JSONObject.NULL;
        long target = horizon.target(anchor.at);
        int end = firstBarAtOrAfter(bars, target);
        if (end >= bars.size() || bars.get(end).at != target) return JSONObject.NULL;
        return (bars.get(end).close / anchor.close - 1) * 100;
    }

    private static int firstBarAtOrAfter(List<Bar> bars, long time) {
        int low = 0, high = bars.size();
        while (low < high) {
            int mid = (low + high) / 2;
            if (bars.get(mid).at < time) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    JSONArray json() throws JSONException {
        JSONArray output = new JSONArray();
        for (Headline record : records) output.put(record.json());
        return output;
    }

    void read(JSONArray history) throws JSONException {
        if (history == null) return;
        for (int i = Math.max(0, history.length() - MAX_HEADLINES); i < history.length(); i++) {
            Headline item = Headline.read(history.getJSONObject(i));
            if (item.observed >= item.at && item.observed > 0) records.add(item);
        }
        records.sort(Comparator.comparingLong(item -> item.observed));
    }

    static final class Signal {
        final double value;
        final int count;

        Signal(double value, int count) {
            this.value = value;
            this.count = count;
        }
    }
}
