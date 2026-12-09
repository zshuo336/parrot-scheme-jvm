package parrot.lang.scheme.cli;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LanguageToolsIT {
    @TempDir Path directory;
    private byte[] process(byte[] input, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
            "-Xmx128m", "-jar", Path.of(System.getProperty("cli.jar")).toAbsolutePath().toString())); command.addAll(Arrays.asList(args));
        Path out = directory.resolve("stdout"), err = directory.resolve("stderr");
        Process child = new ProcessBuilder(command).directory(directory.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try {
            try (OutputStream stream = child.getOutputStream()) { stream.write(input); }
            assertTrue(child.waitFor(20, TimeUnit.SECONDS), "Packaged tool timed out");
            assertEquals(0, child.exitValue(), Files.readString(err)); assertEquals("", Files.readString(err)); return Files.readAllBytes(out);
        } finally { if (child.isAlive()) { child.destroyForcibly(); assertTrue(child.waitFor(5, TimeUnit.SECONDS)); } }
    }
    @Test void packagedApiAndFormatterUseBundledResourcesOutsideRepository() throws Exception {
        JsonObject catalog = JsonIO.parse(new String(process(new byte[0], "--api-json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(748, catalog.get("declarationCount").getAsInt()); assertTrue(catalog.getAsJsonArray("exports").size() > 500);
        Path input = directory.resolve("格式.ss"); Files.writeString(input, "(define (f x)\n(+ x 1))\n");
        assertEquals("(define (f x)\n  (+ x 1))\n", new String(process(new byte[0], "--format", input.toString()), StandardCharsets.UTF_8));
    }
    @Test void packagedMacroExpansionRunsRealTransformersButNotProgramBody() throws Exception {
        Path input = directory.resolve("macro.ss"); Files.writeString(input, "(import (rnrs)) "
            + "(define-syntax m (lambda (x) (display \"compile-time\") #'42)) (display \"body\") (m)");
        JsonObject result = JsonIO.parse(new String(process(new byte[0], "--macroexpand", input.toString()), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("compile-time", result.get("transformerOutput").getAsString());
        assertEquals("42", result.getAsJsonArray("steps").get(0).getAsJsonObject().get("output").getAsString());
    }
    @Test void packagedLspUsesRealStdioByteFramesWithoutBannerOrLogs() throws Exception {
        String[] messages = {
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}",
            "{\"jsonrpc\":\"2.0\",\"method\":\"textDocument/didOpen\",\"params\":{\"textDocument\":{\"uri\":\"file:///中文.ss\",\"version\":1,\"text\":\"(define x 42) x\"}}}",
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"textDocument/definition\",\"params\":{\"textDocument\":{\"uri\":\"file:///中文.ss\"},\"position\":{\"line\":0,\"character\":14}}}",
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"shutdown\"}", "{\"jsonrpc\":\"2.0\",\"method\":\"exit\"}"};
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        for (String message : messages) {
            byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
            frames.write(("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); frames.write(bytes);
        }
        ByteArrayInputStream output = new ByteArrayInputStream(process(frames.toByteArray(), "--lsp"));
        JsonObject initialization = JsonIO.read(output).getAsJsonObject().getAsJsonObject("result");
        assertTrue(initialization.has("capabilities"));
        try (JarFile cli = new JarFile(System.getProperty("cli.jar"))) {
            String metadata = "META-INF/maven/parrot.lang.scheme/parrot-scheme-jvm-cli/pom.properties";
            Properties coordinates = new Properties();
            try (InputStream entry = cli.getInputStream(cli.getJarEntry(metadata))) {
                coordinates.load(entry);
            }
            assertEquals(coordinates.getProperty("version"), initialization.getAsJsonObject("serverInfo").get("version").getAsString());
        }
        assertEquals("textDocument/publishDiagnostics", JsonIO.read(output).getAsJsonObject().get("method").getAsString());
        JsonObject definition = JsonIO.read(output).getAsJsonObject().getAsJsonObject("result");
        assertEquals(8, definition.getAsJsonObject("range").getAsJsonObject("start").get("character").getAsInt());
        assertTrue(JsonIO.read(output).getAsJsonObject().get("result").isJsonNull()); assertNull(JsonIO.read(output));
    }
    @Test void packagedDisassemblyAndInstructionContractRunOutsideRepository() throws Exception {
        Path input = directory.resolve("code.ss");
        Files.writeString(input, "(import (rnrs)) (define (f x) (lambda (y) (+ x y))) (display \"body\")");
        String listing = new String(process(new byte[0], "--disassemble", input.toString()), StandardCharsets.UTF_8);
        assertTrue(listing.contains("CLOSURE code #")); assertTrue(listing.contains("depth=1"));
        assertTrue(listing.contains("@sha256:")); assertFalse(listing.startsWith("body"));
        JsonObject contract = JsonIO.parse(new String(process(new byte[0], "--instructions-json"), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(17, contract.getAsJsonArray("instructions").size());
        assertEquals("dynamic-target-at-host-boundary", contract.get("capabilityPolicy").getAsString());
    }
}
