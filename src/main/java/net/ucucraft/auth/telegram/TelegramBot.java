package net.ucucraft.auth.telegram;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.logging.Logger;

/**
 * Long-polls the bot on a daemon thread and hands text messages and button presses to a
 * {@link Handler}. Telegram lets only one program read a bot's updates, so this bot must not be
 * shared with UcucraftTickets or anything else.
 */
public final class TelegramBot {
    /** Called on the polling thread: hand the work to the main thread. */
    public interface Handler {
        void text(long chat, String from, String text);

        void button(long chat, long from, long message, String callbackId, String data);
    }

    private static final int POLL_SECONDS = 25;
    private final TelegramApi api;
    private final Handler handler;
    private final Logger logger;
    private volatile boolean running;
    private volatile String username;
    private volatile long lastPoll;
    private Thread thread;

    public TelegramBot(TelegramApi api, Handler handler, Logger logger) {
        this.api = api;
        this.handler = handler;
        this.logger = logger;
    }

    public TelegramApi api() {
        return api;
    }

    /** The bot's @username without the @, once Telegram has answered. */
    public String username() {
        return username;
    }

    /** Whether the bot answered recently enough to count on it for approvals. */
    public boolean online() {
        return running && username != null && System.currentTimeMillis() - lastPoll < (POLL_SECONDS + 35) * 1000L;
    }

    public void start() {
        running = true;
        thread = new Thread(this::loop, "UcucraftAuth-Telegram");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void loop() {
        long offset = 0;
        int failures = 0;
        while (running) {
            try {
                if (username == null) {
                    username = api.username();
                    logger.info("Telegram bot @" + username + " is connected.");
                }
                var updates = api.updates(offset, POLL_SECONDS);
                lastPoll = System.currentTimeMillis();
                failures = 0;
                for (JsonElement e : updates) {
                    JsonObject update = e.getAsJsonObject();
                    offset = Math.max(offset, update.get("update_id").getAsLong() + 1);
                    try {
                        dispatch(update);
                    } catch (RuntimeException ex) {
                        logger.warning("Skipped a Telegram update: " + ex);
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (!running) return;
                failures++;
                if (e instanceof TelegramApi.ApiException api && api.code == 409)
                    logger.warning("Another program is reading updates of this Telegram bot. Give UcucraftAuth a bot of its own.");
                else if (e instanceof TelegramApi.ApiException api && api.code == 401)
                    logger.warning("Telegram refused the bot token. Check telegram.bot-token.");
                else if (failures == 1 || failures % 20 == 0)
                    logger.warning("Telegram polling failed (" + failures + "): " + e.getMessage());
                try {
                    Thread.sleep(Math.min(60_000, 2_000L * failures));
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    private void dispatch(JsonObject update) {
        if (update.has("callback_query")) {
            JsonObject q = update.getAsJsonObject("callback_query");
            if (!q.has("message") || !q.has("data")) return;
            JsonObject m = q.getAsJsonObject("message");
            handler.button(m.getAsJsonObject("chat").get("id").getAsLong(), q.getAsJsonObject("from").get("id").getAsLong(),
                m.get("message_id").getAsLong(), q.get("id").getAsString(), q.get("data").getAsString());
        } else if (update.has("message")) {
            JsonObject m = update.getAsJsonObject("message");
            if (!m.has("text")) return;
            JsonObject chat = m.getAsJsonObject("chat");
            // Links and approvals happen in the private chat with the bot only.
            if (!"private".equals(chat.has("type") ? chat.get("type").getAsString() : "")) return;
            handler.text(chat.get("id").getAsLong(), name(m), m.get("text").getAsString());
        }
    }

    private static String name(JsonObject message) {
        if (!message.has("from")) return "";
        JsonObject from = message.getAsJsonObject("from");
        if (from.has("username")) return "@" + from.get("username").getAsString();
        return from.has("first_name") ? from.get("first_name").getAsString() : "";
    }
}
