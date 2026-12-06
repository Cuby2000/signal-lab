package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Readings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class MarketFeeds {
    private static final String COINBASE = "https://api.exchange.coinbase.com/products/";
    private static final String NASDAQ = "https://api.nasdaq.com/api/quote/";
    private static long nextCoinbaseRequest;
    private static final String BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final DateTimeFormatter HISTORY_DATE = DateTimeFormatter.ofPattern("MM/dd/uuuu", Locale.US);
    private static final DateTimeFormatter QUOTE_DATE = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.US);
    private static final DateTimeFormatter QUOTE_TIME = DateTimeFormatter.ofPattern("MMM d, uuuu h:mm a", Locale.US);
    private final ConcurrentHashMap<Market, JSONObject> secondaryQuotes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Market, Long> secondaryAttempts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Market, Long> archiveChecks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Market, Long> minuteBackfills = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Market, Long> dailyBackfills = new ConcurrentHashMap<>();

    Readings collect(Market market, List<Bar> cached, List<Bar> daily, int savedCount, long now, boolean deep) {
        Readings inputs = new Readings();
        inputs.obtainedAt = now;
        try {
            inputs.bars = market.crypto() ? cryptoBars(market, cached, now, deep) :
                stockBars(market, cached, deep ? savedCount : market.historyLimit(), now);
            if (inputs.bars.size() < LearningModel.WARMUP + 1) throw new IOException("Insufficient bars");
        } catch (Exception error) {
            inputs.bars = null;
            inputs.issues.add("Price history is temporarily unavailable.");
        }
        try {
            List<Bar> bars = inputs.bars == null ? cached : inputs.bars;
            inputs.quote = latestQuote(market, bars);
        } catch (Exception error) {
            inputs.issues.add("Quote feed is temporarily unavailable.");
        }
        if (market.crypto()) {
            try {
                inputs.daily = dailyCandles(market, daily, now, deep);
            } catch (Exception ignored) {
                // Minute and hourly feeds are usable without the daily archive.
            }
        } else {
            try {
                inputs.intraday = stockChart(market, now);
            } catch (Exception error) {
                inputs.issues.add("Intraday chart is temporarily unavailable.");
            }
            List<Bar> observed = inputs.bars == null ? cached : inputs.bars;
            if (deep && observed.size() >= 30 && savedCount < market.historyLimit() &&
                now - archiveChecks.getOrDefault(market, 0L) >= 12 * Market.HOUR) {
                archiveChecks.put(market, now);
                try {
                    inputs.archive = StockArchive.fetch(market, observed, now);
                } catch (Exception ignored) {
                    // The supplemental archive is independent of the quote and outcome feeds.
                }
            }
        }
        return inputs;
    }

    JSONObject latestQuote(Market market, List<Bar> bars) throws Exception {
        return market.crypto() ? cryptoQuote(market, bars) : stockQuote(market);
    }

    List<Bar> minuteCandles(Market market, List<Bar> cached, long now, boolean deep) throws Exception {
        long end = now / 15_000 * 15_000;
        TreeMap<Long, Bar> additions = new TreeMap<>();
        boolean initial = cached.isEmpty();
        addCrypto(additions, market, end, now, Market.MINUTE, initial ? 285 : 65);
        if (!initial && !additions.isEmpty() && now - minuteBackfills.getOrDefault(market, 0L) >= 3 * Market.MINUTE) {
            long oldest = cached.get(0).at;
            long latest = cached.get(cached.size() - 1).at;
            long firstFetched = additions.firstKey();
            boolean fillGap = firstFetched > latest + Market.MINUTE;
            if (fillGap || (deep && cached.size() < Market.MINUTE_HISTORY - 120)) {
                minuteBackfills.put(market, now);
                long pageEnd = (fillGap ? firstFetched : oldest) - Market.MINUTE;
                try {
                    addCrypto(additions, market, pageEnd, now, Market.MINUTE, 295);
                    if (cached.size() < 600 && !fillGap) {
                        addCrypto(additions, market, additions.firstKey() - Market.MINUTE, now, Market.MINUTE, 295);
                    }
                } catch (Exception ignored) {
                    // The newest completed minutes are useful while older data is unavailable.
                }
            }
        }
        if (additions.isEmpty()) throw new IOException("No completed minute candles");
        return new ArrayList<>(additions.values());
    }

    private List<Bar> dailyCandles(Market market, List<Bar> cached, long now, boolean deep) throws Exception {
        long close = now / Market.DAY * Market.DAY;
        TreeMap<Long, Bar> additions = new TreeMap<>();
        boolean initial = cached.isEmpty();
        if (initial || cached.get(cached.size() - 1).at < close) {
            addCrypto(additions, market, close, now, Market.DAY, initial ? 295 : 18);
        }
        if (deep && cached.size() < Market.DAILY_HISTORY && now - dailyBackfills.getOrDefault(market, 0L) >= 12 * Market.MINUTE) {
            dailyBackfills.put(market, now);
            long earlier = initial ? additions.firstKey() : cached.get(0).at;
            for (int i = 0; i < (initial ? 2 : 1); i++) {
                try {
                    addCrypto(additions, market, earlier - Market.DAY, now, Market.DAY, 295);
                    long oldest = additions.firstKey();
                    if (oldest >= earlier) break;
                    earlier = oldest;
                } catch (Exception ignored) {
                    break;
                }
            }
        }
        return additions.isEmpty() ? null : new ArrayList<>(additions.values());
    }

    private static List<Bar> cryptoBars(Market market, List<Bar> cached, long now, boolean deep) throws Exception {
        long end = (now / Market.HOUR + 1) * Market.HOUR;
        TreeMap<Long, Bar> result = new TreeMap<>();
        for (Bar bar : cached) result.put(bar.at, bar);
        addCrypto(result, market, end, now);
        int pages = deep ? 2 : 0;
        long later = 0;
        long gapEnd = 0;
        for (long time : result.descendingKeySet()) {
            if (later != 0 && later - time > Market.HOUR) {
                gapEnd = later - Market.HOUR;
                break;
            }
            later = time;
        }
        if (gapEnd > 0 && pages > 0) {
            try {
                addCrypto(result, market, gapEnd, now);
                pages--;
            } catch (Exception ignored) {
                // A missing page can be retried at the next regular refresh.
            }
        }
        for (int page = 0; result.size() < market.historyLimit() - 12 && page < pages; page++) {
            long earlier = result.firstKey() - Market.HOUR;
            try {
                addCrypto(result, market, earlier, now);
            } catch (Exception error) {
                break;
            }
        }
        while (result.size() > market.historyLimit()) result.pollFirstEntry();
        return new ArrayList<>(result.values());
    }

    private static void addCrypto(TreeMap<Long, Bar> result, Market market, long end, long now)
        throws Exception {
        addCrypto(result, market, end, now, Market.HOUR, 295);
    }

    private static void addCrypto(TreeMap<Long, Bar> result, Market market, long end, long now, long interval, int count)
        throws Exception {
        String range = "&start=" + Instant.ofEpochMilli(end - count * interval)
            + "&end=" + Instant.ofEpochMilli(end);
        JSONArray rows = new JSONArray(request(COINBASE + market.providerId + "/candles?granularity=" + interval / 1000 + range));
        if (rows.length() == 0) throw new IOException("Empty candles");
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            Bar bar = new Bar(row.getLong(0) * 1000 + interval, row.getDouble(3), row.getDouble(2),
                row.getDouble(1), row.getDouble(4), row.getDouble(5));
            if (bar.at <= now && bar.at % interval == 0 && bar.valid() &&
                bar.open >= bar.low && bar.open <= bar.high && bar.close >= bar.low && bar.close <= bar.high) result.put(bar.at, bar);
        }
    }

    private JSONObject cryptoQuote(Market market, List<Bar> bars) throws Exception {
        JSONObject ticker = new JSONObject(request(COINBASE + market.providerId + "/ticker"));
        double price = cleanNumber(ticker.getString("price"));
        long time = Instant.parse(ticker.getString("time")).toEpochMilli();
        if (!Double.isFinite(price) || price <= 0 || time > System.currentTimeMillis() + 60_000) throw new IOException("Unusable ticker");
        double base = 0;
        for (int i = bars.size() - 1; i >= 0; i--) {
            Bar bar = bars.get(i);
            if (bar.at <= time - Market.DAY) {
                base = bar.close;
                break;
            }
        }
        JSONObject primary = quote(price, base > 0 ? (price / base - 1) * 100 : null, time, true,
            true, "", market.source);
        long now = System.currentTimeMillis();
        double bid = ticker.optDouble("bid", Double.NaN), ask = ticker.optDouble("ask", Double.NaN);
        double mid = validBook(bid, ask) ? bid + (ask - bid) / 2 : Double.NaN;
        if (Double.isFinite(mid)) primary.put("spreadBps", 10_000 * (ask - bid) / mid);
        double volume = ticker.optDouble("volume", Double.NaN);
        if (Double.isFinite(volume) && volume >= 0) primary.put("volume24h", volume);
        JSONObject secondary = secondaryQuote(market, now);
        now = System.currentTimeMillis();
        if (secondary != null && Double.isFinite(mid)) {
            long captured = secondary.optLong("captured");
            double other = secondary.optDouble("mid", Double.NaN);
            if (now - captured <= 120_000 && captured <= now && other > 0) {
                primary.put("secondarySource", "Kraken").put("secondaryCaptured", captured)
                    .put("secondaryMid", other).put("crossVenueBps", 10_000 * Math.abs(mid - other) / mid);
                if (secondary.has("imbalance")) primary.put("bookImbalance", secondary.getDouble("imbalance"));
            }
        }
        return primary;
    }

    static boolean validBook(double bid, double ask) {
        return Double.isFinite(bid) && Double.isFinite(ask) && bid > 0 && ask >= bid;
    }

    private JSONObject secondaryQuote(Market market, long now) {
        Long last = secondaryAttempts.putIfAbsent(market, now);
        boolean fetch = last == null || now - last >= 120_000 && secondaryAttempts.replace(market, last, now);
        if (fetch) {
            try {
                String pair = (market == Market.BTC ? "XBT" : market.name()) + "USD";
                JSONObject response = new JSONObject(request("https://api.kraken.com/0/public/Ticker?pair=" + pair));
                JSONObject parsed = parseSecondary(response, System.currentTimeMillis());
                secondaryQuotes.put(market, parsed);
            } catch (Exception ignored) {
                // An unavailable secondary source must never replace or invalidate the primary feed.
            }
        }
        return secondaryQuotes.get(market);
    }

    static JSONObject parseSecondary(JSONObject response, long captured) throws JSONException {
        if (response.getJSONArray("error").length() != 0) throw new JSONException("Kraken returned an error");
        JSONObject result = response.getJSONObject("result");
        if (result.length() != 1) throw new JSONException("Unexpected Kraken pair count");
        JSONObject ticker = result.getJSONObject(result.keys().next());
        JSONArray bids = ticker.getJSONArray("b"), asks = ticker.getJSONArray("a");
        double bid = bids.getDouble(0), ask = asks.getDouble(0);
        if (!validBook(bid, ask)) throw new JSONException("Invalid secondary book");
        JSONObject parsed = new JSONObject().put("captured", captured).put("mid", bid + (ask - bid) / 2);
        double buy = bids.optDouble(2, Double.NaN), sell = asks.optDouble(2, Double.NaN);
        if (Double.isFinite(buy) && Double.isFinite(sell) && buy >= 0 && sell >= 0 &&
                Double.isFinite(buy + sell) && buy + sell > 0) parsed.put("imbalance", (buy - sell) / (buy + sell));
        return parsed;
    }

    private static List<Bar> stockBars(Market market, List<Bar> cached, int savedCount, long now) throws Exception {
        LocalDate end = Sessions.date(now);
        TreeMap<Long, Bar> bars = new TreeMap<>();
        for (Bar bar : cached) bars.put(bar.at, bar);
        addStock(bars, market, end, now);
        if (!bars.isEmpty() && savedCount < market.historyLimit() - 8) {
            try {
                addStock(bars, market, Sessions.date(bars.firstKey()).minusDays(1), now);
            } catch (Exception ignored) {
                // The latest sessions remain usable while an archive page is unavailable.
            }
        }
        while (bars.size() > market.historyLimit()) bars.pollFirstEntry();
        return new ArrayList<>(bars.values());
    }

    private static void addStock(TreeMap<Long, Bar> bars, Market market, LocalDate end, long now) throws Exception {
        JSONObject json = nasdaq(market, "historical", "&fromdate=" + end.minusMonths(10)
            + "&todate=" + end + "&limit=240");
        JSONArray rows = json.getJSONObject("tradesTable").getJSONArray("rows");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            LocalDate date = LocalDate.parse(row.getString("date"), HISTORY_DATE);
            long time = Sessions.close(date);
            if (!Sessions.isSession(date) || time + Sessions.PUBLICATION_GRACE > now) continue;
            double volume = cleanNumber(row.optString("volume"));
            Bar bar = new Bar(time, cleanNumber(row.getString("open")), cleanNumber(row.getString("high")),
                cleanNumber(row.getString("low")), cleanNumber(row.getString("close")),
                Double.isFinite(volume) ? Math.max(0, volume) : 0);
            if (bar.valid()) bars.put(time, bar);
        }
    }

    private static JSONObject stockQuote(Market market) throws Exception {
        JSONObject data = nasdaq(market, "info", "");
        JSONObject current = data.getJSONObject("primaryData");
        String status = data.optString("marketStatus", "Unknown");
        boolean open = status.equalsIgnoreCase("Open") || status.equalsIgnoreCase("Market Open");
        String providerTime = current.optString("lastTradeTimestamp");
        double price = cleanNumber(current.optString("lastSalePrice"));
        if (!Double.isFinite(price) || price <= 0) throw new IOException("Unusable quote");
        double percentage = cleanNumber(current.optString("percentageChange"));
        return quote(price, Double.isFinite(percentage) ? percentage : null,
            stockTime(providerTime), open, current.optBoolean("isRealTime"), providerTime, market.source);
    }

    private static long stockTime(String label) {
        String value = label.replaceAll("(?i)\\s+(ET|EDT|EST)$", "").trim().replaceAll("\\s+", " ");
        try {
            return LocalDateTime.parse(value, QUOTE_TIME).atZone(Sessions.NEW_YORK).toInstant().toEpochMilli();
        } catch (RuntimeException invalidTime) {
            try {
                return Sessions.close(LocalDate.parse(value, QUOTE_DATE));
            } catch (RuntimeException invalidDate) {
                return 0;
            }
        }
    }

    static JSONArray stockChart(Market market, long now) throws Exception {
        JSONArray values = nasdaq(market, "chart", "").getJSONArray("chart");
        JSONArray points = new JSONArray();
        long latest = values.length() == 0 ? 0 : values.getJSONObject(values.length() - 1).optLong("x");
        LocalDate session = Sessions.date(latest);
        long start = session.atTime(9, 30).atZone(Sessions.NEW_YORK).toInstant().toEpochMilli();
        long end = Math.min(now, Sessions.close(session));
        for (int i = 0; i < values.length(); i++) {
            JSONObject row = values.getJSONObject(i);
            long time = row.optLong("x");
            double price = row.optDouble("y");
            if (time < start || time > end || price <= 0 || !Double.isFinite(price)) continue;
            if (points.length() > 0 && time - points.getJSONArray(points.length() - 1).getLong(0) < 5 * 60_000L) {
                continue;
            }
            points.put(new JSONArray().put(time).put(price));
        }
        return points;
    }

    private static JSONObject nasdaq(Market market, String operation, String query) throws Exception {
        return new JSONObject(request(NASDAQ + market + "/" + operation + "?assetclass="
            + market.providerId + query)).getJSONObject("data");
    }

    static JSONObject quote(double price, Double change, long time, boolean open, boolean realTime,
                            String asOf, String source) throws JSONException {
        return new JSONObject().put("price", price).put("change", change != null ? change : JSONObject.NULL)
            .put("time", time).put("open", open).put("realTime", realTime)
            .put("asOf", asOf).put("source", source);
    }

    private static double cleanNumber(String text) {
        try {
            return Double.parseDouble(text.replaceAll("[,$%\\s]", ""));
        } catch (NumberFormatException error) {
            return Double.NaN;
        }
    }

    static String request(String url) throws IOException {
        if (url.startsWith(COINBASE)) waitForCoinbaseSlot();
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(7500);
        connection.setReadTimeout(8500);
        connection.setRequestProperty("User-Agent", BROWSER);
        connection.setRequestProperty("Accept", "*/*");
        if (url.startsWith(NASDAQ)) {
            connection.setRequestProperty("Origin", "https://www.nasdaq.com");
            connection.setRequestProperty("Referer", "https://www.nasdaq.com/");
        }
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("Feed returned HTTP " + status);
            try (InputStream stream = connection.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = stream.read(buffer)) > 0) {
                    if (output.size() + read > 2_000_000) throw new IOException("Feed response too large");
                    output.write(buffer, 0, read);
                }
                return output.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static void waitForCoinbaseSlot() throws IOException {
        long wait;
        synchronized (MarketFeeds.class) {
            long now = System.nanoTime();
            wait = Math.max(0, nextCoinbaseRequest - now);
            nextCoinbaseRequest = now + wait + TimeUnit.MILLISECONDS.toNanos(230);
        }
        try {
            TimeUnit.NANOSECONDS.sleep(wait);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Market request interrupted", interrupted);
        }
    }
}
