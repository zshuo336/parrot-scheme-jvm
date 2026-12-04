package parrot.lang.scheme.cli;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Export identities come from the runtime catalog; signatures come from the frozen report. */
final class ApiCatalog {
    static final class Entry {
        final String name;
        final Set<String> libraries = new TreeSet<>(), kinds = new TreeSet<>();
        final List<JsonObject> declarations = new ArrayList<>();
        Entry(String name) { this.name = name; }
        JsonObject json() {
            JsonObject result = new JsonObject(); result.addProperty("name", name);
            result.add("libraries", JsonIO.GSON.toJsonTree(libraries));
            result.add("kinds", JsonIO.GSON.toJsonTree(kinds));
            result.add("declarations", JsonIO.GSON.toJsonTree(declarations)); return result;
        }
        String markdown() {
            StringBuilder text = new StringBuilder("`" + name + "`\n\n" + String.join(", ", libraries));
            for (JsonObject declaration : declarations)
                text.append("\n\n`").append(declaration.get("shape").getAsString()).append("`\n\n")
                    .append(declaration.get("url").getAsString());
            return text.toString();
        }
    }
    final SortedMap<String,Entry> entries = new TreeMap<>();
    final String declarationsSha256;
    final int declarationCount;
    ApiCatalog() {
        try {
            Properties exports = new Properties();
            try (InputStream input = required("/parrot/lang/scheme/libraries.properties")) { exports.load(input); }
            for (String key : exports.stringPropertyNames()) {
                int dot = key.lastIndexOf('.'); String library = "(rnrs " + key.substring(0, dot).replace('.', ' ') + " (6))";
                String kind = key.endsWith(".syntax") ? "syntax" : "value";
                for (String name : exports.getProperty(key).split(" +")) if (!name.isEmpty()) {
                    Entry entry = entries.computeIfAbsent(name, Entry::new); entry.libraries.add(library); entry.kinds.add(kind);
                    String component = key.substring(0, dot);
                    if (!Set.of("eval", "mutable-pairs", "mutable-strings", "r5rs").contains(component)) entry.libraries.add("(rnrs (6))");
                }
            }
            byte[] bytes;
            try (InputStream input = required("r6rs-declarations.json")) { bytes = input.readAllBytes(); }
            StringBuilder hash = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) hash.append(String.format(Locale.ROOT, "%02x", b & 255));
            declarationsSha256 = hash.toString(); int count = 0;
            Pattern namePattern = Pattern.compile("\\(?([^\\s()]+)");
            for (JsonElement page : JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonArray()) {
                JsonObject chapter = page.getAsJsonObject();
                for (JsonElement shape : chapter.getAsJsonArray("declarations")) {
                    count++; Matcher name = namePattern.matcher(shape.getAsString());
                    if (!name.find()) continue;
                    Entry entry = entries.get(name.group(1)); if (entry == null) continue;
                    JsonObject declaration = new JsonObject(); declaration.add("shape", shape);
                    declaration.add("chapter", chapter.get("chapter")); declaration.add("url", chapter.get("url"));
                    entry.declarations.add(declaration);
                }
            }
            declarationCount = count;
        } catch (IOException | java.security.NoSuchAlgorithmException error) { throw new IllegalStateException("Cannot load API catalog", error); }
    }
    JsonObject json() {
        JsonObject result = new JsonObject(); result.addProperty("schemaVersion", 1);
        result.addProperty("language", "R6RS"); result.addProperty("declarationsSha256", declarationsSha256);
        result.addProperty("declarationCount", declarationCount);
        JsonArray array = new JsonArray(); for (Entry entry : entries.values()) array.add(entry.json());
        result.add("exports", array); return result;
    }
    private InputStream required(String name) throws IOException {
        InputStream result = ApiCatalog.class.getResourceAsStream(name);
        if (result == null) throw new IOException("Missing catalog resource: " + name); return result;
    }
}
