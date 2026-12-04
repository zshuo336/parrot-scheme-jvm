package parrot.lang.scheme;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DuplexPortTest {
    @TempDir Path directory;

    private String evaluate(String program) {
        try(Engine engine=new Engine()) {
            return engine.evaluate("duplex.ss","(import (rnrs) (rnrs mutable-strings)) "+program).value.toString();
        }
    }

    private void checkFile(byte[] input,String codec,String actions,String result,byte[] expected) throws Exception {
        Path file=directory.resolve("data");
        for(boolean callback:new boolean[]{false,true}) {
            Files.write(file,input);
            String path=new Value.Str(file.toString(),false).toString();
            String binary=callback ? "(make-custom-binary-input/output-port \"duplex\" "
                +"(lambda (b s n) (let ((k (get-bytevector-n! raw b s n))) (if (eof-object? k) 0 k))) "
                +"(lambda (b s n) (put-bytevector raw b s n) n) "
                +"(lambda () (port-position raw)) (lambda (i) (set-port-position! raw i)) (lambda () (close-port raw)))" : "raw";
            String setup="(define raw (open-file-input/output-port "+path+" (file-options no-create no-truncate) 'none #f)) "
                +"(define p (transcoded-port "+binary+" (make-transcoder ("+codec+"-codec) 'lf 'raise))) ";
            assertEquals(result,evaluate(setup+actions),"callback="+callback);
            assertArrayEquals(expected,Files.readAllBytes(file),"callback="+callback);
        }
    }

    @Test void rewritingAtPeekOverwritesTheFirstCharacterAndInvalidatesCachedInput() throws Exception {
        checkFile(new byte[]{65,66,67},"utf-8","(lookahead-char p) (lookahead-char p) (put-string p \"XY\") (char->integer (get-char p))",
            "67",new byte[]{88,89,67});
    }
    @Test void loneCrAndCombinedNewlineHaveDifferentByteBoundaries() throws Exception {
        String action="(get-char p) (put-char p #\\X) (char->integer (get-char p))";
        checkFile(new byte[]{13,65,66},"utf-8",action,"66",new byte[]{13,88,66});
        checkFile(new byte[]{13,10,65,66},"utf-8",action,"66",new byte[]{13,10,88,66});
    }
    @Test void multibytePeekAndUtf16DirectionChangesPreserveByteOrder() throws Exception {
        checkFile("😀AB".getBytes(java.nio.charset.StandardCharsets.UTF_8),"utf-8",
            "(lookahead-char p) (put-char p #\\x1f601) (char->integer (get-char p))","65",
            "😁AB".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        checkFile(new byte[]{-1,-2,65,0,66,0,67,0},"utf-16",
            "(get-char p) (lookahead-char p) (put-char p #\\X) (char->integer (get-char p))",
            "67",new byte[]{-1,-2,65,0,88,0,67,0});
    }
    @Test void aFailedEncodeDoesNotMoveTheReadPosition() throws Exception {
        checkFile(new byte[]{65,66},"latin-1",
            "(lookahead-char p) (guard (c ((i/o-encoding-error? c) #t)) (put-char p #\\x1f600)) "
                +"(char->integer (get-char p))","65",new byte[]{65,66});
    }
    @Test void aSavedTextCookieRestoresThePositionAfterAnOverwrite() {
        String script="(define data (string-copy \"abc\")) (define cursor 0) "
            +"(define p (make-custom-textual-input/output-port \"text\" "
            +"(lambda (b s n) (if (= cursor 3) 0 (begin (string-set! b s (string-ref data cursor)) "
            +"(set! cursor (+ cursor 1)) 1))) "
            +"(lambda (b s n) (string-set! data cursor (string-ref b s)) (set! cursor (+ cursor 1)) 1) "
            +"(lambda () (vector cursor)) (lambda (v) (set! cursor (vector-ref v 0))) #f)) "
            +"(lookahead-char p) (let ((mark (port-position p))) (put-string p \"XY\") "
            +"(set-port-position! p mark) (list data (get-string-n p 3)))";
        assertEquals("(\"XYc\" \"XYc\")",evaluate(script));
    }

    @Test void seekingToTheFormerEndReadsTheTextAppendedSinceLookahead() throws Exception {
        Path file = Files.createFile(directory.resolve("growing"));
        String path = new Value.Str(file.toString(), false).toString();
        String program = "(define raw (open-file-input/output-port " + path
            + " (file-options no-truncate no-create) 'none #f)) "
            + "(define p (make-custom-textual-input/output-port \"ascii\" "
            + "(lambda (buf s n) (let ((c (get-u8 raw))) (if (eof-object? c) 0 "
            + "(begin (string-set! buf s (integer->char c)) 1)))) "
            + "(lambda (buf s n) (put-u8 raw (char->integer (string-ref buf s))) 1) "
            + "(lambda () (vector (port-position raw))) "
            + "(lambda (mark) (set-port-position! raw (vector-ref mark 0))) "
            + "(lambda () (close-port raw)))) "
            + "(let* ((empty? (port-eof? p)) (mark (port-position p))) "
            + "(put-char p #\\A) (put-string p \"BC\") (flush-output-port p) "
            + "(set-port-position! p mark) "
            + "(let* ((first (get-char p)) (tail (get-string-all p))) "
            + "(set-port-position! p mark) "
            + "(let ((whole (get-string-all p))) (close-port p) (list empty? first tail whole))))";
        assertEquals("(#t #\\x41 \"BC\" \"ABC\")", evaluate(program));
        assertArrayEquals(new byte[]{65, 66, 67}, Files.readAllBytes(file));
    }
}
