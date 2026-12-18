package net.ucucraft.auth;

import net.kyori.adventure.text.Component;

/** Whoever runs a command: a player or the console, on Paper or Velocity. */
public interface Sender {
    String name();

    boolean has(String permission);

    void send(Component message);
}
