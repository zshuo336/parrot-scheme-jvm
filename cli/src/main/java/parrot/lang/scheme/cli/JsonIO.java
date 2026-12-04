package parrot.lang.scheme.cli;

import com.google.gson.*;
import com.google.gson.stream.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class JsonIO {
    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private JsonIO() {}
    static JsonElement parse(String text) throws IOException {
        JsonReader reader = new JsonReader(new StringReader(text)); reader.setLenient(false);
        JsonElement value = value(reader, 0);
        if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing JSON content"); return value;
    }
    private static JsonElement value(JsonReader reader, int depth) throws IOException {
        if (depth > 128) throw new IOException("JSON depth exceeded");
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                JsonObject object = new JsonObject(); reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName(); if (object.has(key)) throw new IOException("Duplicate JSON member");
                    object.add(key, value(reader, depth + 1));
                }
                reader.endObject(); return object;
            case BEGIN_ARRAY:
                JsonArray array = new JsonArray(); reader.beginArray();
                while (reader.hasNext()) array.add(value(reader, depth + 1)); reader.endArray(); return array;
            case STRING: return new JsonPrimitive(reader.nextString());
            case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
            case NULL: reader.nextNull(); return JsonNull.INSTANCE;
            case NUMBER: return new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            default: throw new IOException("Expected JSON value");
        }
    }
    static JsonElement read(InputStream input) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream(); int state = 0;
        while (state != 4) {
            int b = input.read(); if (b < 0) { if (header.size() == 0) return null; throw new EOFException("Truncated LSP header"); }
            if (b > 127 || header.size() >= 8192) throw new IOException("Invalid or oversized LSP header");
            header.write(b);
            state = (state == 0 || state == 2) ? (b == '\r' ? state + 1 : 0) : (b == '\n' ? state + 1 : 0);
        }
        Integer length = null;
        for (String line : header.toString(StandardCharsets.US_ASCII).split("\r\n")) {
            int colon = line.indexOf(':'); if (colon <= 0) throw new IOException("Invalid LSP header");
            if (line.substring(0, colon).equalsIgnoreCase("Content-Length")) {
                if (length != null) throw new IOException("Duplicate Content-Length");
                String count = line.substring(colon + 1).trim();
                if (!count.matches("[0-9]{1,7}")) throw new IOException("Invalid Content-Length");
                length = Integer.parseInt(count);
            }
        }
        if (length == null || length < 1 || length > 4_194_304) throw new IOException("LSP frame size exceeded");
        byte[] bytes = input.readNBytes(length); if (bytes.length != length) throw new EOFException("Truncated LSP body");
        try { return parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()); }
        catch (java.nio.charset.CharacterCodingException badEncoding) { throw new ParseFailure(badEncoding); }
        catch (IOException | RuntimeException badJson) { throw new ParseFailure(badJson); }
    }
    static void write(OutputStream output, JsonElement message) throws IOException {
        byte[] bytes = GSON.toJson(message).getBytes(StandardCharsets.UTF_8);
        output.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        output.write(bytes); output.flush();
    }
    static final class ParseFailure extends IOException {
        private static final long serialVersionUID = 1L;
        ParseFailure(Throwable error) { super("Invalid JSON message", error); }
    }
}
