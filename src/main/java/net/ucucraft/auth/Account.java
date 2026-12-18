package net.ucucraft.auth;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** One registered Minecraft account. Saved as JSON by {@link Accounts}; mutate only on the main thread. */
public final class Account {
    public UUID uuid;
    public String name;
    public String password;
    public Mode mode;
    /** Telegram chat id of the linked account (a private chat, so also the user id), or null. */
    public Long telegram;
    /** The Telegram @username or first name at linking time, for display. */
    public String telegramName;
    /** IPs that log straight in under {@link Mode#IP}. */
    public Set<String> ips = new LinkedHashSet<>();
    public String registeredIp;
    public long registeredAt;
    public String lastIp;
    public long lastLogin;
    /** When the player last left while logged in; with {@link #lastIp} it makes the session. */
    public long lastQuit;

    public Account() {}

    public Account(UUID uuid, String name, String password, Mode mode, String ip, long now) {
        this.uuid = uuid;
        this.name = name;
        this.password = password;
        this.mode = mode;
        this.registeredIp = ip;
        this.registeredAt = now;
    }

    public boolean linked() {
        return telegram != null;
    }

    public Set<String> ips() {
        if (ips == null) ips = new LinkedHashSet<>();
        return ips;
    }
}
