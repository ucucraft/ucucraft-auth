package net.ucucraft.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class TextTest {
    static final Path RES = Path.of("src/main/resources");

    @Test void languagesHaveTheSameKeys() {
        var en = YamlConfiguration.loadConfiguration(RES.resolve("lang/en.yml").toFile());
        var uk = YamlConfiguration.loadConfiguration(RES.resolve("lang/uk.yml").toFile());
        assertEquals(en.getKeys(true), uk.getKeys(true));
    }

    /** Every key the code names, directly or by a known prefix, is in en.yml. */
    @Test void everyKeyTheCodeUsesExists() throws Exception {
        var en = YamlConfiguration.loadConfiguration(RES.resolve("lang/en.yml").toFile());
        String code = Files.readString(Path.of("src/main/java/net/ucucraft/auth/AuthCore.java"));
        for (String f : new String[] {"Router", "Packs", "ProxyAuth", "Parties"})
            code += Files.readString(Path.of("src/main/java/net/ucucraft/auth/velocity/" + f + ".java"));
        Set<String> keys = new HashSet<>();
        // Dotted strings on lines that talk to Lang; config keys never share a line with it.
        var dotted = Pattern.compile("\"([a-z\\-]+(?:\\.[a-z\\-]+)+)\"");
        for (String line : code.split("\n")) {
            if (!line.contains("lang.") && !line.contains("lang()") && !line.contains("notify(")) continue;
            var m = dotted.matcher(line);
            while (m.find()) keys.add(m.group(1));
        }
        keys.removeIf(k -> k.startsWith("ucucraft.") || k.startsWith("proxy.packs.") && !k.startsWith("proxy.packs-") || k.startsWith("welcome.") && k.endsWith("."));
        for (String text : net.ucucraft.auth.velocity.LobbyHost.TEXTS) keys.add("hub." + text);
        keys.add("proxy.packs-declined");
        keys.add("proxy.packs-failed");
        for (String how : new String[] {"registered", "linked", "password", "telegram", "session", "ip"}) keys.add("welcome." + how);
        for (var stage : AuthCore.Stage.values()) keys.add("bar." + stage.name().toLowerCase());
        for (Mode mode : Mode.values()) {
            keys.add("modes." + mode.id());
            keys.add("mode.about." + mode.id());
        }
        assertTrue(keys.size() > 100, "found " + keys.size());
        for (String key : keys) assertTrue(en.contains(key), "missing " + key);
    }

    @Test void configModesAreReal() {
        var config = YamlConfiguration.loadConfiguration(RES.resolve("config.yml").toFile());
        for (String id : config.getStringList("login.modes")) assertNotNull(Mode.parse(id), id);
        assertNotNull(Mode.parse(config.getString("login.default-mode")));
        assertEquals("", config.getString("telegram.bot-token"), "never ship a token");
    }

    @Test void passwordsStayOutOfTheLog() {
        assertTrue(LogFilter.secret("Steve issued server command: /login hunter22"));
        assertTrue(LogFilter.secret("Steve issued server command: /l hunter22"));
        assertTrue(LogFilter.secret("Steve issued server command: /REGISTER a a"));
        assertTrue(LogFilter.secret("Steve issued server command: /reg a a"));
        assertTrue(LogFilter.secret("Steve issued server command: /auth password a a"));
        assertTrue(LogFilter.secret("Steve issued server command: /ucucraftauth:login a"));
        assertFalse(LogFilter.secret("Steve issued server command: /list"));
        assertFalse(LogFilter.secret("Steve issued server command: /lootchest"));
        assertFalse(LogFilter.secret("Steve issued server command: /auth mode ip"));
        assertFalse(LogFilter.secret("Steve joined the game"));
    }

    @Test void onlyLoginCommandsBeforeLogin() {
        assertEquals("login", Guard.label("/login secret"));
        assertEquals("login", Guard.label("/ucucraftauth:login secret"));
        assertEquals("tp", Guard.label("/tp 0 0 0"));
        assertTrue(Guard.OPEN.contains(Guard.label("/L pw")));
        assertFalse(Guard.OPEN.contains(Guard.label("/spawn")));
    }

    @Test void codesAreTypable() {
        for (int i = 0; i < 200; i++) {
            String c = Codes.code(6);
            assertTrue(Codes.looksLikeCode(c, 6), c);
            assertTrue(Codes.looksLikeCode(" " + c.toLowerCase() + " ", 6), c);
        }
        assertFalse(Codes.looksLikeCode("ABC0O1", 6));
        assertFalse(Codes.looksLikeCode("hello there", 6));
    }
}
