package parrot.lang.scheme.cli;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LanguageServerTest {
    private static final String URI = "file:///编辑.ss";
    private JsonObject request(String method, int id, JsonObject params) {
        JsonObject result = notice(method, params); result.addProperty("id", id); return result;
    }
    private JsonObject notice(String method, JsonObject params) {
        JsonObject result = new JsonObject(); result.addProperty("jsonrpc", "2.0"); result.addProperty("method", method);
        if (params != null) result.add("params", params); return result;
    }
    private JsonObject text(String source, int version) {
        JsonObject item = new JsonObject(); item.addProperty("uri", URI); item.addProperty("version", version); item.addProperty("text", source);
        JsonObject params = new JsonObject(); params.add("textDocument", item); return params;
    }
    private JsonObject location(int line, int column) {
        JsonObject params = text("", 0); JsonObject position = new JsonObject(); position.addProperty("line", line);
        position.addProperty("character", column); params.add("position", position); return params;
    }
    private JsonObject changed(String source, int version) {
        JsonObject params = text("", version); JsonArray changes = new JsonArray(); JsonObject change = new JsonObject();
        change.addProperty("text", source); changes.add(change); params.add("contentChanges", changes); return params;
    }
    private List<JsonObject> session(JsonObject... messages) throws Exception {
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        List<JsonObject> all = new ArrayList<>(); all.add(request("initialize", 1, new JsonObject())); all.addAll(Arrays.asList(messages));
        all.add(request("shutdown", 98, null)); all.add(notice("exit", null));
        for (JsonObject message : all) {
            byte[] bytes = JsonIO.GSON.toJson(message).getBytes(StandardCharsets.UTF_8);
            input.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); input.write(bytes);
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertEquals(0, new LanguageServer(new ByteArrayInputStream(input.toByteArray()), output).run());
        List<JsonObject> results = new ArrayList<>(); ByteArrayInputStream frames = new ByteArrayInputStream(output.toByteArray()); JsonElement frame;
        while ((frame = JsonIO.read(frames)) != null) results.add(frame.getAsJsonObject()); return results;
    }
    private JsonObject response(List<JsonObject> results, int id) {
        return results.stream().filter(r -> r.has("id") && !r.get("id").isJsonNull() && r.get("id").getAsInt() == id).findFirst().orElseThrow();
    }
    @Test void initializationDeclaresConservativeCapabilitiesAndUtf16() throws Exception {
        JsonObject capabilities = response(session(), 1).getAsJsonObject("result").getAsJsonObject("capabilities");
        assertEquals("utf-16", capabilities.get("positionEncoding").getAsString());
        assertFalse(capabilities.getAsJsonObject("experimental").get("executesTransformers").getAsBoolean());
    }
    @Test void definitionUsesUtf16AndLexicalShadowing() throws Exception {
        String source = ";\uD83D\uDE00\r\n(define 中文 1) (lambda (中文) 中文)";
        List<JsonObject> result = session(notice("textDocument/didOpen", text(source, 1)),
            request("textDocument/definition", 2, location(1, 27)));
        JsonObject range = response(result, 2).getAsJsonObject("result").getAsJsonObject("range");
        assertEquals(23, range.getAsJsonObject("start").get("character").getAsInt());
        assertEquals(1, range.getAsJsonObject("start").get("line").getAsInt());
    }
    @Test void didChangeClearsOldIndexAndPublishesVersionedHashDiagnostics() throws Exception {
        List<JsonObject> results = session(notice("textDocument/didOpen", text("(define x 1) x", 1)),
            notice("textDocument/didChange", changed("(define y 2) y", 2)),
            request("textDocument/definition", 2, location(0, 13)),
            notice("textDocument/didChange", changed("(define y 2]", 3)),
            request("textDocument/definition", 3, location(0, 8)));
        assertEquals(8, response(results, 2).getAsJsonObject("result").getAsJsonObject("range").getAsJsonObject("start").get("character").getAsInt());
        assertTrue(response(results, 3).get("result").isJsonNull());
        JsonObject diagnostic = results.stream().filter(r -> r.has("method") && r.getAsJsonObject("params").get("version").getAsInt() == 3)
            .findFirst().orElseThrow().getAsJsonObject("params").getAsJsonArray("diagnostics").get(0).getAsJsonObject();
        assertEquals(3, diagnostic.getAsJsonObject("data").get("version").getAsInt());
        assertEquals(parrot.lang.scheme.Source.Identity.text(URI, "(define y 2]").sha256,
            diagnostic.getAsJsonObject("data").get("sourceSha256").getAsString());
    }
    @Test void staleChangesAreIgnoredAndCloseDropsDefinitions() throws Exception {
        List<JsonObject> results = session(notice("textDocument/didOpen", text("(define x 1) x", 4)),
            notice("textDocument/didChange", changed("(", 3)), request("textDocument/definition", 2, location(0, 13)),
            notice("textDocument/didClose", text("", 0)), request("textDocument/definition", 3, location(0, 0)));
        assertTrue(response(results, 2).get("result").isJsonObject());
        assertEquals(-32602, response(results, 3).getAsJsonObject("error").get("code").getAsInt());
        JsonObject cleared = results.get(results.size() - 3).getAsJsonObject("params"); assertEquals(0, cleared.getAsJsonArray("diagnostics").size());
    }
    @Test void completionAndHoverUseRuntimeExportsAndFrozenSignatures() throws Exception {
        List<JsonObject> results = session(notice("textDocument/didOpen", text("(define apple 1) (app)", 1)),
            request("textDocument/completion", 2, location(0, 20)),
            notice("textDocument/didChange", changed("(map values '(1 2))", 2)), request("textDocument/hover", 3, location(0, 2)));
        JsonArray items = response(results, 2).getAsJsonObject("result").getAsJsonArray("items");
        assertTrue(items.asList().stream().anyMatch(item -> item.getAsJsonObject().get("label").getAsString().equals("apple")));
        assertTrue(items.asList().stream().anyMatch(item -> item.getAsJsonObject().get("label").getAsString().equals("append")));
        assertTrue(response(results, 3).getAsJsonObject("result").getAsJsonObject("contents").get("value").getAsString().contains("https://www.r6rs.org/"));
    }
    @Test void formattingAndSymbolsWorkWithoutEvaluatingTransformers() throws Exception {
        String source = "(define-syntax m (lambda (x) (let loop () (loop))))\n(define (f x)\n(+ x 1))\n(m)";
        List<JsonObject> results = session(notice("textDocument/didOpen", text(source, 1)),
            request("textDocument/formatting", 2, text("", 0)), request("textDocument/documentSymbol", 3, text("", 0)));
        assertTrue(response(results, 2).getAsJsonArray("result").get(0).getAsJsonObject().get("newText").getAsString().contains("\n  (+ x 1)"));
        assertTrue(response(results, 3).getAsJsonArray("result").asList().stream().anyMatch(x -> x.getAsJsonObject().get("name").getAsString().equals("f")));
    }
    @Test void unsupportedMethodsAndMalformedParamsReturnErrorsAndSessionSurvives() throws Exception {
        List<JsonObject> results = session(request("missing", 2, null), request("textDocument/definition", 3, new JsonObject()),
            request("initialized", 4, null), request("textDocument/didOpen", 5, text("42", 1)));
        assertEquals(-32601, response(results, 2).getAsJsonObject("error").get("code").getAsInt());
        assertEquals(-32602, response(results, 3).getAsJsonObject("error").get("code").getAsInt());
        assertEquals(-32601, response(results, 4).getAsJsonObject("error").get("code").getAsInt());
        assertEquals(-32601, response(results, 5).getAsJsonObject("error").get("code").getAsInt());
    }
    @Test void rejectedIncrementalUpdateCannotLeaveAStaleDefinitionIndex() throws Exception {
        JsonObject update = changed("new", 2); update.getAsJsonArray("contentChanges").get(0).getAsJsonObject().add("range", new JsonObject());
        List<JsonObject> results = session(notice("textDocument/didOpen", text("(define x 1) x", 1)),
            notice("textDocument/didChange", update), request("textDocument/definition", 2, location(0, 13)));
        assertEquals(-32602, response(results, 2).getAsJsonObject("error").get("code").getAsInt());
    }
    @Test void boundsAreEnforcedAndShutdownIsRequiredForSuccessfulExit() throws Exception {
        List<JsonObject> messages = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            JsonObject params = text("42", 1); params.getAsJsonObject("textDocument").addProperty("uri", "file:///" + i);
            messages.add(notice("textDocument/didOpen", params));
        }
        assertTrue(session(messages.toArray(new JsonObject[0])).stream().anyMatch(r -> r.has("method") && r.get("method").getAsString().equals("window/logMessage")));
        ByteArrayOutputStream input = new ByteArrayOutputStream(); JsonIO.write(input, notice("exit", null));
        assertEquals(1, new LanguageServer(new ByteArrayInputStream(input.toByteArray()), new ByteArrayOutputStream()).run());
    }
    @Test void invalidJsonFrameGetsParseErrorAndNextFrameStillWorks() throws Exception {
        ByteArrayOutputStream input = new ByteArrayOutputStream(); input.write("Content-Length: 4\r\n\r\nnope".getBytes(StandardCharsets.US_ASCII));
        JsonIO.write(input, request("initialize", 1, new JsonObject())); JsonIO.write(input, request("shutdown", 2, null)); JsonIO.write(input, notice("exit", null));
        ByteArrayOutputStream output = new ByteArrayOutputStream(); assertEquals(0, new LanguageServer(new ByteArrayInputStream(input.toByteArray()), output).run());
        assertEquals(-32700, JsonIO.read(new ByteArrayInputStream(output.toByteArray())).getAsJsonObject().getAsJsonObject("error").get("code").getAsInt());
    }
}
