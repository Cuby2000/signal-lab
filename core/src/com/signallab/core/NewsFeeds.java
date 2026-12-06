package com.signallab.core;

import com.signallab.core.Market.Headline;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class NewsFeeds {
    private static final String GOOGLE = "https://news.google.com/rss/search?q=";
    private static final String FED = "https://www.federalreserve.gov/feeds/press_monetary.xml";
    private static final String SEC = "https://www.sec.gov/news/pressreleases.rss";
    private static final String APPLE = "https://www.apple.com/newsroom/rss-feed.rss";
    private static final String NVIDIA = "https://nvidianews.nvidia.com/releases.xml";
    private static final String[][] OFFICIAL = {
        {FED, "Federal Reserve"}, {SEC, "SEC"},
        {"https://www.bls.gov/feed/empsit.rss", "Bureau of Labor Statistics"},
        {"https://www.bls.gov/feed/cpi.rss", "Bureau of Labor Statistics"},
        {"https://www.bea.gov/rss/rss.xml", "Bureau of Economic Analysis"},
        {"https://www.ecb.europa.eu/rss/press.xml", "European Central Bank"},
        {"https://www.bis.org/doclist/all_pressrels.rss", "Bank for International Settlements"}
    };
    private static final List<String> PUBLISHERS = Arrays.asList("reuters.com", "apnews.com", "bloomberg.com",
        "ft.com", "wsj.com", "cnbc.com", "barrons.com", "marketwatch.com", "finance.yahoo.com", "cnn.com",
        "bbc.com", "bbc.co.uk", "coindesk.com", "blockworks.co", "theblock.co", "morningstar.com",
        "investors.com", "fortune.com", "axios.com", "nikkei.com", "techcrunch.com");
    private static final Pattern OPINION = Pattern.compile(
        "\\b(predict(?:s|ion|ions|ed)?|forecast(?:s|ing)?|overvalued|undervalued|"
        + "(?:will|could) (?:rally|reach|hit|surge|crash)|price target|target price|technical analysis|buy or sell)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern ISSUER_EVENT = Pattern.compile(
        "\\b(earnings|quarterly|financial results|revenue|dividend|acquisition|agreement|investor|sec filing)\\b",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern POSITIVE = Pattern.compile(
        "\\b(beats? (?:estimates|expectations)|raises? guidance|gains?|growth|approve[ds]?|approval|"
        + "rall(?:y|ies)|surges?|record high|inflows?|rebounds?|expansion|adoption|rises?)\\b");
    private static final Pattern NEGATIVE = Pattern.compile(
        "\\b(misses? (?:estimates|expectations)|cuts? guidance|loss(?:es)?|slumps?|drops?|falls?|declines?|"
        + "outflows?|lawsuits?|hacks?|breach|liquidations?|sell.off|bans?|investigations?|rejects?)\\b");
    private static final Pattern NEGATION = Pattern.compile("\\b(no|not|without|never|fails to)\\b[^.!?]{0,18}$");
    private static final Pattern BEA_RELEASE = keywords("gross domestic product|gdp|personal income and outlays|pce|international trade");
    private static final Pattern LOCAL_RELEASE = keywords("county|counties|metro area|by state|by industry|by state and industry");
    private static final Pattern ECB_RELEASE = keywords("monetary policy decisions?|key interest rates?|digital euro");
    private static final Map<Market, Pattern> KEYWORDS = new EnumMap<>(Market.class);

    static {
        KEYWORDS.put(Market.BTC, keywords("bitcoin|btc|crypto(?:assets?|currenc(?:y|ies))?"));
        KEYWORDS.put(Market.ETH, keywords("ethereum|ether|eth|crypto(?:assets?|currenc(?:y|ies))?"));
        KEYWORDS.put(Market.SOL, keywords("solana|sol|crypto(?:assets?|currenc(?:y|ies))?"));
        KEYWORDS.put(Market.AAPL, keywords("apple|aapl|iphone"));
        KEYWORDS.put(Market.NVDA, keywords("nvidia|nvda"));
        KEYWORDS.put(Market.SPY, keywords("s&p 500|s and p 500|spdr|spy|wall street|u\\.s\\. stocks|us stocks"));
        KEYWORDS.put(Market.XRP, keywords("ripple|xrp"));
        KEYWORDS.put(Market.DOGE, keywords("dogecoin|doge"));
        KEYWORDS.put(Market.ADA, keywords("cardano"));
        KEYWORDS.put(Market.LINK, keywords("chainlink"));
        KEYWORDS.put(Market.AVAX, keywords("avalanche|avax"));
        KEYWORDS.put(Market.LTC, keywords("litecoin"));
        KEYWORDS.put(Market.BCH, keywords("bitcoin cash|bch"));
        KEYWORDS.put(Market.MSFT, keywords("microsoft|msft"));
        KEYWORDS.put(Market.GOOGL, keywords("alphabet|google|googl"));
        KEYWORDS.put(Market.AMZN, keywords("amazon|amzn"));
        KEYWORDS.put(Market.META, keywords("meta platforms|facebook|instagram|whatsapp|meta stock"));
        KEYWORDS.put(Market.TSLA, keywords("tesla|tsla"));
        KEYWORDS.put(Market.AMD, keywords("amd|advanced micro devices"));
        KEYWORDS.put(Market.QQQ, keywords("nasdaq.100|nasdaq 100|qqq|invesco"));
    }

    private long officialsChecked;
    private List<Headline> officials = new ArrayList<>();

    synchronized CompletableFuture<List<Headline>> official(long now, Executor workers) {
        if (officialsChecked != 0 && now - officialsChecked < 10 * Market.MINUTE) {
            return CompletableFuture.completedFuture(officials);
        }
        List<CompletableFuture<List<Headline>>> sources = new ArrayList<>();
        for (String[] feed : OFFICIAL) {
            sources.add(CompletableFuture.supplyAsync(() -> fetchOfficial(feed[0], feed[1], now), workers));
        }
        return CompletableFuture.allOf(sources.toArray(new CompletableFuture<?>[0]))
            .thenApply(ignored -> cacheOfficial(sources, now));
    }

    private synchronized List<Headline> cacheOfficial(List<CompletableFuture<List<Headline>>> sources, long now) {
        Map<String, Headline> available = new LinkedHashMap<>();
        for (Headline item : officials) available.put(NewsTimeline.key(item.title), item);
        for (CompletableFuture<List<Headline>> source : sources) {
            for (Headline item : source.join()) available.put(NewsTimeline.key(item.title), item);
        }
        available.values().removeIf(item -> now - item.at > 3 * Market.DAY);
        officials = new ArrayList<>(available.values());
        officialsChecked = now;
        return officials;
    }

    private static List<Headline> fetchOfficial(String url, String source, long now) {
        try {
            return parse(MarketFeeds.request(url), source, now);
        } catch (Exception ignored) {
            return java.util.Collections.emptyList();
        }
    }

    List<Headline> collect(Market market, List<Headline> official, long now) throws Exception {
        String query = URLEncoder.encode(market.newsQuery + " when:3d", "UTF-8");
        List<Headline> items = new ArrayList<>();
        IOException publisherFailure = null;
        try {
            items.addAll(parse(MarketFeeds.request(GOOGLE + query + "&hl=en-US&gl=US&ceid=US%3Aen"), null, now));
        } catch (Exception error) {
            publisherFailure = new IOException("Publisher feed unavailable", error);
        }
        if (market == Market.AAPL || market == Market.NVDA) {
            String url = market == Market.AAPL ? APPLE : NVIDIA;
            String source = market == Market.AAPL ? "Apple Newsroom" : "NVIDIA Newsroom";
            try {
                for (Headline item : parse(MarketFeeds.request(url), source, now)) {
                    if (ISSUER_EVENT.matcher(item.title).find()) items.add(item);
                }
            } catch (Exception ignored) {
                // Publisher headlines are usable without the issuer feed.
            }
        }
        for (Headline item : official) {
            if (macroRelease(item.source, item.title) || relevant(market, item.title)) items.add(item);
        }
        if (items.isEmpty() && publisherFailure != null) throw publisherFailure;
        items.sort(Comparator.comparingLong((Headline item) -> item.at).reversed());
        Map<String, Headline> unique = new LinkedHashMap<>();
        for (Headline item : items) {
            if (macroRelease(item.source, item.title) || item.source.endsWith("Newsroom") || relevant(market, item.title)) {
                unique.putIfAbsent(NewsTimeline.key(item.title), item);
            }
        }
        return new ArrayList<>(unique.values());
    }

    static boolean macroRelease(String source, String title) {
        switch (source) {
            case "Federal Reserve":
            case "Bureau of Labor Statistics": return true;
            case "Bureau of Economic Analysis": return BEA_RELEASE.matcher(title).find() && !LOCAL_RELEASE.matcher(title).find();
            case "European Central Bank": return ECB_RELEASE.matcher(title).find();
            default: return false;
        }
    }

    static boolean primarySource(String source) {
        if (source.equals("Apple Newsroom") || source.equals("NVIDIA Newsroom")) return true;
        for (String[] feed : OFFICIAL) {
            if (feed[1].equals(source)) return true;
        }
        return false;
    }

    private static boolean relevant(Market market, String title) {
        return KEYWORDS.get(market).matcher(title).find();
    }

    private static Pattern keywords(String match) {
        return Pattern.compile("\\b(?:" + match + ")\\b", Pattern.CASE_INSENSITIVE);
    }

    static List<Headline> parse(String xml, String official, long now) throws Exception {
        String lowered = xml.toLowerCase(Locale.ROOT);
        if (lowered.contains("<!doctype") || lowered.contains("<!entity")) throw new IOException("Unexpected XML");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setExpandEntityReferences(false);
        Element root = factory.newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        NodeList entries = root.getElementsByTagName("item");
        boolean atom = entries.getLength() == 0 && "feed".equals(root.getTagName());
        if (atom) entries = root.getElementsByTagName("entry");
        List<Headline> result = new ArrayList<>();
        long observed = System.currentTimeMillis();
        for (int i = 0; i < entries.getLength(); i++) {
            Element item = (Element) entries.item(i);
            Element link = first(item, "link");
            String url = link == null ? "" : (atom ? link.getAttribute("href") : link.getTextContent()).trim();
            if (!permittedLink(url)) continue;
            String source = official;
            if (source == null) {
                Element publisher = first(item, "source");
                if (publisher == null || !crediblePublisher(publisher.getAttribute("url"))) continue;
                source = publisher.getTextContent().trim();
                if (source.isEmpty() || source.length() > 60) continue;
            }
            String title = field(item, "title").replaceAll("\\s+", " ").trim();
            if (official == null && title.endsWith(" - " + source)) {
                title = title.substring(0, title.length() - source.length() - 3);
            }
            if (title.length() < 12 || title.length() > 300 || OPINION.matcher(title).find()) continue;
            String published = atom ? field(item, "published") : field(item, "pubDate");
            if (atom && published.isEmpty()) published = field(item, "updated");
            if (published.isEmpty()) published = field(item, "dc:date");
            long at;
            try {
                at = published.contains("T") && !published.contains(" ") ? Instant.parse(published).toEpochMilli() :
                    ZonedDateTime.parse(published.replaceAll("\\s+", " ").replace(" EST", " -0500").replace(" EDT", " -0400"),
                        DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
            } catch (RuntimeException invalidDate) {
                continue;
            }
            if (at > now || now - at > 3 * Market.DAY) continue;
            result.add(new Headline(title, source, url, at, Math.max(at, observed), sentiment(title)));
        }
        return result;
    }

    private static boolean crediblePublisher(String url) {
        URI uri = parseUri(url);
        if (uri == null || uri.getHost() == null) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        for (String publisher : PUBLISHERS) {
            if (host.equals(publisher) || host.endsWith("." + publisher)) return true;
        }
        return false;
    }

    public static boolean permittedLink(String url) {
        URI uri = parseUri(url);
        if (uri == null || !"https".equals(uri.getScheme()) || uri.getPort() != -1 ||
            uri.getUserInfo() != null || uri.getPath() == null) return false;
        String host = uri.getHost();
        String path = uri.getPath().replaceFirst("^/+", "/");
        return ("news.google.com".equals(host) && path.startsWith("/rss/articles/"))
            || ("www.federalreserve.gov".equals(host) && path.startsWith("/newsevents/"))
            || ("www.sec.gov".equals(host) && (path.startsWith("/newsroom/") || path.startsWith("/news/")))
            || ("www.apple.com".equals(host) && path.startsWith("/newsroom/"))
            || ("nvidianews.nvidia.com".equals(host) && path.startsWith("/news/"))
            || ("www.bls.gov".equals(host) && (path.startsWith("/news.release/") || path.startsWith("/bls/")))
            || ("www.bea.gov".equals(host) && path.startsWith("/news/"))
            || ("www.ecb.europa.eu".equals(host) && path.startsWith("/press/"))
            || ("www.bis.org".equals(host) && (path.startsWith("/media-releases/") || path.startsWith("/press/")));
    }

    private static URI parseUri(String url) {
        try {
            return URI.create(url);
        } catch (IllegalArgumentException invalidUrl) {
            return null;
        }
    }

    private static Element first(Element item, String name) {
        NodeList matches = item.getElementsByTagName(name);
        return matches.getLength() == 0 ? null : (Element) matches.item(0);
    }

    private static String field(Element item, String name) {
        Element element = first(item, name);
        return element == null ? "" : element.getTextContent().trim();
    }

    static double sentiment(String title) {
        String text = title.toLowerCase(Locale.ROOT);
        return Math.tanh(0.7 * (matches(POSITIVE, text) - matches(NEGATIVE, text)));
    }

    private static int matches(Pattern words, String text) {
        java.util.regex.Matcher matcher = words.matcher(text);
        int count = 0;
        while (matcher.find()) {
            String prefix = text.substring(Math.max(0, matcher.start() - 24), matcher.start());
            count += NEGATION.matcher(prefix).find() ? -1 : 1;
        }
        return count;
    }
}
