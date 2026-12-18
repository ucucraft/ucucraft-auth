package net.ucucraft.auth;

import java.util.UUID;
import net.kyori.adventure.text.Component;

/** A connected player, on Paper or Velocity. */
public interface Who extends Sender {
    UUID id();

    /** The player's IP address, or "unknown". */
    String ip();

    boolean online();

    void kick(Component reason);
}
