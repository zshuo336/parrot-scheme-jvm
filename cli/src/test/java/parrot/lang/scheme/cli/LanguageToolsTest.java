package parrot.lang.scheme.cli;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LanguageToolsTest {
    @TempDir Path directory;
    private String run(int status, String... args) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(), error = new ByteArrayOutputStream();
        assertEquals(status, Main.run(args, new PrintStream(output), new PrintStream(error)), error.toString(StandardCharsets.UTF_8));
        return output.toString(StandardCharsets.UTF_8);
    }
    @Test void apiCatalogUsesAllRuntimeExportsAndAllFrozenDeclarationShapes() throws Exception {
        ApiCatalog catalog = new ApiCatalog(); Properties exports = new Properties();
        try (InputStream input = parrot.lang.scheme.Engine.class.getResourceAsStream("libraries.properties")) { exports.load(input); }
        Set<String> names = new TreeSet<>(); for (String key : exports.stringPropertyNames()) names.addAll(Arrays.asList(exports.getProperty(key).split(" +"))); names.remove("");
        assertEquals(names, catalog.entries.keySet()); assertEquals(748, catalog.declarationCount);
        assertEquals(26, catalog.entries.values().stream().flatMap(e -> e.libraries.stream()).distinct().count());
        assertFalse(catalog.entries.get("eval").libraries.contains("(rnrs (6))"));
        assertTrue(catalog.entries.get("map").declarations.stream().anyMatch(d -> d.get("shape").getAsString().startsWith("(map ")));
        JsonObject api = JsonIO.parse(run(0, "--api-json")).getAsJsonObject(); assertEquals(catalog.declarationsSha256, api.get("declarationsSha256").getAsString());
    }
    @Test void formatAndCheckFormatNeverModifyTheInputFile() throws Exception {
        Path source = directory.resolve("a.ss"); String before = "(define (f x)\n(+ x 1))\n"; Files.writeString(source, before);
        String after = run(0, "--format", source.toString()); assertTrue(after.contains("\n  (+"));
        assertEquals(before, Files.readString(source)); run(1, "--check-format", source.toString());
        Files.writeString(source, after); run(0, "--check-format", source.toString());
    }
    @Test void realMacroExpansionSupportsExplicitLibrariesAndDoesNotRunProgramBody() throws Exception {
        Path library = directory.resolve("m.sls"), source = directory.resolve("a.ss");
        Files.writeString(library, "(library (m) (export inc) (import (rnrs)) (define-syntax inc (syntax-rules () ((_ n) (+ n 1)))))");
        Files.writeString(source, "(import (rnrs) (m)) (display \"body-must-not-run\") (inc 41)");
        String observed = run(0, "--macroexpand", "--library", library.toString(), source.toString());
        JsonObject json = JsonIO.parse(observed).getAsJsonObject(); assertEquals("", json.get("transformerOutput").getAsString());
        assertEquals("(+ 41 1)", json.getAsJsonArray("steps").get(0).getAsJsonObject().get("output").getAsString());
        assertFalse(run(0, "--check", "--library", library.toString(), source.toString()).contains("body-must-not-run"));
    }
    @Test void toolsRejectProgramArgumentsAndConflictingModes() throws Exception {
        Path source = directory.resolve("a.ss"); Files.writeString(source, "42");
        run(2, "--format", "--check", source.toString()); run(2, "--format", source.toString(), "extra");
        run(2, "--check", "--repl"); run(2, "--lsp", source.toString());
    }
    @Test void compileErrorsAndBoundedMacroLoopsReturnFailure() throws Exception {
        Path source = directory.resolve("a.ss"); Files.writeString(source, "(define-syntax m (syntax-rules () ((_ x) (m x)))) (m 1)");
        run(1, "--check", "--work-budget", "20000", source.toString());
        Files.writeString(source, "(define 42)"); run(1, "--macroexpand", source.toString());
    }
    @Test void standaloneDisassemblyAndInstructionContractUseTheRealVm() throws Exception {
        Path source = directory.resolve("code.ss");
        Files.writeString(source, "(import (rnrs)) (define (f x) (+ x 1)) (display \"do-not-execute\") (f 41)");
        String listing = run(0, "--disassemble", source.toString());
        assertTrue(listing.contains("TAILCALL")); assertTrue(listing.contains("@sha256:"));
        assertTrue(listing.contains("arity=1")); assertFalse(listing.startsWith("do-not-execute"));
        JsonObject contract = JsonIO.parse(run(0, "--instructions-json")).getAsJsonObject();
        assertEquals(1, contract.get("version").getAsInt()); assertFalse(contract.get("externalBytecodeLoading").getAsBoolean());
        assertEquals(17, contract.getAsJsonArray("instructions").size());
        run(2, "--disassemble", "--check", source.toString()); run(2, "--instructions-json", source.toString());
        run(2, "--disassemble", source.toString(), "extra");
    }
}
