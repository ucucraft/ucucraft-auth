package net.ucucraft.auth.telegram;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Keeps the bot's updates that aren't about logins until UcucraftTickets on a game server picks them
 * up, by plain HTTP on the proxy's own port ({@code /relay/telegram}). The game server needs no open
 * port: it asks every two seconds with the last update it has, which also drops those from here.
 * While nobody has asked for {@link #PRESENT_MILLIS}, updates go to the fallback (the "tickets are
 * unavailable" answer) instead. The same secret serves {@code /relay/links}, the Telegram links of
 * the accounts, for UcucraftAuth on the game server.
 */
public final class TelegramPickup implements TelegramRelay {
    static final long PRESENT_MILLIS = 20_000, KEEP_MILLIS = 3_600_000;
    static final int LIMIT = 500, BATCH = 100;

    private record Entry(long id, long at, JsonObject update) {}

    private final String secret;
    private final Logger logger;
    private final Consumer<JsonObject> fallback;
    private final LongSupplier clock;
    private final ArrayDeque<Entry> queue = new ArrayDeque<>();
    private long lastPickup;

    public TelegramPickup(String secret, Logger logger, Consumer<JsonObject> fallback) {
        this(secret, logger, fallback, System::currentTimeMillis);
    }

    TelegramPickup(String secret, Logger logger, Consumer<JsonObject> fallback, LongSupplier clock) {
        this.secret = secret;
        this.logger = logger;
        this.fallback = fallback;
        this.clock = clock;
    }

    @Override
    public void forward(JsonObject update) {
        boolean queued = false;
        synchronized (this) {
            long now = clock.getAsLong();
            if (now - lastPickup <= PRESENT_MILLIS) {
                queue.removeIf(e -> now - e.at() > KEEP_MILLIS);
                if (queue.size() < LIMIT) {
                    queue.add(new Entry(update.get("update_id").getAsLong(), now, update));
                    queued = true;
                }
            }
        }
        if (!queued) fallback.accept(update);
    }

    /** The answer to {@code /relay/telegram?<query>}: the updates after the one named, sealed. */
    public RelaySeal.Reply serve(String query) {
        long now = clock.getAsLong();
        RelaySeal.Request r = RelaySeal.verify(secret, query, now / 1000);
        if (r == null) return RelaySeal.Reply.text(403, "Forbidden");
        var out = new JsonArray();
        boolean back;
        synchronized (this) {
            back = now - lastPickup > PRESENT_MILLIS;
            lastPickup = now;
            queue.removeIf(e -> e.id() <= r.after() || now - e.at() > KEEP_MILLIS);
            for (Entry e : queue) {
                if (out.size() >= BATCH) break;
                out.add(e.update());
            }
        }
        if (back) logger.info("UcucraftTickets picks up the bot's updates again.");
        return new RelaySeal.Reply(200, "OK", RelaySeal.seal(secret, out.toString().getBytes(StandardCharsets.UTF_8), r.signed()));
    }

    /** The answer to {@code /relay/links?<query>}: what json gives, sealed. */
    public RelaySeal.Reply links(String query, Supplier<String> json) {
        RelaySeal.Request r = RelaySeal.verify(secret, query, clock.getAsLong() / 1000);
        if (r == null) return RelaySeal.Reply.text(403, "Forbidden");
        return new RelaySeal.Reply(200, "OK", RelaySeal.seal(secret, json.get().getBytes(StandardCharsets.UTF_8), r.signed()));
    }

    @Override
    public void stop() {}
}
