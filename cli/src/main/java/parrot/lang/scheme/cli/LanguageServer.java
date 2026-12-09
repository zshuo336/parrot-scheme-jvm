package parrot.lang.scheme.cli;

import com.google.gson.*;
import java.io.*;
import java.util.*;

/** Bounded, synchronous stdio LSP. Editor requests never evaluate Scheme code. */
final class LanguageServer {
    private final InputStream input;
    private final OutputStream output;
    private final ApiCatalog api = new ApiCatalog();
    private final Map<String,LanguageDocument> documents = new LinkedHashMap<>();
    private boolean initialized, shutdown;
    LanguageServer(InputStream input, OutputStream output) { this.input = input; this.output = output; }
    int run() throws IOException {
        for (;;) {
            JsonElement frame;
            try { frame = JsonIO.read(input); }
            catch (JsonIO.ParseFailure invalidJson) { error(JsonNull.INSTANCE, -32700, invalidJson.getMessage()); continue; }
            if (frame == null) return shutdown ? 0 : 1;
            if (!frame.isJsonObject()) { error(JsonNull.INSTANCE, -32600, "Expected JSON-RPC object"); continue; }
            JsonObject message = frame.getAsJsonObject(); JsonElement id = message.get("id");
            if (id != null && !id.isJsonNull() && !(id.isJsonPrimitive() &&
                    (id.getAsJsonPrimitive().isString() || id.getAsJsonPrimitive().isNumber()))) {
                error(JsonNull.INSTANCE, -32600, "Invalid request identifier"); continue;
            }
            String method;
            try {
                if (!"2.0".equals(string(message, "jsonrpc"))) throw new IllegalArgumentException();
                method = string(message, "method");
            } catch (IllegalArgumentException invalidMessage) { error(id == null ? JsonNull.INSTANCE : id, -32600, "Invalid JSON-RPC request"); continue; }
            if (method.equals("exit")) return shutdown ? 0 : 1;
            try {
                if (method.equals("initialize")) {
                    if (id == null) continue;
                    if (initialized) throw new Protocol(-32600, "Already initialized");
                    initialized = true; result(id, initialize()); continue;
                }
                if (!initialized) throw new Protocol(-32002, "Server is not initialized");
                if (shutdown) throw new Protocol(-32600, "Server is shut down");
                if (method.equals("shutdown")) { if (id != null) { shutdown = true; documents.clear(); result(id, JsonNull.INSTANCE); } continue; }
                if (method.equals("initialized") || method.equals("$/cancelRequest") || method.equals("$/setTrace")) {
                    if (id != null) throw new Protocol(-32601, "Notification-only method"); continue;
                }
                if (id != null && (method.equals("textDocument/didOpen") || method.equals("textDocument/didChange") || method.equals("textDocument/didClose")))
                    throw new Protocol(-32601, "Notification-only method");
                JsonObject params = message.has("params") ? object(message, "params") : new JsonObject();
                switch (method) {
                    case "textDocument/didOpen": if (id == null) open(object(params, "textDocument")); break;
                    case "textDocument/didChange": if (id == null) change(params); break;
                    case "textDocument/didClose":
                        if (id == null) {
                            String uri = string(object(params, "textDocument"), "uri"); documents.remove(uri); publish(uri, null);
                        } break;
                    case "textDocument/completion": if (id != null) result(id, completion(document(params), at(params, document(params)))); break;
                    case "textDocument/definition": if (id != null) result(id, definition(document(params), at(params, document(params)))); break;
                    case "textDocument/hover": if (id != null) result(id, hover(document(params), at(params, document(params)))); break;
                    case "textDocument/documentSymbol": if (id != null) result(id, symbols(document(params))); break;
                    case "textDocument/formatting": if (id != null) result(id, formatting(document(params))); break;
                    default: throw new Protocol(-32601, "Unsupported method: " + method);
                }
            } catch (Protocol failure) { if (id != null) error(id, failure.code, failure.getMessage()); }
            catch (IllegalArgumentException | parrot.lang.scheme.Source.Error failure) {
                if (id != null) error(id, -32602, failure.getMessage() == null ? "Invalid parameters" : failure.getMessage());
                else rejectedDocument(method, message, failure.getMessage());
            }
        }
    }
    private JsonObject initialize() {
        JsonObject capabilities = new JsonObject(); capabilities.addProperty("positionEncoding", "utf-16");
        JsonObject sync = new JsonObject(); sync.addProperty("openClose", true); sync.addProperty("change", 1);
        capabilities.add("textDocumentSync", sync);
        JsonObject completion = new JsonObject(); completion.addProperty("resolveProvider", false);
        capabilities.add("completionProvider", completion); capabilities.addProperty("definitionProvider", true);
        capabilities.addProperty("hoverProvider", true); capabilities.addProperty("documentSymbolProvider", true);
        capabilities.addProperty("documentFormattingProvider", true);
        JsonObject experimental = new JsonObject(); experimental.addProperty("analysis", "reader-and-static-lexical-bindings");
        experimental.addProperty("executesTransformers", false); experimental.addProperty("sourceHash", "SHA-256 of exact UTF-8 source");
        capabilities.add("experimental", experimental);
        JsonObject info = new JsonObject();
        info.addProperty("name", "parrot-scheme-jvm");
        String version = LanguageServer.class.getPackage().getImplementationVersion();
        if (version != null) info.addProperty("version", version);
        JsonObject result = new JsonObject(); result.add("capabilities", capabilities); result.add("serverInfo", info); return result;
    }
    private void open(JsonObject item) throws IOException {
        String uri = string(item, "uri"); if (documents.containsKey(uri)) throw new IllegalArgumentException("Document already open");
        replace(uri, integer(item, "version"), string(item, "text"));
    }
    private void change(JsonObject params) throws IOException {
        JsonObject item = object(params, "textDocument"); String uri = string(item, "uri"); LanguageDocument previous = documents.get(uri);
        if (previous == null) throw new IllegalArgumentException("Document is not open");
        int version = integer(item, "version"); if (version <= previous.version) return;
        JsonElement changes = params.get("contentChanges");
        if (changes == null || !changes.isJsonArray() || changes.getAsJsonArray().size() != 1) throw new IllegalArgumentException("Expected one full-text change");
        JsonElement first = changes.getAsJsonArray().get(0);
        if (!first.isJsonObject()) throw new IllegalArgumentException("Expected full-text change object");
        JsonObject change = first.getAsJsonObject();
        if (change.has("range") || change.has("rangeLength")) throw new IllegalArgumentException("Incremental text changes are unsupported");
        replace(uri, version, string(change, "text"));
    }
    private void replace(String uri, int version, String text) throws IOException {
        if (uri.length() > 4096 || text.length() > 1_048_576) throw new IllegalArgumentException("Document limit exceeded");
        long size = 0; int count = 1, nodes = 0;
        for (LanguageDocument document : documents.values()) if (!document.uri.equals(uri)) { size += document.text.length(); count++; nodes += document.indexedNodes; }
        if (count > 32 || size + text.length() > 8_388_608) throw new IllegalArgumentException("Workspace document limit exceeded");
        LanguageDocument document = new LanguageDocument(uri, version, text, Math.min(50000, 100000 - nodes)); documents.put(uri, document); publish(uri, document);
    }
    private void publish(String uri, LanguageDocument document) throws IOException {
        JsonObject params = new JsonObject(); params.addProperty("uri", uri);
        params.add("diagnostics", document == null ? new JsonArray() : document.diagnostics);
        if (document != null) params.addProperty("version", document.version);
        JsonObject notification = new JsonObject(); notification.addProperty("jsonrpc", "2.0");
        notification.addProperty("method", "textDocument/publishDiagnostics"); notification.add("params", params); JsonIO.write(output, notification);
    }
    private void rejectedDocument(String method, JsonObject message, String reason) throws IOException {
        if (!method.equals("textDocument/didOpen") && !method.equals("textDocument/didChange")) return;
        // Never serve definitions from a revision rejected by the document quota or change protocol.
        try {
            String uri = string(object(object(message, "params"), "textDocument"), "uri");
            documents.remove(uri); publish(uri, null);
        } catch (IllegalArgumentException ignored) { }
        JsonObject params = new JsonObject(); params.addProperty("type", 1);
        params.addProperty("message", reason == null ? "Rejected document update" : reason);
        JsonObject notification = new JsonObject(); notification.addProperty("jsonrpc", "2.0");
        notification.addProperty("method", "window/logMessage"); notification.add("params", params); JsonIO.write(output, notification);
    }
    private LanguageDocument document(JsonObject params) {
        LanguageDocument document = documents.get(string(object(params, "textDocument"), "uri"));
        if (document == null) throw new IllegalArgumentException("Document is not open"); return document;
    }
    private int at(JsonObject params, LanguageDocument document) {
        JsonObject position = object(params, "position"); return document.offset(integer(position, "line"), integer(position, "character"));
    }
    private JsonElement completion(LanguageDocument document, int offset) {
        String prefix = document.prefix(offset); JsonArray items = new JsonArray(); Set<String> names = new HashSet<>();
        for (LanguageDocument.Binding binding : document.visible(offset)) if (binding.name.startsWith(prefix)) {
            JsonObject item = new JsonObject(); item.addProperty("label", binding.name); item.addProperty("kind", binding.syntax ? 14 : 6);
            item.addProperty("detail", "local lexical binding"); items.add(item); names.add(binding.name);
        }
        for (ApiCatalog.Entry entry : api.entries.values()) if (entry.name.startsWith(prefix) && !names.contains(entry.name)) {
            JsonObject item = new JsonObject(); item.addProperty("label", entry.name); item.addProperty("kind", entry.kinds.contains("syntax") ? 14 : 3);
            item.addProperty("detail", String.join(", ", entry.libraries));
            JsonObject documentation = new JsonObject(); documentation.addProperty("kind", "markdown"); documentation.addProperty("value", entry.markdown());
            item.add("documentation", documentation); items.add(item);
        }
        JsonObject result = new JsonObject(); result.addProperty("isIncomplete", false); result.add("items", items); return result;
    }
    private JsonElement definition(LanguageDocument document, int offset) {
        LanguageDocument.Reference reference = document.reference(offset);
        if (reference == null || reference.target == null) return JsonNull.INSTANCE;
        JsonObject result = new JsonObject(); result.addProperty("uri", document.uri);
        result.add("range", document.range(reference.target.declaration.span)); return result;
    }
    private JsonElement hover(LanguageDocument document, int offset) {
        LanguageDocument.Reference reference = document.reference(offset); if (reference == null) return JsonNull.INSTANCE;
        String name = ((parrot.lang.scheme.Datum.Symbol)reference.datum.value).name;
        ApiCatalog.Entry entry = api.entries.get(name);
        if (reference.target == null && entry == null) return JsonNull.INSTANCE;
        JsonObject contents = new JsonObject(); contents.addProperty("kind", "markdown");
        contents.addProperty("value", reference.target == null ? entry.markdown() : "`" + name + "`\n\nlocal lexical binding");
        JsonObject result = new JsonObject(); result.add("contents", contents); result.add("range", document.range(reference.datum.span)); return result;
    }
    private JsonElement symbols(LanguageDocument document) {
        JsonArray result = new JsonArray(); for (LanguageDocument.Binding binding : document.declarations) {
            JsonObject item = new JsonObject(); item.addProperty("name", binding.name); item.addProperty("kind", binding.syntax ? 12 : 13);
            item.add("range", document.range(binding.declaration.span)); item.add("selectionRange", document.range(binding.declaration.span)); result.add(item);
        } return result;
    }
    private JsonElement formatting(LanguageDocument document) {
        String formatted = SchemeFormatter.format(document.uri, document.text); JsonArray result = new JsonArray();
        if (!formatted.equals(document.text)) {
            JsonObject edit = new JsonObject(); edit.add("range", document.range(0, document.text.length())); edit.addProperty("newText", formatted); result.add(edit);
        } return result;
    }
    private void result(JsonElement id, JsonElement value) throws IOException {
        JsonObject message = envelope(id); message.add("result", value); JsonIO.write(output, message);
    }
    private void error(JsonElement id, int code, String text) throws IOException {
        JsonObject message = envelope(id), error = new JsonObject(); error.addProperty("code", code); error.addProperty("message", text);
        message.add("error", error); JsonIO.write(output, message);
    }
    private JsonObject envelope(JsonElement id) {
        JsonObject message = new JsonObject(); message.addProperty("jsonrpc", "2.0"); message.add("id", id); return message;
    }
    private static JsonObject object(JsonObject parent, String key) {
        JsonElement value = parent.get(key); if (value == null || !value.isJsonObject()) throw new IllegalArgumentException("Expected object: " + key); return value.getAsJsonObject();
    }
    private static String string(JsonObject parent, String key) {
        JsonElement value = parent.get(key); if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Expected string: " + key); return value.getAsString();
    }
    private static int integer(JsonObject parent, String key) {
        JsonElement value = parent.get(key); if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Expected integer: " + key);
        try { return value.getAsBigDecimal().intValueExact(); } catch (ArithmeticException invalid) { throw new IllegalArgumentException("Expected integer: " + key); }
    }
    private static final class Protocol extends RuntimeException {
        private static final long serialVersionUID = 1L; final int code;
        Protocol(int code, String message) { super(message); this.code = code; }
    }
}
