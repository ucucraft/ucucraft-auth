package net.ucucraft.auth.api;

import java.util.List;
import java.util.UUID;

/**
 * Read-only lookups of the Telegram links Auth keeps, from the Bukkit services manager:
 * {@code Bukkit.getServicesManager().load(AuthApi.class)}. Safe to call from any thread. A Telegram
 * user id is the same for every bot, so another plugin's bot can recognise a linked player by the
 * {@code from.id} of their messages.
 */
public interface AuthApi {
    /** A Minecraft account linked to a Telegram user. */
    record Linked(UUID uuid, String name) {}

    /** The accounts linked to this Telegram user, oldest registration first; empty when none. */
    List<Linked> accountsOf(long telegramUserId);

    /** The Telegram user id linked to this player, or null. */
    Long telegramOf(UUID player);
}
