package com.signallab.core;

import com.signallab.core.Market.Bar;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class StockArchive {
    private static final String YAHOO = "https://query1.finance.yahoo.com/v8/finance/chart/";

    private StockArchive() {}

    static List<Bar> fetch(Market market, List<Bar> observed, long now) throws Exception {
        String response = MarketFeeds.request(YAHOO + market.name() + "?range=10y&interval=1d");
        return align(parse(market, response, now), observed);
    }

    static TreeMap<Long, Bar> parse(Market market, String response, long now) throws JSONException {
        JSONObject chart = new JSONObject(response).getJSONObject("chart").getJSONArray("result").getJSONObject(0);
        JSONObject meta = chart.getJSONObject("meta");
        if (!market.name().equals(meta.optString("symbol")) || !"USD".equals(meta.optString("currency"))) {
            throw new JSONException("Unexpected archive market");
        }
        JSONArray times = chart.getJSONArray("timestamp");
        JSONObject quote = chart.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0);
        JSONArray opens = quote.getJSONArray("open");
        JSONArray highs = quote.getJSONArray("high");
        JSONArray lows = quote.getJSONArray("low");
        JSONArray closes = quote.getJSONArray("close");
        JSONArray volumes = quote.getJSONArray("volume");
        TreeMap<Long, Bar> archive = new TreeMap<>();
        for (int i = 0; i < times.length(); i++) {
            LocalDate date = Sessions.date(times.getLong(i) * 1000);
            if (!Sessions.isSession(date)) continue;
            long at = Sessions.close(date);
            if (at + Sessions.PUBLICATION_GRACE > now) continue;
            Bar bar = new Bar(at, opens.optDouble(i), highs.optDouble(i), lows.optDouble(i),
                closes.optDouble(i), volumes.optDouble(i));
            if (bar.valid() && bar.low <= Math.min(bar.open, bar.close) && bar.high >= Math.max(bar.open, bar.close)) {
                archive.put(at, bar);
            }
        }
        while (archive.size() > market.historyLimit()) archive.pollFirstEntry();
        return archive;
    }

    static List<Bar> align(TreeMap<Long, Bar> supplemental, List<Bar> observed) throws IOException {
        int matches = 0, crossChecks = 0;
        for (int i = Math.max(0, observed.size() - 45); i < observed.size(); i++) {
            Bar primary = observed.get(i);
            Bar olderFeed = supplemental.get(primary.at);
            if (olderFeed == null) continue;
            crossChecks++;
            if (Math.abs(olderFeed.close / primary.close - 1) <= 0.007) matches++;
        }
        if (matches < 12 || matches * 5 < crossChecks * 4) {
            throw new IOException("Historical sources did not agree on recent closes");
        }
        return new ArrayList<>(supplemental.headMap(observed.get(0).at).values());
    }
}
