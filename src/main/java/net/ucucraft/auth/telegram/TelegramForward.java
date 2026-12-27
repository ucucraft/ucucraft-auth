package net.ucucraft.auth.telegram;

import com.google.gson.JsonObject;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * Passes the bot's updates that aren't about logins on to another program, so UcucraftTickets on the
 * game server can share the login bot: Telegram lets only one program read a bot's updates. Each
 * update is POSTed as JSON with the shared secret in {@code X-Relay-Secret}, one at a time and in
 * order, on a thread of its own so a slow game server never holds up logins. An update that can't be
 * delivered goes to the fallback.
 */
public final class TelegramForward implements TelegramRelay {
    private static final int QUEUE_LIMIT = 200;

    private final URI url;
    private final String secret;
    private final Logger logger;
    private final Consumer<JsonObject> fallback;
    private final HttpClient http;
    private final ThreadPoolExecutor thread;
    private volatile boolean failing;

    /**
     * @param certificateSha256 the SHA-256 fingerprint of the receiver's certificate, for a self-signed
     *     one; empty to check certificates the usual way
     */
    public TelegramForward(String url, String secret, String certificateSha256, Logger logger, Consumer<JsonObject> fallback) {
        this.url = URI.create(url.strip());
        this.secret = secret;
        this.logger = logger;
        this.fallback = fallback;
        var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5));
        String pin = certificateSha256 == null ? "" : certificateSha256.replace(":", "").strip().toLowerCase(Locale.ROOT);
        if (!pin.isEmpty()) builder.sslContext(pinned(pin));
        http = builder.build();
        thread = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "UcucraftAuth-TelegramForward");
            t.setDaemon(true);
            return t;
        });
    }

    /** Queues the update; never blocks. */
    @Override
    public void forward(JsonObject update) {
        if (thread.getQueue().size() >= QUEUE_LIMIT) {
            fallback.accept(update);
            return;
        }
        thread.execute(() -> send(update));
    }

    @Override
    public void stop() {
        thread.shutdownNow();
    }

    private void send(JsonObject update) {
        try {
            var request = HttpRequest.newBuilder(url)
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Relay-Secret", secret)
                .POST(HttpRequest.BodyPublishers.ofString(update.toString()))
                .build();
            int code = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (code / 100 != 2) throw new IllegalStateException("HTTP " + code);
            if (failing) logger.info("Telegram updates reach " + url + " again.");
            failing = false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!failing) logger.warning("Could not pass a Telegram update on to " + url + ": " + e.getMessage());
            failing = true;
            fallback.accept(update);
        }
    }

    /** Trusts exactly the certificate with this fingerprint, whatever signed it. */
    private static SSLContext pinned(String sha256) {
        var trust = new X509ExtendedTrustManager() {
            private void check(X509Certificate[] chain) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("No certificate");
                try {
                    String got = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()));
                    if (!got.equals(sha256)) throw new CertificateException("Certificate fingerprint " + got + " is not the pinned one");
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new CertificateException(e);
                }
            }

            @Override public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException { check(chain); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth, Socket s) throws CertificateException { check(chain); }
            @Override public void checkServerTrusted(X509Certificate[] chain, String auth, SSLEngine e) throws CertificateException { check(chain); }
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException { throw new CertificateException("Server only"); }
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth, Socket s) throws CertificateException { throw new CertificateException("Server only"); }
            @Override public void checkClientTrusted(X509Certificate[] chain, String auth, SSLEngine e) throws CertificateException { throw new CertificateException("Server only"); }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new javax.net.ssl.TrustManager[] {trust}, null);
            return ctx;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
