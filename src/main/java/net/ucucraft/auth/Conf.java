package net.ucucraft.auth;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * A YAML file read the same way on Paper and Velocity: values from the file, and for keys it lacks,
 * from the copy bundled in the jar. Paths are dotted ("login.modes").
 */
public final class Conf {
    private final Map<?, ?> values, defaults;

    public Conf(Map<?, ?> values, Map<?, ?> defaults) {
        this.values = values == null ? Map.of() : values;
        this.defaults = defaults == null ? Map.of() : defaults;
    }

    /** Reads a file, writing the bundled copy there first when it is missing. */
    public static Conf load(Host host, String name) throws IOException {
        Path file = host.dataDir().resolve(name);
        if (!Files.exists(file)) {
            try (InputStream in = host.resource(name)) {
                if (in != null) {
                    Files.createDirectories(file.getParent());
                    Files.copy(in, file);
                }
            }
        }
        Map<?, ?> values = Files.exists(file) ? read(Files.newInputStream(file)) : Map.of();
        return new Conf(values, read(host.resource(name)));
    }

    public static Map<?, ?> read(InputStream in) throws IOException {
        if (in == null) return Map.of();
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            Object o = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
            return o instanceof Map<?, ?> m ? m : Map.of();
        }
    }

    public Object get(String path) {
        Object v = find(values, path);
        return v != null ? v : find(defaults, path);
    }

    private static Object find(Map<?, ?> map, String path) {
        Object at = map;
        for (String part : path.split("\\.")) {
            if (!(at instanceof Map<?, ?> m)) return null;
            at = m.get(part);
        }
        return at;
    }

    public boolean contains(String path) {
        return get(path) != null;
    }

    public String string(String path, String fallback) {
        Object v = get(path);
        return v == null || v instanceof Map || v instanceof List ? fallback : String.valueOf(v);
    }

    public int integer(String path, int fallback) {
        return get(path) instanceof Number n ? n.intValue() : fallback;
    }

    public boolean bool(String path, boolean fallback) {
        return get(path) instanceof Boolean b ? b : fallback;
    }

    public List<String> strings(String path) {
        return get(path) instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
    }

    /** A list of sections ("- name: ..." entries). */
    public List<Map<?, ?>> sections(String path) {
        return get(path) instanceof List<?> l ? l.stream().filter(Map.class::isInstance).<Map<?, ?>>map(Map.class::cast).toList() : List.of();
    }
}
