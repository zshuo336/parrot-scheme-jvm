package parrot.lang.scheme;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FileProgramContractTest {
    @TempDir Path directory;
    private String eval(String body) {
        try (Engine engine = new Engine()) { return engine.evaluate("files-program.ss", "(import (rnrs)) " + body).value.toString(); }
    }
    @Test void hostWorkingDirectoryAppliesToFilesEvalAndMacroExpansion() throws Exception {
        Files.writeString(directory.resolve("input"), "42");
        Files.createDirectory(directory.resolve("sub"));
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), ResourceLimits.DEFAULT, directory)) {
            String source = "(import (rnrs) (rnrs eval) (for (rnrs) expand)) "
                + "(define-syntax observed (lambda (s) (if (file-exists? \"input\") #'#t #'#f))) "
                + "(call-with-output-file \"out\" (lambda (p) (display 43 p))) "
                + "(let ((n (call-with-input-file \"out\" read))) (delete-file \"out\") "
                + "(list n (file-exists? \"out\") (call-with-input-file \"sub/../input\" read) "
                + "(file-exists? \"input/../input\") (file-exists? \"input/\") (file-exists? \"\") "
                + "(guard (c ((i/o-filename-error? c) (i/o-error-filename c))) (open-input-file \"missing\")) "
                + "(eval '(file-exists? \"input\") (environment '(rnrs))) (observed)))";
            assertEquals("(43 #f 42 #f #f #f \"missing\" #t #t)", engine.evaluate("main.ss", source).value.toString());
            assertFalse(Files.exists(directory.resolve("out")));
        }
    }
    @Test void binaryHostStreamsAndMacroExpansionUseTheRequestedWorkingDirectory() throws Exception {
        byte[] expected = {0, (byte) 255, 13, 10, (byte) 128};
        Files.write(directory.resolve("payload"), expected);
        Files.writeString(directory.resolve("name"), "\"payload\"");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        HostIO io = new HostIO(new ByteArrayInputStream(new byte[]{85}), out, err);
        try (Engine engine = new Engine(io, Map.of(), List.of(), ResourceLimits.DEFAULT, directory)) {
            String source = "(import (for (rnrs) run expand)) "
                + "(define-syntax filename (lambda (s) (syntax-case s () [(k) "
                + "(datum->syntax #'k (call-with-input-file \"name\" read))]))) "
                + "(call-with-port (standard-output-port) (lambda (out) "
                + "(put-bytevector out (call-with-port (open-file-input-port (filename)) get-bytevector-all)))) "
                + "(put-u8 (standard-error-port) (get-u8 (standard-input-port)))";
            engine.evaluate("binary-host.ss", source);
        }
        assertArrayEquals(expected, out.toByteArray());
        assertArrayEquals(new byte[]{85}, err.toByteArray());
    }
    @Test void archiveWorkingDirectoryResolvesReadsWritesAndMissingNamesAcrossPhases() throws Exception {
        URI archive = URI.create("jar:" + directory.resolve("resources.zip").toUri());
        try (FileSystem fs = FileSystems.newFileSystem(archive, Map.of("create", "true"))) {
            Path root = Files.createDirectory(fs.getPath("/project"));
            Files.writeString(root.resolve("input"), "41");
            try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), ResourceLimits.DEFAULT, root)) {
                String source = "(import (rnrs) (rnrs eval)) "
                    + "(define-syntax load-input (lambda (s) (syntax-case s () ((k) "
                    + "(datum->syntax #'k (call-with-input-file \"input\" read)))))) "
                    + "(call-with-output-file \"sum\" (lambda (p) (write (+ 1 (load-input)) p))) "
                    + "(list (call-with-input-file \"/project/sum\" read) "
                    + "(eval '(file-exists? \"sum\") (environment '(rnrs))) "
                    + "(guard (c ((i/o-file-does-not-exist-error? c) (i/o-error-filename c))) "
                    + "(open-input-file \"absent\")))";
                assertEquals("(42 #t \"absent\")", Engine.write(engine.evaluate("archive.ss", source).value));
            }
        }
        try (FileSystem fs = FileSystems.newFileSystem(archive, Map.of())) {
            assertEquals("42", Files.readString(fs.getPath("/project/sum")));
        }
    }
    @Test void zipOutputAndDuplexPreserveExistingBytesWithNoTruncate() throws Exception {
        URI archive = URI.create("jar:" + directory.resolve("update.zip").toUri());
        try (FileSystem fs = FileSystems.newFileSystem(archive, Map.of("create", "true"));
             Engine engine = new Engine(text -> {}, Map.of(), List.of(), ResourceLimits.DEFAULT, fs.getPath("/"))) {
            for (String direction : List.of("output", "input/output")) {
                String file = direction.equals("output") ? "out" : "duplex";
                Files.writeString(fs.getPath("/" + file), "file");
                String program = "(import (rnrs)) (define p (open-file-" + direction + "-port \"" + file
                    + "\" (file-options no-create no-truncate))) "
                    + "(set-port-position! p 1) (put-u8 p 65) (close-port p) "
                    + "(call-with-input-file \"" + file + "\" get-string-all)";
                assertEquals("\"fAle\"", Engine.write(engine.evaluate("update.ss", program).value));
            }
        }
        try (FileSystem fs = FileSystems.newFileSystem(archive, Map.of())) {
            assertEquals("fAle", Files.readString(fs.getPath("/out")));
            assertEquals("fAle", Files.readString(fs.getPath("/duplex")));
        }
    }
    @Test void fileAndProgramProceduresCheckEveryPublicCallShape() {
        for (String form : List.of("(file-exists?)", "(file-exists? #f #f)", "(file-exists? #f)", "(file-exists? 'x)",
                "(delete-file)", "(delete-file #f #f)", "(delete-file #f)", "(delete-file 'x)",
                "(command-line #f)", "(exit #t #f)"))
            assertEquals("#t", eval("(guard (c ((assertion-violation? c) #t) (else #f)) " + form + " #f)"), form);
    }
    @Test void fileExistenceAndDeletionPreserveTheActualFilenameCondition() throws Exception {
        Path file = directory.resolve("name with spaces.txt"); Files.writeString(file, "payload");
        String name = new Value.Str(file.toString(), false).toString();
        assertEquals("(#t #f #t)", eval("(list (file-exists? " + name + ") (begin (delete-file " + name + ") "
            + "(file-exists? " + name + ")) (guard (c ((i/o-file-does-not-exist-error? c) "
            + "(string=? (i/o-error-filename c) " + name + ")) (else #f)) (delete-file " + name + ") #f))"));
        assertFalse(Files.exists(file));
    }
    @Test void aDirectorySuffixCannotOpenTruncateCreateOrDeleteARegularFile() throws Exception {
        Path file = Files.writeString(directory.resolve("data"), "keep");
        String qualified = new Value.Str(file + "//", false).toString();
        String missing = new Value.Str(directory.resolve("new") + "/", false).toString();
        assertEquals("#f", eval("(file-exists? " + qualified + ")"));
        assertEquals("#f", eval("(file-exists? \"\")"));
        for (String form : List.of("(open-input-file " + qualified + ")",
                "(open-file-output-port " + qualified + " (file-options no-fail))",
                "(open-file-input/output-port " + qualified + " (file-options no-create))",
                "(delete-file " + qualified + ")"))
            assertEquals(qualified, eval("(guard (c ((i/o-filename-error? c) (i/o-error-filename c))) "
                + form + " #f)"), form);
        assertEquals(missing, eval("(guard (c ((i/o-filename-error? c) (i/o-error-filename c))) "
            + "(open-output-file " + missing + ") #f)"));
        assertEquals("keep", Files.readString(file));
        assertFalse(Files.exists(directory.resolve("new")));
    }
    @Test void aNonDirectoryPrefixMakesTheWholeNameAbsent() throws Exception {
        Path file = Files.writeString(directory.resolve("regular"), "kept");
        Path alias = Files.createSymbolicLink(directory.resolve("alias"), file);
        for (Path prefix : List.of(file, alias)) {
            for (String suffix : List.of("/child", "/child/grandchild", "/.", "/../", "/../regular")) {
                String name = new Value.Str(prefix + suffix, false).toString();
                assertEquals("#f", eval("(file-exists? " + name + ")"), name);
            }
        }
        Path child = Files.createDirectory(directory.resolve("dir"));
        Path link = Files.createSymbolicLink(directory.resolve("dirlink"), child);
        String valid = new Value.Str(link + "/../regular", false).toString();
        assertEquals("#t", eval("(file-exists? " + valid + ")"));
        assertEquals("kept", Files.readString(file));
    }
    @Test void aDirectorySuffixFollowsLinksForLookupAndPreservesThemDuringDeletion() throws Exception {
        Path target = Files.createDirectory(directory.resolve("target"));
        Path link = Files.createSymbolicLink(directory.resolve("link"), target);
        String qualified = new Value.Str(link + "/", false).toString();
        assertEquals("#t", eval("(file-exists? " + qualified + ")"));
        assertEquals(qualified, eval("(guard (c ((i/o-filename-error? c) (i/o-error-filename c))) "
            + "(delete-file " + qualified + ") #f)"));
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.isDirectory(target));
        try (var parent = Files.newDirectoryStream(directory)) {
            if (parent instanceof java.nio.file.SecureDirectoryStream) {
                String actual = new Value.Str(target + "/", false).toString();
                assertEquals("#f", eval("(delete-file " + actual + ") (file-exists? " + actual + ")"));
            }
        }
    }
    @Test void blockedFileOperationsReportAbsenceAndKeepTheCallersFilename() throws Exception {
        Files.writeString(directory.resolve("file"), "keep");
        Files.createSymbolicLink(directory.resolve("alias"), Path.of("file"));
        Files.createSymbolicLink(directory.resolve("cycle"), Path.of("cycle"));
        try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), ResourceLimits.DEFAULT, directory)) {
            String source = "(import (rnrs)) "
                + "(define (check op name) (guard (c ((i/o-filename-error? c) "
                + "(list (i/o-file-does-not-exist-error? c) (equal? name (i/o-error-filename c))))) "
                + "(op name) 'opened)) "
                + "(define ops (list open-input-file (lambda (n) (open-file-output-port n (file-options no-create))) "
                + "(lambda (n) (open-file-input/output-port n (file-options no-create))) delete-file)) "
                + "(list (for-all (lambda (name) (for-all (lambda (op) (equal? '(#t #t) (check op name))) ops)) "
                + "'(\"file/child\" \"file/../file\" \"alias/child/grandchild\")) "
                + "(check open-input-file \"cycle/child\"))";
            assertEquals("(#t (#f #t))", engine.evaluate("blocked-path.ss", source).value.toString());
        }
        assertEquals("keep", Files.readString(directory.resolve("file")));
        assertTrue(Files.isSymbolicLink(directory.resolve("alias")));
    }
    @Test void exitTerminatesOnlyItsOwnEvaluationAndUsesDocumentedStatusTranslation() {
        try (Engine engine = new Engine()) {
            for (String[] row : List.of(new String[]{"", "0"}, new String[]{"#t", "0"}, new String[]{"#f", "1"},
                    new String[]{"17", "17"}, new String[]{"'normal", "0"}, new String[]{"\"normal\"", "0"},
                    new String[]{"2147483648", "-2147483648"}, new String[]{"-2147483649", "2147483647"},
                    new String[]{"(+ (expt 2 80) 7)", "7"}, new String[]{"(- (+ (expt 2 80) 7))", "-7"})) {
                StringBuilder output = new StringBuilder();
                try (Engine observed = new Engine(output::append)) {
                    Engine.Result result = observed.evaluate("exit.ss", "(import (rnrs)) "
                        + "(guard (c (else (display 'caught))) (exit " + row[0] + ")) (display 'unreachable)");
                    assertEquals(Integer.valueOf(row[1]), result.exitStatus); assertEquals("", output.toString());
                    assertEquals("42", observed.evaluate("again.ss", "42").value.toString());
                }
            }
            assertEquals("#t", engine.evaluate("arguments.ss", "(import (rnrs)) "
                + "(and (pair? (command-line)) (for-all string? (command-line)))").value.toString());
        }
    }
}
