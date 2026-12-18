package net.ucucraft.auth;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;

/** What {@link AuthCore} needs from the platform it runs on: Paper, or Velocity as the proxy. */
public interface Host {
    Logger logger();

    Path dataDir();

    /** A file bundled in the jar, or null. */
    InputStream resource(String path);

    /** Runs a task on the thread that owns the login state (Paper's main thread, the proxy's auth thread). */
    void later(Runnable task);

    /** The connected player with this id, or null. */
    Who player(UUID id);

    Collection<? extends Who> players();

    /** Whether Mojang vouches for names, so the offline-mode name checks are not needed. */
    boolean onlineMode();

    /** The player has to log in: keep them where they can do nothing else. */
    void hold(Who player);

    /** The player has logged in: let them play. */
    void release(Who player);

    /** The player left before logging in. */
    void dropped(Who player);

    void actionBar(Who player, Component text, long holdMillis);

    void clearActionBar(Who player);
}
