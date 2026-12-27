package net.ucucraft.auth;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.logging.Logger;
import net.ucucraft.auth.telegram.RelaySeal;

/**
 * Behind a proxy on another machine: fetches the accounts' Telegram links from the proxy's port
 * ({@code /relay/links}) into this plugin's accounts file, which the backend reads for other plugins
 * (UcucraftTickets). Only names, uuids and Telegram ids come over, sealed with the shared secret.
 */
final class LinksPull {
    private final String url, secret;
    private final Path file;
    private final Logger logger;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private String last;
    private boolean failing;

    LinksPull(String url, String secret, Path file, Logger logger) {
        this.url = url;
        this.secret = secret;
        this.file = file;
        this.logger = logger;
    }

    /** Fetches the links and rewrites the file when they changed. Off the main thread. */
    void run() {
        long t = System.currentTimeMillis() / 1000;
        try {
            var request = HttpRequest.newBuilder(URI.create(url + (url.contains("?") ? "&" : "?") + RelaySeal.query(secret, 0, t)))
                .timeout(Duration.ofSeconds(10)).GET().build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int code = response.statusCode();
            if (code != 200) throw new IOException("HTTP " + code + (code == 403 ? " (a different secret, or the clocks differ)" : ""));
            String json = new String(RelaySeal.open(secret, response.body(), RelaySeal.signed(0, t)), StandardCharsets.UTF_8);
            JsonParser.parseString(json).getAsJsonArray();
            if (failing) logger.info("Fetching the Telegram links from " + url + " works again.");
            failing = false;
            if (json.equals(last)) return;
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.createDirectories(file.getParent());
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            last = json;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!failing) logger.warning("Could not fetch the Telegram links from " + url + ": " + e.getMessage());
            failing = true;
        }
    }
}
