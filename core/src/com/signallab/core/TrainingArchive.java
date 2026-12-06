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
    static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    private static final String FORMAT = "signal-lab-training";

    private TrainingArchive() {}

    static List<Bar> merge(Market market, List<Bar> saved, List<Bar> added, List<Bar> live) {
        TreeMap<Long, Bar> merged = new TreeMap<>();
        for (Bar bar : saved) merged.put(bar.at, bar);
        for (Bar bar : added) merged.put(bar.at, bar);
        for (Bar bar : live) merged.put(bar.at, bar);
        int limit = market.crypto() ? 3_000 : 900;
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
        for (InstrumentState instrument : instruments.values()) {
            markets.put(instrument.market.name(), rows(instrument.trainingBars()));
        }
        return new JSONObject().put("format", FORMAT).put("version", 1).put("markets", markets).toString();
    }

    static EnumMap<Market, List<Bar>> parse(String content, long now) throws JSONException {
        JSONObject file = new JSONObject(content);
        if (!FORMAT.equals(file.optString("format")) || file.optInt("version") != 1) {
            throw new JSONException("Unsupported training file format");
        }
        JSONObject markets = file.getJSONObject("markets");
        EnumMap<Market, List<Bar>> result = new EnumMap<>(Market.class);
        Iterator<String> symbols = markets.keys();
        int total = 0;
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
                if (!validImportedBar(market, bar, now)) throw new JSONException("Invalid candle for " + symbol);
            }
            result.put(market, bars);
            total += bars.size();
        }
        if (total == 0) throw new JSONException("Training file has no candles");
        return result;
    }

    private static boolean validImportedBar(Market market, Bar bar, long now) {
        if (!bar.valid() || bar.at > now || bar.low > Math.min(bar.open, bar.close)
            || bar.high < Math.max(bar.open, bar.close)) return false;
        if (market.crypto()) return bar.at % Market.HOUR == 0;
        LocalDate session = Sessions.date(bar.at);
        return Sessions.isSession(session) && Sessions.close(session) == bar.at;
    }
}
