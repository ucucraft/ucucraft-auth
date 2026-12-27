package net.ucucraft.auth.telegram;

import com.google.gson.JsonObject;

/** Where the bot's updates that aren't about logins go, for UcucraftTickets to answer them. */
public interface TelegramRelay {
    /** Takes the update; never blocks. Polling thread. */
    void forward(JsonObject update);

    void stop();
}
