package net.ucucraft.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** Which Telegram updates stay with the logins when the bot is shared with UcucraftTickets. */
class ForwardRoutingTest {
    private static final Predicate<String> WAITING = c -> c.equalsIgnoreCase("K7M2QX");

    private static JsonObject message(String chatType, String text) {
        return JsonParser.parseString("{\"update_id\":1,\"message\":{\"chat\":{\"id\":5,\"type\":\"" + chatType
            + "\"},\"from\":{\"id\":5},\"text\":" + new com.google.gson.JsonPrimitive(text) + "}}").getAsJsonObject();
    }

    private static JsonObject button(String data) {
        return JsonParser.parseString("{\"update_id\":1,\"callback_query\":{\"id\":\"q\",\"data\":\"" + data
            + "\",\"from\":{\"id\":5},\"message\":{\"message_id\":3,\"chat\":{\"id\":5,\"type\":\"private\"}}}}").getAsJsonObject();
    }

    @Test
    void loginsStay() {
        assertTrue(AuthCore.forLogin(message("private", "/start K7M2QX"), WAITING));
        assertTrue(AuthCore.forLogin(message("private", "/start ANYOLD"), WAITING), "a deep link is always a login");
        assertTrue(AuthCore.forLogin(message("private", "k7m2qx"), WAITING));
        assertTrue(AuthCore.forLogin(message("private", "/accounts"), WAITING));
        assertTrue(AuthCore.forLogin(message("private", "/accounts@ucucraftbot"), WAITING));
        for (String kind : new String[] {"ap", "dn", "ar", "nm"}) assertTrue(AuthCore.forLogin(button(kind + ":abc"), WAITING));
    }

    @Test
    void ticketsGoOn() {
        assertFalse(AuthCore.forLogin(message("private", "/start"), WAITING));
        assertFalse(AuthCore.forLogin(message("private", "/new"), WAITING));
        assertFalse(AuthCore.forLogin(message("private", "THANKS"), WAITING), "a six-letter word that isn't a waiting code");
        assertFalse(AuthCore.forLogin(message("private", "my house was griefed"), WAITING));
        assertFalse(AuthCore.forLogin(message("supergroup", "/start K7M2QX"), WAITING), "group chats are staff chats");
        assertFalse(AuthCore.forLogin(button("p:new"), WAITING));
        assertFalse(AuthCore.forLogin(button("s:close:4"), WAITING));
        assertFalse(AuthCore.forLogin(JsonParser.parseString("{\"update_id\":1,\"my_chat_member\":{}}").getAsJsonObject(), WAITING));
        assertFalse(AuthCore.forLogin(JsonParser.parseString("{\"update_id\":1,\"message\":{\"chat\":{\"id\":5,\"type\":\"private\"},\"photo\":[]}}").getAsJsonObject(), WAITING));
    }
}
