package net.ucucraft.auth.telegram;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Logger;

/** The few Telegram Bot API methods the plugin uses, over the JDK HTTP client. */
public final class TelegramApi {
    /** One inline keyboard button: its label and the callback data sent back when pressed. */
    public record Button(String text, String data) {}

    /** Telegram answered with ok=false. {@link #code} is its error_code (409: another program reads this bot). */
    public static final class ApiException extends IOException {
        public final int code;

        ApiException(int code, String description) {
            super(description);
            this.code = code;
        }
    }

    private final String base;
    private final Logger logger;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** Also ask for my_chat_member updates, which only a program the updates are passed on to uses. */
    private volatile boolean everything;

    public TelegramApi(String apiUrl, String token, Logger logger) {
        String url = apiUrl == null || apiUrl.isBlank() ? "https://api.telegram.org" : apiUrl.strip();
        if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        this.base = url + "/bot" + token + "/";
        this.logger = logger;
    }

    /** Whether to ask Telegram for the update kinds only a forwarded-to program needs. */
    public void receiveEverything(boolean on) {
        everything = on;
    }

    /** The bot's @username, without the @. Blocks. */
    public String username() throws IOException, InterruptedException {
        return call("getMe", new JsonObject(), 15).getAsJsonObject().get("username").getAsString();
    }

    /** Long-polls for messages and button presses. Blocks up to {@code timeoutSeconds}. */
    public JsonArray updates(long offset, int timeoutSeconds) throws IOException, InterruptedException {
        var body = new JsonObject();
        body.addProperty("offset", offset);
        body.addProperty("timeout", timeoutSeconds);
        var allowed = new JsonArray();
        allowed.add("message");
        allowed.add("callback_query");
        if (everything) allowed.add("my_chat_member");
        body.add("allowed_updates", allowed);
        return call("getUpdates", body, timeoutSeconds + 15).getAsJsonArray();
    }

    /** Sends a plain text message, with inline buttons when {@code rows} is not empty. Completes with the message id. */
    public CompletableFuture<Long> send(long chat, String text, List<List<Button>> rows) {
        var body = new JsonObject();
        body.addProperty("chat_id", chat);
        body.addProperty("text", text);
        var preview = new JsonObject();
        preview.addProperty("is_disabled", true);
        body.add("link_preview_options", preview);
        if (rows != null && !rows.isEmpty()) body.add("reply_markup", keyboard(rows));
        return async("sendMessage", body).thenApply(r -> r == null ? null : r.getAsJsonObject().get("message_id").getAsLong());
    }

    public CompletableFuture<Long> send(long chat, String text) {
        return send(chat, text, List.of());
    }

    /** Replaces a message's text and removes its buttons. */
    public void edit(long chat, long message, String text) {
        var body = new JsonObject();
        body.addProperty("chat_id", chat);
        body.addProperty("message_id", message);
        body.addProperty("text", text);
        async("editMessageText", body);
    }

    /** Stops the spinner on a pressed button, with a short notice when {@code text} is not null. */
    public void answer(String callbackId, String text) {
        var body = new JsonObject();
        body.addProperty("callback_query_id", callbackId);
        if (text != null) body.addProperty("text", text);
        async("answerCallbackQuery", body);
    }

    private static JsonObject keyboard(List<List<Button>> rows) {
        var keyboard = new JsonArray();
        for (var row : rows) {
            var line = new JsonArray();
            for (Button b : row) {
                var button = new JsonObject();
                button.addProperty("text", b.text());
                button.addProperty("callback_data", b.data());
                line.add(button);
            }
            keyboard.add(line);
        }
        var markup = new JsonObject();
        markup.add("inline_keyboard", keyboard);
        return markup;
    }

    private CompletableFuture<com.google.gson.JsonElement> async(String method, JsonObject body) {
        return http.sendAsync(request(method, body, 20), HttpResponse.BodyHandlers.ofString())
            .thenApply(r -> {
                try {
                    return result(r.body());
                } catch (ApiException e) {
                    throw new CompletionException(e);
                }
            })
            .exceptionally(e -> {
                Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
                logger.warning("Telegram " + method + " failed: " + (cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage()));
                return null;
            });
    }

    private com.google.gson.JsonElement call(String method, JsonObject body, int timeoutSeconds) throws IOException, InterruptedException {
        return result(http.send(request(method, body, timeoutSeconds), HttpResponse.BodyHandlers.ofString()).body());
    }

    private HttpRequest request(String method, JsonObject body, int timeoutSeconds) {
        return HttpRequest.newBuilder(URI.create(base + method))
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build();
    }

    private static com.google.gson.JsonElement result(String response) throws ApiException {
        JsonObject json;
        try {
            json = JsonParser.parseString(response).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new ApiException(0, "not a Bot API answer");
        }
        if (!json.has("ok") || !json.get("ok").getAsBoolean())
            throw new ApiException(json.has("error_code") ? json.get("error_code").getAsInt() : 0,
                json.has("description") ? json.get("description").getAsString() : "unknown error");
        return json.get("result");
    }
}
