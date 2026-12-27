package net.ucucraft.auth.telegram;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class TelegramPickupTest {
    private static final String SECRET = "a-secret-of-enough-length";
    private long now = 1_800_000_000_000L;
    private final List<JsonObject> fallback = new ArrayList<>();
    private final TelegramPickup pickup = new TelegramPickup(SECRET, Logger.getLogger("test"), fallback::add, () -> now);

    private static JsonObject update(long id) {
        var o = new JsonObject();
        o.addProperty("update_id", id);
        return o;
    }

    private JsonArray take(long after) throws Exception {
        long t = now / 1000;
        var reply = pickup.serve(RelaySeal.query(SECRET, after, t));
        assertEquals(200, reply.code());
        return JsonParser.parseString(new String(RelaySeal.open(SECRET, reply.body(), RelaySeal.signed(after, t)), StandardCharsets.UTF_8)).getAsJsonArray();
    }

    @Test
    void updatesGoToTheFallbackUntilSomebodyPicksUp() throws Exception {
        pickup.forward(update(1));
        assertEquals(1, fallback.size());
        assertEquals(0, take(0).size());
        pickup.forward(update(2));
        pickup.forward(update(3));
        assertEquals(1, fallback.size());
        assertEquals(2, take(0).size());
        // Naming the last one it has drops those from the queue.
        assertEquals(1, take(2).size());
        assertEquals(0, take(3).size());
        now += TelegramPickup.PRESENT_MILLIS + 1;
        pickup.forward(update(4));
        assertEquals(2, fallback.size());
    }

    @Test
    void refusesWrongSecretsAndOldRequests() {
        long t = now / 1000;
        assertEquals(403, pickup.serve(RelaySeal.query("another-secret-entirely", 0, t)).code());
        assertEquals(403, pickup.serve(RelaySeal.query(SECRET, 0, t - RelaySeal.SKEW_SECONDS - 1)).code());
        assertEquals(403, pickup.serve(RelaySeal.signed(0, t)).code());
        assertEquals(403, pickup.serve("after=x&t=1&sig=00").code());
        assertEquals(403, pickup.serve(null).code());
        // A changed after keeps the old signature, so it fails too.
        String q = RelaySeal.query(SECRET, 5, t).replace("after=5", "after=9");
        assertEquals(403, pickup.serve(q).code());
    }

    @Test
    void aSealedAnswerOpensOnlyForItsOwnRequest() {
        byte[] sealed = RelaySeal.seal(SECRET, "[1]".getBytes(StandardCharsets.UTF_8), "after=0&t=5");
        assertThrows(Exception.class, () -> RelaySeal.open(SECRET, sealed, "after=0&t=6"));
        assertThrows(Exception.class, () -> RelaySeal.open("another-secret-entirely", sealed, "after=0&t=5"));
        assertNotNull(RelaySeal.verify(SECRET, RelaySeal.query(SECRET, 3, 100), 100));
        assertNull(RelaySeal.verify(SECRET, RelaySeal.query(SECRET, 3, 100), 100 + RelaySeal.SKEW_SECONDS + 1));
    }

    @Test
    void linksAreSealedToo() throws Exception {
        long t = now / 1000;
        var reply = pickup.links(RelaySeal.query(SECRET, 0, t), () -> "[{\"name\":\"Steve\"}]");
        assertEquals(200, reply.code());
        assertEquals("[{\"name\":\"Steve\"}]", new String(RelaySeal.open(SECRET, reply.body(), RelaySeal.signed(0, t)), StandardCharsets.UTF_8));
        assertEquals(403, pickup.links("after=0", () -> "[]").code());
    }
}
