package net.ucucraft.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Every account, kept in memory and written to accounts.json. Change accounts on the main thread;
 * {@link #save()} turns them into JSON there and writes the file on a background thread, through
 * a temporary file so a crash never leaves half a file.
 */
public final class Accounts {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Path file;
    private final Logger logger;
    /** Concurrent so the pre-login check can read names off the main thread. */
    private final Map<UUID, Account> byId = new ConcurrentHashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "UcucraftAuth-save");
        t.setDaemon(true);
        return t;
    });

    public Accounts(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    /** Set when the file could not be read: saving would then replace every account with the few made since. */
    private volatile boolean locked;

    public void load() throws IOException {
        byId.clear();
        locked = false;
        if (!Files.isRegularFile(file)) return;
        try {
            List<Account> list = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), new TypeToken<List<Account>>() {}.getType());
            if (list == null) return;
            for (Account a : list) if (a != null && a.uuid != null) byId.put(a.uuid, a);
        } catch (IOException | RuntimeException e) {
            locked = true;
            throw e;
        }
    }

    public Account get(UUID id) {
        return byId.get(id);
    }

    /** An account with this name in any letter case, or null. */
    public Account byName(String name) {
        for (Account a : byId.values()) if (a.name != null && a.name.equalsIgnoreCase(name)) return a;
        return null;
    }

    public List<Account> byTelegram(long chat) {
        var out = new ArrayList<Account>();
        for (Account a : byId.values()) if (a.telegram != null && a.telegram == chat) out.add(a);
        return out;
    }

    public int registeredFrom(String ip) {
        int n = 0;
        for (Account a : byId.values()) if (ip.equals(a.registeredIp)) n++;
        return n;
    }

    public Collection<Account> all() {
        return byId.values();
    }

    public void put(Account account) {
        byId.put(account.uuid, account);
        save();
    }

    public void remove(UUID id) {
        if (byId.remove(id) != null) save();
    }

    public void save() {
        if (locked) return;
        String json = GSON.toJson(new ArrayList<>(byId.values()));
        writer.execute(() -> write(json));
    }

    /** Writes now and waits, for shutdown. */
    public void close() {
        save();
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) logger.warning("accounts.json is still being written");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void write(String json) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            logger.severe("Could not save " + file + ": " + e.getMessage());
        }
    }
}
