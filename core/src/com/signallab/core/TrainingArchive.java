package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class TrainingArchive {
    static final int MAX_FILE_BYTES = 48 * 1024 * 1024;
    private static final String FORMAT = "signal-lab-training";

    private TrainingArchive() {}

    static List<Bar> merge(Market market, List<Bar> saved, List<Bar> added, List<Bar> live) {
        return merge(market.historyLimit(), saved, added, live);
    }

    static List<Bar> merge(int limit, List<Bar> saved, List<Bar> added, List<Bar> live) {
        TreeMap<Long, Bar> merged = new TreeMap<>();
        for (Bar bar : saved) merged.put(bar.at, bar);
        for (Bar bar : added) merged.put(bar.at, bar);
        for (Bar bar : live) merged.put(bar.at, bar);
        while (merged.size() > limit) merged.pollFirstEntry();
        return new ArrayList<>(merged.values());
    }

    static JSONArray rows(List<Bar> bars) throws JSONException {
        JSONArray rows = new JSONArray();
        for (Bar bar : bars) rows.put(bar.json());
        return rows;
    }

    static List<Bar> readRows(JSONArray rows) throws JSONException {
        List<Bar> bars = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) bars.add(Bar.read(rows.getJSONArray(i)));
        return bars;
    }

    static String export(EnumMap<Market, InstrumentState> instruments) throws JSONException {
        JSONObject markets = new JSONObject();
        JSONObject minutes = new JSONObject();
        JSONObject daily = new JSONObject();
        for (InstrumentState instrument : instruments.values()) {
            markets.put(instrument.market.name(), rows(instrument.trainingBars()));
            if (instrument.market.crypto()) minutes.put(instrument.market.name(), rows(instrument.minuteTrainingBars()));
            if (instrument.market.crypto()) daily.put(instrument.market.name(), rows(instrument.dailyTrainingBars()));
        }
        return new JSONObject().put("format", FORMAT).put("version", 1).put("markets", markets)
            .put("minuteMarkets", minutes).put("dailyMarkets", daily).toString();
    }

    static Imported parse(String content, long now) throws JSONException {
        JSONObject file = new JSONObject(content);
        if (!FORMAT.equals(file.optString("format")) || file.optInt("version") != 1) {
            throw new JSONException("Unsupported training file format");
        }
        Imported input = new Imported(parseMarkets(file.getJSONObject("markets"), now, 0),
            parseMarkets(file.optJSONObject("minuteMarkets"), now, Market.MINUTE),
            parseMarkets(file.optJSONObject("dailyMarkets"), now, Market.DAY));
        if (input.regular.isEmpty() && input.minute.isEmpty() && input.daily.isEmpty()) throw new JSONException("Training file has no candles");
        return input;
    }

    private static EnumMap<Market, List<Bar>> parseMarkets(JSONObject markets, long now, long step) throws JSONException {
        EnumMap<Market, List<Bar>> result = new EnumMap<>(Market.class);
        if (markets == null) return result;
        Iterator<String> symbols = markets.keys();
        while (symbols.hasNext()) {
            String symbol = symbols.next();
            Market market;
            try {
                market = Market.valueOf(symbol);
            } catch (IllegalArgumentException error) {
                throw new JSONException("Unknown market " + symbol);
            }
            List<Bar> bars = readRows(markets.getJSONArray(symbol));
            for (Bar bar : bars) {
                if (!validImportedBar(market, bar, now, step)) throw new JSONException("Invalid candle for " + symbol);
            }
            if (!bars.isEmpty()) result.put(market, bars);
        }
        return result;
    }

    private static boolean validImportedBar(Market market, Bar bar, long now, long step) {
        if (!bar.valid() || bar.at > now || bar.low > Math.min(bar.open, bar.close)
            || bar.high < Math.max(bar.open, bar.close)) return false;
        if (step > 0) return market.crypto() && bar.at % step == 0;
        if (market.crypto()) return bar.at % Market.HOUR == 0;
        LocalDate session = Sessions.date(bar.at);
        return Sessions.isSession(session) && Sessions.close(session) == bar.at;
    }

    static final class Imported {
        final EnumMap<Market, List<Bar>> regular, minute, daily;

        Imported(EnumMap<Market, List<Bar>> regular, EnumMap<Market, List<Bar>> minute, EnumMap<Market, List<Bar>> daily) {
            this.regular = regular;
            this.minute = minute;
            this.daily = daily;
        }
    }
}
