package net.ucucraft.auth;

import java.util.Locale;

/** How a registered player proves who they are when they join. */
public enum Mode {
    /** Type the password with /login. */
    PASSWORD,
    /** Press Approve on the message the bot sends to the linked Telegram account. */
    TELEGRAM,
    /** Join from an IP on the player's own list; any other IP has to be approved in Telegram. */
    IP;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The mode with this id, or null. */
    public static Mode parse(String id) {
        if (id == null) return null;
        for (Mode m : values()) if (m.id().equalsIgnoreCase(id.trim())) return m;
        return null;
    }
}
