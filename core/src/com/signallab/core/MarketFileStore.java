package com.signallab.core;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.json.JSONException;
import org.json.JSONObject;

/** Commits changed market files together by atomically replacing their index. */
public final class MarketFileStore implements ForecastEngine.MarketStore {
    private final Path directory;
    private final Path indexPath;
    private final ForecastEngine.Store legacy;
    private JSONObject index = new JSONObject();

    public MarketFileStore(Path directory, ForecastEngine.Store legacy) {
        this.directory = directory;
        this.indexPath = directory.resolve("index.json");
        this.legacy = legacy;
    }

    @Override public String read() throws IOException {
        return legacy.read();
    }

    @Override public void write(String value) throws IOException {
        legacy.write(value);
    }

    @Override public boolean hasMarkets() throws IOException, JSONException {
        if (!Files.exists(indexPath)) return false;
        index = new JSONObject(new String(Files.readAllBytes(indexPath), StandardCharsets.UTF_8));
        if (index.optInt("version") != 1) throw new IOException("Invalid market checkpoint index");
        return true;
    }

    @Override public String readMarket(Market market) throws IOException {
        String name = index.optString(market.name());
        if (name.isEmpty()) return null;
        if (!name.matches(market.name() + "-[0-9a-f-]{36}\\.state\\.gz")) {
            throw new IOException("Invalid market checkpoint name");
        }
        try (InputStream input = new GZIPInputStream(Files.newInputStream(directory.resolve(name)))) {
            return readText(input, 12 * 1024 * 1024);
        }
    }

    @Override public void writeMarkets(Set<Market> markets, ForecastEngine.MarketEncoder encoder)
            throws IOException, JSONException {
        Files.createDirectories(directory);
        JSONObject replacement = new JSONObject(index.toString());
        String generation = UUID.randomUUID().toString();
        try {
            for (Market market : markets) {
                String filename = market.name() + "-" + generation + ".state.gz";
                saveMarket(directory.resolve(filename), encoder.encode(market));
                replacement.put(market.name(), filename);
            }
            writeIndex(replacement);
        } finally {
            discardUnused();
        }
    }

    private static void saveMarket(Path path, String value) throws IOException {
        try (FileOutputStream target = new FileOutputStream(path.toFile()); GZIPOutputStream output = new GZIPOutputStream(target) {
            { def.setLevel(1); }
        }) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.finish();
            target.getFD().sync();
        }
    }

    private void writeIndex(JSONObject replacement) throws IOException, JSONException {
        replacement.put("version", 1);
        Path temp = Files.createTempFile(directory, "index-", ".tmp");
        try {
            try (FileOutputStream output = new FileOutputStream(temp.toFile())) {
                output.write(replacement.toString().getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            Files.move(temp, indexPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            index = replacement;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void discardUnused() {
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(directory, "*.state.gz")) {
            for (Path path : paths) {
                String filename = path.getFileName().toString();
                int separator = filename.indexOf('-');
                if (separator > 0 && !filename.equals(index.optString(filename.substring(0, separator)))) {
                    Files.deleteIfExists(path);
                }
            }
        } catch (IOException ignored) {
            // The committed index remains authoritative if cleanup needs to be retried.
        }
    }

    static String readText(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read; (read = input.read(buffer)) != -1;) {
            if (text.size() > limit - read) throw new IOException("Saved learning exceeds the size limit");
            text.write(buffer, 0, read);
        }
        return text.toString("UTF-8");
    }
}
