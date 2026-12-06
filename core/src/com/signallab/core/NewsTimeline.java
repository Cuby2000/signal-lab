package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
        Map<Headline, Set<String>> recentStories = new LinkedHashMap<>();
        for (Headline item : records) {
            if (now - item.observed <= 125 * Market.DAY) archive.put(key(item.title), item);
            if (now - item.observed <= 2 * Market.DAY) recentStories.put(item, words(item.title));
        }
        List<Headline> visible = new ArrayList<>();
        Set<String> shownTitles = new HashSet<>();
        for (Headline item : incoming) {
            String key = key(item.title);
            Headline original = archive.get(key);
            if (original == null) {
                Set<String> tokens = words(item.title);
                if (tokens.size() >= 6 && repeats(item, tokens, recentStories)) continue;
                long observed = item.observed > 0 ? item.observed : now;
                original = new Headline(item.title, item.source, "", item.at, observed, item.score);
                archive.put(key, original);
                recentStories.put(original, tokens);
            }
            if (shownTitles.add(key)) {
                visible.add(new Headline(original.title, original.source, item.url, original.at, original.observed, original.score));
            }
        }
        records.clear();
        records.addAll(archive.values());
        records.sort(Comparator.comparingLong(item -> item.observed));
        if (records.size() > MAX_HEADLINES) records.subList(0, records.size() - MAX_HEADLINES).clear();
        Comparator<Headline> latestFirst = Comparator.comparingLong((Headline item) -> item.at).reversed();
        visible.sort(latestFirst);
        List<Headline> shown = new ArrayList<>();
        for (Headline item : visible) {
            if (NewsFeeds.primarySource(item.source)) shown.add(item);
            if (shown.size() == 8) break;
        }
        for (Headline item : visible) {
            if (!shown.contains(item)) shown.add(item);
            if (shown.size() == 24) break;
        }
        shown.sort(latestFirst);
        return shown;
    }

    private static Set<String> words(String title) {
        Set<String> result = new HashSet<>();
        for (String word : title.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() >= 3) result.add(word);
        }
        return result;
    }

    private static boolean repeats(Headline candidate, Set<String> tokens, Map<Headline, Set<String>> recent) {
        for (Map.Entry<Headline, Set<String>> entry : recent.entrySet()) {
            Headline existing = entry.getKey();
            if (Math.abs(candidate.at - existing.at) > Market.DAY || candidate.score * existing.score < 0 ||
                NewsFeeds.primarySource(candidate.source) && !NewsFeeds.primarySource(existing.source)) continue;
            Set<String> words = entry.getValue();
            if (Math.abs(tokens.size() - words.size()) > 3) continue;
            int shared = 0;
            for (String token : tokens) if (words.contains(token)) shared++;
            if (shared >= 6 && ((double) shared / (tokens.size() + words.size() - shared)) >= 0.78) return true;
        }
        return false;
    }

    Signal knownAt(Horizon horizon, long time) {
        double scale = horizon.daily ? Market.DAY * Math.max(2, horizon.bars * 0.4) :
            horizon.minute ? Market.MINUTE * Math.max(10, horizon.bars * 2)
            : Market.HOUR * (horizon.crypto ? Math.max(3, horizon.bars * 1.4) : 24 * Math.sqrt(horizon.bars));
        double weightedScore = 0;
        double totalWeight = 0;
        double events = 0;
        int count = 0;
        int i = lastObservedBy(time);
        for (; i >= 0; i--) {
            Headline item = records.get(i);
            if (time - item.observed > 4 * scale) break;
            long age = time - item.at;
            if (age < 0 || age > 4 * scale) continue;
            double weight = Math.exp(-age / scale) * (NewsFeeds.primarySource(item.source) ? 1.0 : 0.70);
            if (NewsFeeds.macroRelease(item.source, item.title)) events += weight;
            weightedScore += weight * item.score;
            totalWeight += weight;
            count++;
        }
        return new Signal(weightedScore / Math.max(1, totalWeight), Math.min(1, events), count);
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

    JSONObject reactions(Market market, List<Bar> observedBars, List<Bar> minuteBars) throws JSONException {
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
                .put("minuteMove", market.crypto() ? reaction(minuteBars, item.observed, Horizon.FIFTEEN_MINUTES) : JSONObject.NULL)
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
        if (anchor.at - observed > (horizon.minute ? 2 * Market.MINUTE : horizon.crypto ? 2 * Market.HOUR : 5 * Market.DAY)) return JSONObject.NULL;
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
        final double value, event;
        final int count;

        Signal(double value, double event, int count) {
            this.value = value;
            this.event = event;
            this.count = count;
        }
    }
}
