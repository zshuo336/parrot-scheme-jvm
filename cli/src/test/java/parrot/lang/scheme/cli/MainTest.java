package parrot.lang.scheme.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @TempDir Path directory;
    private final ByteArrayOutputStream output = new ByteArrayOutputStream(), errors = new ByteArrayOutputStream();
    private int run(String... args) { return Main.run(args,new PrintStream(output),new PrintStream(errors)); }
    private Path file(String name,String source) throws Exception {
        Path path = directory.resolve(name); Files.writeString(path,source,StandardCharsets.UTF_8); return path;
    }
    @Test void batchErrorsReportBoundedSchemeCallsAndExactRevisionsWithoutLocals() throws Exception {
        Path source=file("trace.ss","(import (rnrs))\n"
            +"(define (leaf private) (car 1))\n"
            +"(define (middle) (+ 1 (leaf \"do-not-print-this\")))\n"
            +"(middle)\n");
        assertEquals(1,run(source.toString()));
        String error=errors.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("源码 "+source+":2:24@sha256:"),error);
        assertTrue(error.contains("调用 #0 leaf [body] "+source+":2:24@sha256:"),error);
        assertTrue(error.contains("调用 #1 middle [body] "+source+":3:23@sha256:"),error);
        assertFalse(error.contains("do-not-print-this"),error);
        assertFalse(error.contains("parrot.lang.scheme.Engine"),error);
    }
    @Test void lexicalAndCompileErrorsAlsoIdentifySourceRevision() throws Exception {
        for(String text:new String[]{"(","(if)"}) {
            errors.reset();
            Path source=file("invalid.ss",text);
            assertEquals(1,run(source.toString()));
            assertTrue(errors.toString(StandardCharsets.UTF_8).matches("(?s).*源码 "+java.util.regex.Pattern.quote(source.toString())+":1:[0-9]+@sha256:[a-f0-9]{64}.*"));
            assertFalse(errors.toString(StandardCharsets.UTF_8).contains("调用 #"));
        }
    }
    @Test void deepErrorsKeepBoundedDiagnosticsAndReplCanRecover() throws Exception {
        String input="(let recur ((n 1000)) (if (zero? n) (car 1) (+ 1 (recur (- n 1)))))\n42\n:quit\n";
        assertEquals(1,Main.run(new String[]{"--no-prompt"},
            new java.io.ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),new PrintStream(output),new PrintStream(errors)));
        String error=errors.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("调用显示已截断"),error);
        assertEquals(64,error.lines().filter(line->line.startsWith("调用 #")).count());
        assertEquals("42\n",output.toString(StandardCharsets.UTF_8));
    }
    @Test void replCompletenessChecksCannotBypassWorkBudgetAndResetRestoresUse() {
        String input=";"+"x".repeat(25000)+"\n:reset\n42\n:quit\n";
        assertEquals(1,Main.run(new String[]{"--no-prompt","--work-budget","20000"},
            new java.io.ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),new PrintStream(output),new PrintStream(errors)));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Work budget exhausted"));
        assertEquals("会话已重置\n42\n",output.toString(StandardCharsets.UTF_8));
    }
    @Test void loadsExplicitLibrariesAndPrintsEachResultValue() throws Exception {
        Path library = file("number.sls","(library (number) (export n) (import (rnrs base)) (define n 7))");
        Path source = file("program.ss","(import (rnrs base) (number)) (values n (+ n 1))");
        assertEquals(0,run("--library",library.toString(),source.toString()));
        assertEquals("7\n8\n",output.toString(StandardCharsets.UTF_8));
        assertEquals("",errors.toString(StandardCharsets.UTF_8));
    }
    @Test void reportsUsageMissingSourcesAndMalformedUtf8() throws Exception {
        assertEquals(0,run()); assertEquals(2,run("--library")); assertEquals(2,run("--unknown"));
        assertEquals(1,run(directory.resolve("missing.ss").toString()));
        Path invalid = directory.resolve("invalid.ss"); Files.write(invalid,new byte[]{(byte)0xc0,(byte)0x80});
        assertEquals(1,run(invalid.toString()));
        assertEquals(1,run(directory.toString()));
    }
    @Test void boundsInputAndRejectsDuplicateLibraryFiles() throws Exception {
        Path large = directory.resolve("large.ss"); Files.write(large,new byte[1_048_577]);
        assertEquals(1,run(large.toString()));
        Path library = file("library.sls","(library (empty) (export) (import))");
        Path source = file("program.ss","(import (empty))");
        assertEquals(1,run("--library",library.toString(),"--library",library.toString(),source.toString()));
    }
    @Test void exitStatusStopsEvaluationAndLibraryErrorsAreVisible() throws Exception {
        Path source = file("exit.ss","(exit 7) unbound");
        assertEquals(7,run(source.toString()));
        assertEquals("",output.toString(StandardCharsets.UTF_8));
        Path bad = file("bad.ss","(import (missing))");
        assertEquals(1,run("--",bad.toString()));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("missing"));
    }
    @Test void forwardsAllArgumentsAfterProgramWithoutParsingThemAsCliOptions() throws Exception {
        Path source=file("args.ss","(import (rnrs)) (cdr (command-line))");
        assertEquals(0,run(source.toString(),"", "--library","中文","--"));
        assertEquals("(\"\" \"--library\" \"中文\" \"--\")\n",output.toString(StandardCharsets.UTF_8));
        assertEquals("",errors.toString(StandardCharsets.UTF_8));
    }
    @Test void instructionBudgetsApplyToProgramsAndInteractiveInputs() throws Exception {
        Path source=file("loop.ss","(let loop () (loop))");
        assertEquals(1,run("--instruction-budget","1000",source.toString()));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Instruction budget exhausted"));
        errors.reset(); output.reset();
        assertEquals(1,Main.run(new String[]{"--no-prompt","--instruction-budget","1000"},
            new java.io.ByteArrayInputStream("(let loop () (loop))\n:quit\n".getBytes(StandardCharsets.UTF_8)),
            new PrintStream(output),new PrintStream(errors)));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Instruction budget exhausted"));
        errors.reset(); output.reset();
        Path args=file("budget-args.ss","(cdr (command-line))");
        assertEquals(0,run("--instruction-budget","10000",args.toString(),"--instruction-budget","7"));
        assertEquals("(\"--instruction-budget\" \"7\")\n",output.toString(StandardCharsets.UTF_8));
    }
    @Test void invalidInstructionBudgetsAreUsageErrors() {
        for(String value:new String[]{"0","-1","bad","9223372036854775808"})
            assertEquals(2,run("--instruction-budget",value));
        assertEquals(2,run("--instruction-budget"));
    }
    @Test void workBudgetsApplyToScriptsAndReplWithoutConsumingProgramArguments() throws Exception {
        Path source=file("work.ss","(let loop () (loop))");
        assertEquals(1,run("--work-budget","20000",source.toString()));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Work budget exhausted"));
        errors.reset(); output.reset();
        assertEquals(1,Main.run(new String[]{"--no-prompt","--work-budget","20000"},
            new java.io.ByteArrayInputStream("(let loop () (loop))\n:quit\n".getBytes(StandardCharsets.UTF_8)),
            new PrintStream(output),new PrintStream(errors)));
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Work budget exhausted"));
        errors.reset(); output.reset();
        Path arguments=file("work-arguments.ss","(cdr (command-line))");
        assertEquals(0,run("--work-budget","100000",arguments.toString(),"--work-budget","7"));
        assertEquals("(\"--work-budget\" \"7\")\n",output.toString(StandardCharsets.UTF_8));
    }
    @Test void invalidWorkBudgetsAreUsageErrors() {
        for(String value:new String[]{"0","-1","bad","9223372036854775808"})
            assertEquals(2,run("--work-budget",value));
        assertEquals(2,run("--work-budget"));
    }
    @Test void readsInjectedStdinAndWritesExplicitErrorPortSeparately() throws Exception {
        Path source=file("stdin.ss","(import (rnrs)) (display \"warn\" (current-error-port)) (read)");
        assertEquals(0,Main.run(new String[]{source.toString()},new java.io.ByteArrayInputStream("42".getBytes(StandardCharsets.UTF_8)),
            new PrintStream(output),new PrintStream(errors)));
        assertEquals("42\n",output.toString(StandardCharsets.UTF_8)); assertEquals("warn",errors.toString(StandardCharsets.UTF_8));
    }
    @Test void printStreamFailuresNeverBecomeSuccessfulProcessStatuses() throws Exception {
        java.io.OutputStream broken=new java.io.OutputStream() {
            public void write(int unit) throws java.io.IOException { throw new java.io.IOException("pipe closed"); }
        };
        for(String code:new String[]{"42", "(display \"x\")"}) {
            Path source=file("broken.ss",code);
            assertEquals(1,Main.run(new String[]{source.toString()},new PrintStream(broken),new PrintStream(errors)));
        }
    }
    @Test void batchMacroErrorsIdentifyBothTheLibraryDefinitionAndClientCall() throws Exception {
        Path library=file("origin.sls","(library (origin) (export fail) (import (rnrs)) "
            +"(define-syntax fail (syntax-rules () ((_) (car 1)))))");
        Path source=file("client.ss","(import (rnrs) (origin)) (fail)");
        assertEquals(1,run("--library",library.toString(),source.toString()));
        String error=errors.toString(StandardCharsets.UTF_8);
        assertTrue(error.contains("Expected pair"),error);
        assertTrue(error.contains("展开 fail 调用 "+source+":1:26@sha256:"),error);
        assertTrue(error.contains("定义 "+library.toRealPath()+":1:"),error);
        assertEquals("",output.toString(StandardCharsets.UTF_8));
    }
}
