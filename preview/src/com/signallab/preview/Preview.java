package com.signallab.preview;

import com.signallab.core.ForecastEngine;
import com.signallab.core.MarketFileStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONException;

public final class Preview {
    private final ForecastEngine engine;
    private final AtomicBoolean liveOpened = new AtomicBoolean();

    private Preview(Path storage) {
        engine = new ForecastEngine(new MarketFileStore(storage.resolveSibling("market-state"), fileStore(storage)),
            fileStore(storage.resolveSibling("paper-state-v1.json")), fileStore(storage.resolveSibling("forward-test-v1.json")));
    }

    private static ForecastEngine.Store fileStore(Path storage) {
        return new ForecastEngine.Store() {
            @Override public String read() throws IOException {
                if (!Files.isRegularFile(storage)) return null;
                return new String(Files.readAllBytes(storage), StandardCharsets.UTF_8);
            }

            @Override public void write(String value) throws IOException {
                Files.createDirectories(storage.getParent());
                Path temp = Files.createTempFile(storage.getParent(), "write-", ".json");
                try {
                    Files.write(temp, value.getBytes(StandardCharsets.UTF_8));
                    Files.move(temp, storage, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        };
    }

    public static void main(String[] args) throws IOException {
        configureProxy();
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 3000;
        String bindAddress = args.length > 1 ? args[1] : "127.0.0.1";
        Preview app = new Preview(Paths.get(".data", "preview-state-v1.json"));
        HttpServer server = HttpServer.create(new InetSocketAddress(bindAddress, port), 32);
        server.createContext("/", app::respond);
        server.setExecutor(Executors.newFixedThreadPool(6));
        server.start();
        Executors.newSingleThreadScheduledExecutor().scheduleWithFixedDelay(() -> {
            if (app.liveOpened.get()) app.engine.refresh(false);
        }, 30, 30, TimeUnit.MINUTES);
        System.out.println("Signal Lab preview listening on " + bindAddress + ":" + port);
    }

    private static void configureProxy() {
        String proxy = System.getenv("HTTPS_PROXY");
        if (proxy == null || proxy.isEmpty()) return;
        URI uri = URI.create(proxy);
        if (uri.getHost() == null || uri.getPort() < 0) return;
        System.setProperty("https.proxyHost", uri.getHost());
        System.setProperty("https.proxyPort", String.valueOf(uri.getPort()));
    }

    private void respond(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String query = exchange.getRequestURI().getQuery();
            String focus = parameter(query, "focus");
            if (focus == null) focus = "BTC";
            if (method.equals("POST") && (path.equals("/api/train") || path.equals("/api/training-data"))
                && !"application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type"))) {
                send(exchange, 415, "text/plain", "Training requests require JSON.".getBytes(StandardCharsets.UTF_8));
            } else if (path.equals("/api/state") && method.equals("GET")) {
                boolean demo = !"live".equals(parameter(query, "mode"));
                json(exchange, engine.snapshot(demo, focus));
            } else if (path.equals("/api/saved-forecasts") && method.equals("GET")) {
                boolean demo = !"live".equals(parameter(query, "mode"));
                json(exchange, engine.savedForecastOutcomes(demo, parameter(query, "keys")));
            } else if (path.equals("/api/refresh") && method.equals("POST")) {
                liveOpened.set(true);
                engine.refresh(true);
                json(exchange, engine.snapshot(false, focus));
            } else if (path.equals("/api/quotes") && method.equals("POST")) {
                liveOpened.set(true);
                engine.pollQuotes();
                json(exchange, engine.snapshot(false, focus));
            } else if (path.equals("/api/minutes") && method.equals("POST")) {
                String symbol = query != null && query.indexOf('=') < 0 ? query : parameter(query, "market");
                engine.refreshMinutes(symbol);
                json(exchange, engine.snapshot(false, focus));
            } else if (path.equals("/api/news") && method.equals("POST")) {
                liveOpened.set(true);
                engine.refreshNews(true);
                json(exchange, engine.snapshot(false, focus));
            } else if (path.equals("/api/paper") && method.equals("GET")) {
                json(exchange, engine.paperStatus(!"live".equals(parameter(query, "mode"))));
            } else if (path.equals("/api/paper") && method.equals("POST")) {
                String enabled = parameter(query, "enabled");
                if (!"application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")) ||
                    !"1".equals(enabled) && !"0".equals(enabled)) {
                    send(exchange, 400, "text/plain", "Invalid paper account request".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                engine.setPaperEnabled("1".equals(enabled));
                json(exchange, engine.paperStatus(false));
            } else if (path.equals("/api/train") && method.equals("POST")) {
                engine.trainCached(true, "rebuild=1".equals(exchange.getRequestURI().getQuery()));
                json(exchange, engine.trainingProgress());
            } else if (path.equals("/api/training-progress") && method.equals("GET")) {
                json(exchange, engine.trainingProgress());
            } else if (path.equals("/api/training-data") && method.equals("GET")) {
                exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=SignalLab-training.json");
                json(exchange, engine.exportTrainingData());
            } else if (path.equals("/api/training-data") && method.equals("POST")) {
                importTraining(exchange);
            } else if (method.equals("GET") || method.equals("HEAD")) {
                serveAsset(exchange, path);
            } else {
                send(exchange, 405, "text/plain", "Method not allowed".getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception failure) {
            System.err.println("Preview request failed: " + failure.getClass().getSimpleName());
            send(exchange, 500, "application/json", "{\"error\":\"Workspace unavailable\"}".getBytes(StandardCharsets.UTF_8));
        } finally {
            exchange.close();
        }
    }

    private static String parameter(String query, String key) {
        if (query == null) return null;
        String prefix = key + "=";
        for (String value : query.split("&")) {
            if (value.startsWith(prefix)) return value.substring(prefix.length());
        }
        return null;
    }

    private void importTraining(HttpExchange exchange) throws IOException, JSONException {
        try (InputStream stream = exchange.getRequestBody()) {
            byte[] file = stream.readNBytes(ForecastEngine.MAX_TRAINING_FILE_BYTES + 1);
            if (file.length > ForecastEngine.MAX_TRAINING_FILE_BYTES) {
                send(exchange, 413, "text/plain", "The training file exceeds 48 MiB.".getBytes(StandardCharsets.UTF_8));
                return;
            }
            try {
                engine.importTrainingData(new String(file, StandardCharsets.UTF_8));
            } catch (JSONException invalid) {
                send(exchange, 400, "text/plain", "The selected file is not a compatible training dataset."
                    .getBytes(StandardCharsets.UTF_8));
                return;
            }
            json(exchange, engine.snapshot(false));
        }
    }

    private static void json(HttpExchange exchange, String data) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        send(exchange, 200, "application/json; charset=UTF-8", data.getBytes(StandardCharsets.UTF_8));
    }

    private static void serveAsset(HttpExchange exchange, String path) throws IOException {
        Path file;
        String contentType;
        switch (path) {
            case "/":
            case "/index.html": file = Paths.get("web", "index.html"); contentType = "text/html; charset=UTF-8"; break;
            case "/app.js": file = Paths.get("web", "app.js"); contentType = "text/javascript; charset=UTF-8"; break;
            case "/styles.css": file = Paths.get("web", "styles.css"); contentType = "text/css; charset=UTF-8"; break;
            case "/fonts/manrope.woff2":
            case "/fonts/symbols.woff2": file = Paths.get("web" + path); contentType = "font/woff2"; break;
            case "/downloads/SignalLab.apk":
                file = Paths.get("dist", "SignalLab.apk");
                contentType = "application/vnd.android.package-archive";
                exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=SignalLab.apk");
                break;
            default: file = null; contentType = "text/plain";
        }
        if (file == null || !Files.isRegularFile(file)) {
            send(exchange, 404, "text/plain", "Not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        send(exchange, 200, contentType, Files.readAllBytes(file));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, exchange.getRequestMethod().equals("HEAD") ? -1 : bytes.length);
        if (!exchange.getRequestMethod().equals("HEAD")) {
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        }
    }
}
