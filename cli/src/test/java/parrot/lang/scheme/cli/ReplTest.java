package parrot.lang.scheme.cli;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ReplTest {
    @TempDir Path directory;
    private final ByteArrayOutputStream output=new ByteArrayOutputStream(), errors=new ByteArrayOutputStream();
    private int run(String source) {
        return Main.run(new String[]{"--no-prompt"},new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
            new PrintStream(output),new PrintStream(errors));
    }
    private String out() { return output.toString(StandardCharsets.UTF_8); }
    private String err() { return errors.toString(StandardCharsets.UTF_8); }
    @Test void multilineDefinitionsUnicodeValuesAndReadShareOneInputPort() {
        assertEquals(0,run("(define (sum x)\n (+ x 2))\n(sum 40)\n(values 1 2)\n(read)\n你好\n(sum 3)\n"));
        assertEquals("42\n1\n2\n你好\n5\n",out()); assertEquals("",err());
    }
    @Test void colonInsideMultilineStringRemainsSourceAndAbortCanDiscardInput() {
        assertEquals(0,run("\"abc\n:literal\"\n(\n:abort\n(+ 1 2)\n"));
        assertEquals("\"abc\\n:literal\"\n3\n",out()); assertEquals("",err());
    }
    @Test void malformedHexEscapeDoesNotSwallowTheFollowingCommand() {
        assertEquals(1,run("\"\\xG\n(+ 40 2)\n:quit\n"));
        assertTrue(err().contains("Invalid Unicode escape"), err());
        assertEquals("42\n",out());
    }
    @Test void errorsRecoverAndBatchExitIndicatesFailure() {
        assertEquals(1,run("(define x 9)\n(car 1)\n:error\nx\n(]\n(+ x 1)\n"));
        assertTrue(err().contains("Expected pair")); assertTrue(err().contains("Mismatched"));
        assertTrue(out().endsWith("9\n10\n")); assertTrue(out().contains("#0"));
    }
    @Test void debuggingInspectsLocalsAndCanContinueAfterInvalidFrameSelection() {
        assertEquals(1,run("(define (f x) (+ x 1))\n:break f\n(f 41)\n:istep\n:frame 99\n:locals\n:print x\n:inspect x\n:bt\n:source\n:bytecode f\n:state\n:continue\n"));
        assertTrue(out().contains("x = 41")); assertTrue(out().contains("value: #1 Int 41"));
        assertTrue(out().contains("paused=true")); assertTrue(out().endsWith("42\n"));
        assertTrue(err().contains("没有对应调用帧"));
    }
    @Test void resetDiscardsDefinitionsAndExitReturnsRequestedStatus() {
        assertEquals(7,run("(define x 1)\n:reset\nx\n(exit 7)\n(display \"never\")\n"));
        assertTrue(err().contains("Unbound")); assertFalse(out().contains("never"));
    }
    @Test void incompleteEofIsFailureAndExplicitCancelAllowsFurtherEvaluation() {
        assertEquals(1,run(":debug (let loop () (loop))\n:cancel\n(+ 2 3)\n(\n"));
        assertTrue(err().contains("cancelled")); assertTrue(err().contains("尚未闭合"));
        assertTrue(out().endsWith("5\n"));
    }
    @Test void liveClosureSourceRemainsAvailableAfterMoreThan256Inputs() {
        String input="(define (f x) (+ x 1))\n"+"(values)\n".repeat(260)
            +":break f\n(f 41)\n:istep\n:source\n:continue\n";
        assertEquals(0,run(input),err());
        assertTrue(out().contains("> 1 (define (f x) (+ x 1))"),out());
        assertTrue(out().endsWith("42\n")); assertEquals("",err());
    }
    @Test void resettingTheSessionDoesNotHideTheDefiningLibrarySourceOfAMacroFailure() {
        String library="(library (origin) (export fail) (import (rnrs)) "
            +"(define-syntax fail (identifier-syntax (car 1))))";
        String input=":reset\n(import (origin))\nfail\n:source\n";
        try(Repl repl=new Repl(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(output),new PrintStream(errors),Map.of("origin.sls",library),false)) {
            assertEquals(1,repl.run());
        }
        assertTrue(err().contains("Expected pair"),err());
        assertTrue(out().contains("> 1 "+library),out());
        assertFalse(err().contains("此位置没有完整源码修订"),err());
    }
    @Test void sourceCommandUsesTheSamePhysicalLineEndingsAsTheReader() throws Exception {
        for(String ending:new String[]{"\n","\r","\r\n","\u0085","\r\u0085","\u2028"}) {
            output.reset(); errors.reset();
            Path path=directory.resolve("line-endings.ss");
            Files.writeString(path,"; before"+ending+"(define (f x)"+ending+" (+ x 1))");
            assertEquals(0,run(":load "+path+"\n:break f\n(f 41)\n:istep\n:source\n:continue\n"),err());
            assertTrue(out().contains("> 3  (+ x 1))"),out());
            assertTrue(out().endsWith("42\n")); assertEquals("",err());
        }
    }
    @Test void macroFailuresShowExpansionSourcesAndTheReplCanInspectThem() {
        String definition="(define-syntax bad (syntax-rules () ((_) (car 1))))";
        assertEquals(1,run(definition+"\n(bad)\n:expansion\n:source\n(+ 1 2)\n"));
        assertTrue(err().contains("Expected pair"),err());
        assertTrue(err().contains("展开 bad 调用 <repl-2>:1:1@sha256:"),err());
        assertTrue(err().contains("定义 <repl-1>:1:"),err());
        assertTrue(out().contains("展开 bad 调用 <repl-2>:1:1@sha256:"),out());
        assertTrue(out().contains("> 1 "+definition),out()); assertTrue(out().endsWith("3\n"),out());
    }
}
