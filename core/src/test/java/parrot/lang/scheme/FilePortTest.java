package parrot.lang.scheme;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FilePortTest {
    @TempDir Path directory;
    private String path(String name) { return new Value.Str(directory.resolve(name).toString(),false).toString(); }
    private String eval(String source) { return new Engine().evaluate("files.ss","(import (rnrs)) "+source).value.toString(); }

    @Test void defaultOutputCreatesExclusivelyAndNeverTruncatesAnExistingFile() throws Exception {
        String filename=path("new");
        assertEquals("#t",eval("(define p (open-file-output-port "+filename+")) (put-u8 p 65) (close-port p) (file-exists? "+filename+")"));
        assertEquals("(#t #t)",eval("(guard (c ((i/o-file-already-exists-error? c) "
            + "(list (i/o-error? c) (string=? (i/o-error-filename c) "+filename+")))) (open-output-file "+filename+"))"));
        assertArrayEquals(new byte[]{65},Files.readAllBytes(directory.resolve("new")));
    }
    @Test void outputOptionsCoverEveryCombinationForExistingAndMissingFiles() throws Exception {
        for(int bits=0;bits<8;bits++)for(boolean exists:new boolean[]{false,true}) {
            String name="options-"+bits+"-"+exists, filename=path(name);
            if(exists)Files.write(directory.resolve(name),new byte[]{65,66,67});
            boolean noCreate=(bits&1)!=0, noFail=(bits&2)!=0, noTruncate=(bits&4)!=0;
            String options="(file-options"+(noCreate ? " no-create" : "")+(noFail ? " no-fail" : "")+(noTruncate ? " no-truncate" : "")+")";
            String open="(open-file-output-port "+filename+" "+options+")";
            if(noCreate&&!exists)assertEquals("#t",eval("(guard (c ((i/o-file-does-not-exist-error? c) #t)) "+open+")"));
            else if(exists&&!noCreate&&!noFail)assertEquals("#t",eval("(guard (c ((i/o-file-already-exists-error? c) #t)) "+open+")"));
            else {
                assertEquals("0",eval("(define p "+open+") (put-u8 p 90) (set-port-position! p 0) (port-position p)"));
                assertArrayEquals(exists&&noTruncate ? new byte[]{90,66,67} : new byte[]{90},Files.readAllBytes(directory.resolve(name)));
            }
        }
    }
    @Test void inputOptionsDoNotCreateOrTruncateAndMissingConditionsCarryTheFilename() throws Exception {
        Files.write(directory.resolve("input"),new byte[]{1,2}); String filename=path("input");
        assertEquals("#vu8(1 2)",eval("(get-bytevector-all (open-file-input-port "+filename+" (file-options no-fail)))"));
        assertArrayEquals(new byte[]{1,2},Files.readAllBytes(directory.resolve("input")));
        assertEquals("#t",eval("(guard (c ((i/o-file-does-not-exist-error? c) "
            + "(string=? (i/o-error-filename c) "+path("absent")+"))) (open-file-input-port "+path("absent")+" (file-options no-fail)))"));
        assertFalse(Files.exists(directory.resolve("absent")));
    }
    @Test void bidirectionalBinaryPortsSharePositionsAndOverwriteWithoutAppending() throws Exception {
        Files.write(directory.resolve("duplex"),new byte[]{1,2,3});
        assertEquals("(#t #t #t #t 0 1 1 1 9 3 #t)",eval("(define p (open-file-input/output-port "+path("duplex")
            + " (file-options no-create no-truncate) (buffer-mode none))) "
            + "(list (binary-port? p) (input-port? p) (output-port? p) (port-has-set-port-position!? p) "
            + "(port-position p) (lookahead-u8 p) (get-u8 p) (port-position p) "
            + "(begin (put-u8 p 9) (set-port-position! p 1) (get-u8 p)) (get-u8 p) (eof-object? (get-u8 p)))"));
        assertArrayEquals(new byte[]{1,9,3},Files.readAllBytes(directory.resolve("duplex")));
    }
    @Test void seekUsesLongOffsetsAndRejectsUnrepresentablePositionsWithoutMoving() throws Exception {
        assertEquals("(2147483648 1000000000000000000000000000000 2147483648)",eval(
            "(define p (open-file-output-port "+path("seek")+")) (set-port-position! p 2147483648) "
            + "(list (port-position p) (guard (c ((i/o-invalid-position-error? c) (i/o-error-position c))) "
            + "(set-port-position! p 1000000000000000000000000000000)) (port-position p))"));
        assertEquals(0,Files.size(directory.resolve("seek")));
    }
    @Test void textFilesStreamUnicodeDatumsAndCrLfWithTheRequestedTranscoder() throws Exception {
        String filename=path("text");
        assertEquals("(#t block)",eval("(define p (open-file-output-port "+filename+" (file-options) (buffer-mode block) "
            + "(make-transcoder (utf-16-codec) (eol-style crlf)))) (put-string p \"A\\x1f600;\\n\") (put-datum p '(1 2)) "
            + "(flush-output-port p) (list (textual-port? p) (output-port-buffer-mode p))"));
        assertEquals("(\"A😀\" (1 2) #t)",eval("(define p (open-file-input-port "+filename+" (file-options no-truncate) (buffer-mode none) "
            + "(make-transcoder (utf-16-codec)))) (list (get-line p) (read p) (eof-object? (get-char p)))"));
        assertArrayEquals("\ufeffA😀\r\n(1 2)".getBytes(StandardCharsets.UTF_16BE),Files.readAllBytes(directory.resolve("text")));
    }
    @Test void fileDecodingIsLazyAndReportsTheTextualPort() throws Exception {
        Files.write(directory.resolve("invalid"),new byte[]{65,(byte)255,66});
        assertEquals("(#\\x41 #t #\\x42)",eval("(define p (open-file-input-port "+path("invalid")+" (file-options) (buffer-mode none) "
            + "(make-transcoder (utf-8-codec) (eol-style none) (error-handling-mode raise)))) "
            + "(list (get-char p) (guard (c ((i/o-decoding-error? c) (eq? p (i/o-error-port c)))) (get-char p)) (get-char p))"));
    }
    @Test void fileTranscodingTransfersOwnershipAndClosingTheOldHandleIsHarmless() throws Exception {
        assertEquals("#t",eval("(define raw (open-file-output-port "+path("transfer")+")) "
            + "(define text (transcoded-port raw (native-transcoder))) (close-port raw) (display \"ok\" text) (close-port text) "
            + "(guard (c ((assertion-violation? c) #t)) (put-u8 raw 1))"));
        assertEquals("ok",Files.readString(directory.resolve("transfer")));
    }
    @Test void simpleWrappersPreserveValuesAndCloseOnlyWhenTheCallbackReturns() throws Exception {
        assertEquals("(7 8 #t)",eval("(define saved #f) (let-values (((x y) (call-with-output-file "+path("call")
            + " (lambda (p) (set! saved p) (display \"ok\" p) (values 7 8))))) "
            + "(list x y (guard (c ((assertion-violation? c) #t)) (display \"bad\" saved))))"));
        assertEquals("ok",Files.readString(directory.resolve("call")));
        assertEquals("#\\x6f",eval("(define saved #f) (call/cc (lambda (leave) (call-with-input-file "+path("call")
            + " (lambda (p) (set! saved p) (leave #f))))) (get-char saved)"));
    }
    @Test void dynamicDefaultPortsRestoreAfterNormalReturnExceptionAndEscape() throws Exception {
        Files.writeString(directory.resolve("first"),"1 2"); Files.writeString(directory.resolve("second"),"3");
        assertEquals("(1 3 2 #t #t #t)",eval("(define original (current-input-port)) (define result "
            + "(with-input-from-file "+path("first")+" (lambda () (list (read) "
            + "(with-input-from-file "+path("second")+" (lambda () (read))) (read))))) "
            + "(append result (list (eq? original (current-input-port)) "
            + "(begin (guard (c (else #t)) (with-input-from-file "+path("first")+" (lambda () (error 'test \"fail\")))) "
            + "(eq? original (current-input-port))) (begin (call/cc (lambda (escape) "
            + "(with-input-from-file "+path("first")+" (lambda () (escape #f))))) (eq? original (current-input-port)))))"));
    }
    @Test void escapedFileExtentCanBeReenteredBeforeItHasReturned() throws Exception {
        Files.writeString(directory.resolve("resume"),"AB");
        assertEquals("(#\\x41 #\\x42 #t)",eval("(define original (current-input-port)) (define resume #f) (define first #f) (define second #f) "
            + "(define phase 0) (let ((done (call/cc (lambda (escape) (with-input-from-file "+path("resume")+" (lambda () "
            + "(set! first (read-char)) (call/cc (lambda (k) (set! resume k) (escape #f))) (set! second (read-char)))))))) "
            + "(if (= phase 0) (begin (set! phase 1) (resume #t)) (list first second (eq? original (current-input-port)))))"));
    }
    @Test void outputRedirectionRestoresHostSinkAndAllReturnedValues() throws Exception {
        StringBuilder host=new StringBuilder();
        assertEquals("(4 5 #t)",new Engine(host::append).evaluate("redirect","(import (rnrs)) "
            + "(define original (current-output-port)) (let-values (((x y) (with-output-to-file "+path("redirect")
            + " (lambda () (display \"file\") (newline) (values 4 5))))) "
            + "(display \"host\") (list x y (eq? original (current-output-port))))").value.toString());
        assertEquals("host",host.toString()); assertEquals("file\n",Files.readString(directory.resolve("redirect")));
    }
    @Test void redirectionRestoresAClosedOuterPortAndPreservesMultipleValues() {
        assertEquals("((17 42) #t #t)",eval("(with-output-to-file "+path("outer")+" (lambda () "
            +"(let* ((outer (current-output-port)) (v (call-with-values (lambda () (with-output-to-file "
            +path("inner")+" (lambda () (close-port outer) (values 17 42)))) list))) "
            +"(list v (eq? outer (current-output-port)) "
            +"(guard (c ((assertion-violation? c) #t)) (display \"closed\") #f)))))"));
    }
    @Test void inputRedirectionRestoresAClosedOuterPortWhenAnExceptionEscapes() throws Exception {
        Files.writeString(directory.resolve("input"),"A");
        String file=path("input");
        assertEquals("(#t #t #t)",eval("(with-input-from-file "+file+" (lambda () "
            +"(let* ((outer (current-input-port)) (marker (list 'original)) "
            +"(seen (guard (c (else c)) (with-input-from-file "+file+" (lambda () "
            +"(close-port outer) (raise marker)))))) (list (eq? seen marker) (eq? outer (current-input-port)) "
            +"(guard (c ((assertion-violation? c) #t)) (read-char) #f)))))"));
    }
    @Test void validatesAllOptionalArgumentsBeforeCreatingOrTruncating() throws Exception {
        Files.writeString(directory.resolve("safe"),"safe");
        for(String args:new String[]{"(file-options no-fail) 'other", "(file-options no-fail) 'none #t", "(make-enumeration '(no-fail))"}) {
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (open-file-output-port "+path("safe")+" "+args+"))"));
            assertEquals("safe",Files.readString(directory.resolve("safe")));
        }
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (call-with-output-file "+path("not-created")+" 1))"));
        assertFalse(Files.exists(directory.resolve("not-created")));
    }
    @Test void existenceDeletionAndInvalidNamesProduceSchemeConditions() throws Exception {
        Files.writeString(directory.resolve("delete"),"x");
        assertEquals("(#t #f #t)",eval("(list (file-exists? "+path("delete")+") (begin (delete-file "+path("delete")+") "
            + "(file-exists? "+path("delete")+")) (guard (c ((i/o-file-does-not-exist-error? c) #t)) (delete-file "+path("delete")+")))"));
        assertEquals("#t",eval("(guard (c ((i/o-filename-error? c) #t)) (open-input-file \"bad\\x0;name\"))"));
    }
    @Test void evaluationOwnsTheNativeHandleEvenWhenTheSchemePortIsReturned() throws Exception {
        Files.writeString(directory.resolve("owned"),"x");
        Ports.Port p=(Ports.Port)new Engine().evaluate("owned","(import (rnrs)) (open-file-input-port "+path("owned")+")").value;
        assertEquals("i/o",assertThrows(Source.Error.class,()->p.take(new Source.Span("test",0,0,1,1))).code);
        String source="(import (rnrs)) (define p (open-file-output-port "+path("budget")+")) (put-u8 p 65) (let loop () (loop))";
        assertEquals("resource",assertThrows(Source.Error.class,()->new Engine().evaluate("budget",source,20000,new AtomicBoolean())).code);
        assertEquals("A",Files.readString(directory.resolve("budget")));
        eval("(delete-file "+path("budget")+")");
    }
    @Test void explicitCloseReleasesCapacityAndUnclosedPortsHitTheDescriptorBudget() {
        assertEquals("300",eval("(let loop ((n 0)) (if (= n 300) n (begin "
            + "(close-port (open-file-output-port "+path("limit")+" (file-options no-fail))) (loop (+ n 1)))))"));
        Source.Error failure=assertThrows(Source.Error.class,()->eval("(let loop () "
            + "(open-file-output-port "+path("limit")+" (file-options no-fail)) (loop))"));
        assertEquals("restriction",failure.code); assertTrue(failure.getMessage().contains("Open file port limit"));
        assertEquals("#f",eval("(delete-file "+path("limit")+") (file-exists? "+path("limit")+")"));
    }
}
