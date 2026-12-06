package com.signallab.core;

import com.signallab.core.Market.Bar;
import com.signallab.core.Market.Headline;
import com.signallab.core.Market.Readings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

final class MarketFeeds {
    private static final String COINBASE = "https://api.exchange.coinbase.com/products/";
    private static final String NASDAQ = "https://api.nasdaq.com/api/quote/";
    private static final String BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final DateTimeFormatter HISTORY_DATE = DateTimeFormatter.ofPattern("MM/dd/uuuu", Locale.US);
    private static final DateTimeFormatter QUOTE_DATE = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.US);
    private static final DateTimeFormatter QUOTE_TIME = DateTimeFormatter.ofPattern("MMM d, uuuu h:mm a", Locale.US);
    private static final Pattern PRICE_OPINION = Pattern.compile(
        "\\b(predict(?:s|ion|ions|ed)?|forecast(?:s|ing)?|will (?:rally|reach|hit|surge|crash)|"
        + "could (?:rally|reach|hit|surge|crash)|price target|target price|technical analysis|buy or sell)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern POSITIVE = Pattern.compile(
        "\\b(gains?|growth|approve[ds]?|approval|beat[s]?|rall(?:y|ies)|surges?|record high|"
        + "inflows?|rebound[s]?|expansion|adoption|rises?|profit[s]? rise|higher revenue)\\b");
    private static final Pattern NEGATIVE = Pattern.compile(
        "\\b(loss(?:es)?|slump[s]?|drops?|falls?|declines?|outflows?|lawsuit[s]?|"
        + "hacks?|breach|liquidations?|misses?|cuts? guidance|sell.off|ban[s]?|investigation[s]?)\\b");
    private static final Pattern NEGATION = Pattern.compile("\\b(no|not|without|never|fails to)\\b[^.!?]{0,18}$");

    Readings collect(Market market, List<Bar> cached, long now) {
        Readings inputs = new Readings();
        inputs.obtainedAt = now;
        try {
            inputs.bars = market.crypto() ? cryptoBars(market, cached, now) : stockBars(market, now);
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
        if (!market.crypto()) {
            try {
                inputs.intraday = stockChart(market, now);
            } catch (Exception error) {
                inputs.issues.add("Intraday chart is temporarily unavailable.");
            }
        }
        try {
            inputs.news = latestNews(market, now);
        } catch (Exception error) {
            inputs.issues.add("Headlines are temporarily unavailable.");
        }
        return inputs;
    }

    JSONObject latestQuote(Market market, List<Bar> bars) throws Exception {
        return market.crypto() ? cryptoQuote(market, bars) : stockQuote(market);
    }

    private static List<Bar> cryptoBars(Market market, List<Bar> cached, long now) throws Exception {
        long end = (now / Market.HOUR + 1) * Market.HOUR;
        TreeMap<Long, Bar> result = new TreeMap<>();
        for (Bar bar : cached) result.put(bar.at, bar);
        addCrypto(result, market, end, now);
        for (int page = 1; result.size() < 760 && page < 3; page++) {
            long earlier = end - page * 295 * Market.HOUR;
            try {
                addCrypto(result, market, earlier, now);
            } catch (Exception error) {
                break;
            }
        }
        while (result.size() > 900) result.pollFirstEntry();
        return new ArrayList<>(result.values());
    }

    private static void addCrypto(TreeMap<Long, Bar> result, Market market, long end, long now)
        throws Exception {
        String range = "&start=" + Instant.ofEpochMilli(end - 295 * Market.HOUR)
            + "&end=" + Instant.ofEpochMilli(end);
        JSONArray rows = new JSONArray(request(COINBASE + market.providerId + "/candles?granularity=3600" + range));
        if (rows.length() == 0) throw new IOException("Empty candles");
        for (int i = 0; i < rows.length(); i++) {
            JSONArray row = rows.getJSONArray(i);
            Bar bar = new Bar(row.getLong(0) * 1000 + Market.HOUR, row.getDouble(3), row.getDouble(2),
                row.getDouble(1), row.getDouble(4), row.getDouble(5));
            if (bar.at <= now && bar.valid()) result.put(bar.at, bar);
        }
    }

    private static JSONObject cryptoQuote(Market market, List<Bar> bars) throws Exception {
        JSONObject ticker = new JSONObject(request(COINBASE + market.providerId + "/ticker"));
        double price = cleanNumber(ticker.getString("price"));
        long time = Instant.parse(ticker.getString("time")).toEpochMilli();
        if (price <= 0) throw new IOException("Unusable ticker");
        double base = 0;
        for (Bar bar : bars) {
            if (bar.at > time - Market.DAY) break;
            base = bar.close;
        }
        return quote(price, base > 0 ? (price / base - 1) * 100 : null, time, true,
            true, "", market.source);
    }

    private static List<Bar> stockBars(Market market, long now) throws Exception {
        LocalDate end = Sessions.date(now);
        JSONObject json = nasdaq(market, "historical", "&fromdate=" + end.minusMonths(10)
            + "&todate=" + end + "&limit=240");
        JSONArray rows = json.getJSONObject("tradesTable").getJSONArray("rows");
        TreeMap<Long, Bar> bars = new TreeMap<>();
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
        return new ArrayList<>(bars.values());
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

    private static List<Headline> latestNews(Market market, long now) throws Exception {
        String query = URLEncoder.encode(market.newsQuery + " when:3d", "UTF-8");
        String feed = request("https://news.google.com/rss/search?q=" + query + "&hl=en-US&gl=US&ceid=US%3Aen");
        String lowered = feed.toLowerCase(Locale.ROOT);
        if (lowered.contains("<!doctype") || lowered.contains("<!entity")) throw new IOException("Unexpected XML");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setExpandEntityReferences(false);
        NodeList items = factory.newDocumentBuilder()
            .parse(new ByteArrayInputStream(feed.getBytes(StandardCharsets.UTF_8))).getElementsByTagName("item");
        List<Headline> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            String title = field(item, "title").replaceAll("\\s+", " ").trim();
            String source = field(item, "source").trim();
            String url = field(item, "link").trim();
            if (source.isEmpty() || !url.startsWith("https://news.google.com/rss/articles/")) continue;
            if (title.endsWith(" - " + source)) title = title.substring(0, title.length() - source.length() - 3);
            if (title.length() < 12 || title.length() > 300 || PRICE_OPINION.matcher(title).find()) continue;
            if (!seen.add(title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""))) continue;
            long published;
            try {
                published = ZonedDateTime.parse(field(item, "pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli();
            } catch (RuntimeException invalidDate) {
                continue;
            }
            if (published > now || now - published > 3 * Market.DAY) continue;
            result.add(new Headline(title, source, url, published, sentiment(title)));
        }
        result.sort(Comparator.comparingLong((Headline n) -> n.at).reversed());
        return new ArrayList<>(result.subList(0, Math.min(12, result.size())));
    }

    private static String field(Element item, String name) {
        NodeList nodes = item.getElementsByTagName(name);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent();
    }

    static double sentiment(String title) {
        String text = title.toLowerCase(Locale.ROOT);
        return Math.tanh(0.7 * (matches(POSITIVE, text) - matches(NEGATIVE, text)));
    }

    private static int matches(Pattern words, String text) {
        java.util.regex.Matcher matcher = words.matcher(text);
        int count = 0;
        while (matcher.find()) {
            String before = text.substring(Math.max(0, matcher.start() - 26), matcher.start());
            count += NEGATION.matcher(before).find() ? -1 : 1;
        }
        return count;
    }

    private static String request(String url) throws IOException {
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
}
