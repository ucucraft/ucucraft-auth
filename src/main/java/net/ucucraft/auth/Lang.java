package net.ucucraft.auth;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

/**
 * Player-facing text from lang/&lt;code&gt;.yml (MiniMessage). Keys missing from the file fall back
 * to the bundled copy, then to English, and are written into the file on load, so a stock file
 * picks up new messages while edited values are kept. Placeholders are given as name, value pairs.
 */
public final class Lang {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final Plugin plugin;
    private YamlConfiguration messages = new YamlConfiguration();
    private String prefix = "";

    public Lang(Plugin plugin) {
        this.plugin = plugin;
    }

    public void load(String code) {
        if (plugin.getResource("lang/" + code + ".yml") == null) code = "en";
        String resource = "lang/" + code + ".yml";
        File file = new File(plugin.getDataFolder(), resource);
        if (!file.exists()) plugin.saveResource(resource, false);
        messages = YamlConfiguration.loadConfiguration(file);
        YamlConfiguration bundled = bundled(resource);
        bundled.setDefaults(bundled("lang/en.yml"));
        messages.setDefaults(bundled);
        messages.options().copyDefaults(true);
        try {
            messages.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not update " + file + ": " + e.getMessage());
        }
        prefix = messages.getString("prefix", "");
    }

    private YamlConfiguration bundled(String resource) {
        var in = plugin.getResource(resource);
        if (in == null) return new YamlConfiguration();
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (IOException e) {
            return new YamlConfiguration();
        }
    }

    /** The raw MiniMessage text of a key, or the key itself when it is missing everywhere. */
    public String raw(String key) {
        return messages.getString(key, key);
    }

    /**
     * Plain text for Telegram: the raw value with each {@code <name>} replaced by its value. Telegram
     * keys hold no MiniMessage tags.
     */
    public String text(String key, String... placeholders) {
        String out = raw(key);
        for (int i = 0; i + 1 < placeholders.length; i += 2) out = out.replace("<" + placeholders[i] + ">", placeholders[i + 1]);
        return out;
    }

    public List<String> rawList(String key) {
        return messages.getStringList(key);
    }

    /** The message without the prefix, for action bars, titles, menus and list lines. */
    public Component plain(String key, String... placeholders) {
        return MM.deserialize(raw(key), resolvers(placeholders));
    }

    public Component prefixed(String key, String... placeholders) {
        return MM.deserialize(prefix + raw(key), resolvers(placeholders));
    }

    public void send(CommandSender to, String key, String... placeholders) {
        to.sendMessage(prefixed(key, placeholders));
    }

    /** Sends a line without the prefix, for list entries under a prefixed header. */
    public void line(CommandSender to, String key, String... placeholders) {
        to.sendMessage(plain(key, placeholders));
    }

    private static TagResolver resolvers(String... pairs) {
        if (pairs.length == 0) return TagResolver.empty();
        TagResolver.Builder builder = TagResolver.builder();
        for (int i = 0; i + 1 < pairs.length; i += 2) builder.resolver(Placeholder.unparsed(pairs[i], pairs[i + 1]));
        return builder.build();
    }
}
