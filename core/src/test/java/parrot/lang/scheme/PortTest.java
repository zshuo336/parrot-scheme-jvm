package parrot.lang.scheme;

import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PortTest {
    private static final String IMPORTS="(import (rnrs) (rnrs mutable-pairs) (rnrs mutable-strings)) ";
    private String eval(String code) { return new Engine().evaluate("ports.ss",IMPORTS+code).value.toString(); }
    private void error(String expected,String code) {
        assertEquals(expected,assertThrows(Source.Error.class,()->eval(code)).code);
    }
    @Test void stringPortsCountScalarsAndLookaheadDoesNotConsume() {
        assertEquals("(0 #\\x1f600 #\\x1f600 1 #\\x41 2 #t #t)",eval(
            "(define p (open-string-input-port \"\\x1f600;A\")) "
            + "(list (port-position p) (lookahead-char p) (get-char p) (port-position p) "
            + "(read-char p) (port-position p) (eof-object? (peek-char p)) (port-eof? p))"));
        assertEquals("#\\x1f600",eval("(define p (open-string-input-port \"A\\x1f600;\")) (set-port-position! p 1) (get-char p)"));
    }
    @Test void datumReadsConsumeExactlyOneDatumAndShareCharacterPosition() {
        assertEquals("((a . b) #\\x20 #(1 2) 3+4i #t)",eval(
            "(define p (open-string-input-port \"#;ignored (a . b) #(1 2) 3+4i #|done|#\")) "
            + "(list (read p) (get-char p) (get-datum p) (read p) (eof-object? (get-datum p)))"));
        assertEquals("(12 34)",eval("(define p (open-string-input-port \"12 34\")) (list (get-datum p) (get-datum p))"));
    }
    @Test void readDataAreMutableWhileQuotedDataRemainImmutable() {
        assertEquals("(9 . 2)",eval("(define p (open-string-input-port \"(1 . 2)\")) (define x (read p)) (set-car! x 9) x"));
        assertEquals("#(#vu8(9) \"z\")",eval("(define x (get-datum (open-string-input-port \"#(#vu8(1) \\\"a\\\")\"))) "
            + "(bytevector-u8-set! (vector-ref x 0) 0 9) (string-set! (vector-ref x 1) 0 #\\z) x"));
        error("assertion","(set-car! '(1) 9)");
    }
    @Test void malformedDatumRaisesLexicalConditionWithinTheVm() {
        assertEquals("#t",eval("(guard (c ((lexical-violation? c) #t)) (read (open-string-input-port \"(\")))"));
        assertEquals("#t",eval("(guard (c ((lexical-violation? c) #t)) (read (open-string-input-port \"#;\")))"));
        assertEquals("(#t #t #t)",eval("(define p (open-string-input-port \"(\")) "
            + "(guard (c ((lexical-violation? c) (list (i/o-read-error? c) (i/o-error? c) (eq? p (i/o-error-port c))))) (get-datum p))"));
    }
    @Test void extractionClearsContentsAndResetsPositionIncludingAfterClose() {
        assertEquals("(\"aZc\" 0 \"\" \"new\")",eval(
            "(let-values (((p extract) (open-string-output-port))) (put-string p \"abc\") (set-port-position! p 1) "
            + "(put-char p #\\Z) (let ((first (extract))) (list first (port-position p) (extract) "
            + "(begin (display \"new\" p) (close-port p) (extract)))))"));
        error("assertion","(let-values (((p extract) (open-string-output-port))) (close-port p) (put-char p #\\a))");
    }
    @Test void bytevectorPortsReadWriteSlicesAndPartialBuffers() {
        assertEquals("(#vu8(2 3 255) #vu8())",eval("(let-values (((p extract) (open-bytevector-output-port))) "
            + "(put-bytevector p #vu8(1 2 3 4) 1 2) (put-u8 p 255) (list (extract) (extract)))"));
        assertEquals("(2 #vu8(0 2 3 0) #t 0 #vu8())",eval(
            "(define p (open-bytevector-input-port #vu8(2 3))) (define b (make-bytevector 4 0)) "
            + "(list (get-bytevector-n! p b 1 3) b (eof-object? (get-bytevector-n! p b 0 1)) "
            + "(get-bytevector-n! p b 0 0) (get-bytevector-n p 0))"));
    }
    @Test void stringBuffersAndLinesHandleEmptyAndPartialReads() {
        assertEquals("(2 \".AB.\" #t 0 \"\")",eval(
            "(define p (open-string-input-port \"AB\")) (define target (make-string 4 #\\.)) "
            + "(list (get-string-n! p target 1 3) target (eof-object? (get-string-n! p target 0 1)) "
            + "(get-string-n! p target 0 0) (get-string-n p 0))"));
        assertEquals("(\"\" \"a\" \"last\" #t)",eval("(define p (open-string-input-port \"\\na\\nlast\")) "
            + "(list (get-line p) (get-line p) (get-line p) (eof-object? (get-line p)))"));
    }
    @Test void invalidDirectionsRangesAndImmutableBuffersFailBeforeConsumption() {
        error("assertion","(get-u8 (open-string-input-port \"a\"))");
        error("assertion","(put-char (open-string-input-port \"a\") #\\b)");
        error("assertion","(get-string-n! (open-string-input-port \"a\") \"x\" 0 0)");
        error("assertion","(get-bytevector-n! (open-bytevector-input-port #vu8(1)) #vu8(0) 0 0)");
        assertEquals("(1 #t)",eval("(define p (open-bytevector-input-port #vu8(1))) "
            + "(guard (c ((assertion-violation? c) #t)) (get-bytevector-n! p (make-bytevector 1) 2 0)) "
            + "(list (get-u8 p) (eof-object? (get-u8 p)))"));
        assertEquals("(#t 9 #t)",eval("(define p (open-string-input-port \"a\")) "
            + "(guard (c ((i/o-invalid-position-error? c) (list (eq? (i/o-error-port c) p) (i/o-error-position c) (i/o-error? c)))) "
            + "(set-port-position! p 9))"));
        assertEquals("1000000000000000000000000000000",eval("(define p (open-string-input-port \"a\")) "
            + "(guard (c ((i/o-invalid-position-error? c) (i/o-error-position c))) (set-port-position! p 1000000000000000000000000000000))"));
    }
    @Test void transcodersRoundTripUtf8AndUtf16WithBomAndScalarCharacters() {
        assertEquals("#vu8(254 255 0 65 216 61 222 0)",eval("(string->bytevector \"A\\x1f600;\" (make-transcoder (utf-16-codec) (eol-style none)))"));
        assertEquals("\"A😀\"",eval("(bytevector->string #vu8(255 254 65 0 61 216 0 222) (make-transcoder (utf-16-codec)))"));
        Random random=new Random(731);
        for(int run=0;run<50;run++) {
            StringBuilder text=new StringBuilder();
            for(int i=0;i<100;i++) { int cp; do { cp=random.nextInt(0x110000); } while(cp>=0xd800&&cp<=0xdfff); text.appendCodePoint(cp); }
            String literal=new Value.Str(text.toString(),false).toString();
            assertEquals("#t",eval("(define tx (make-transcoder ("+(run%2==0 ? "utf-8-codec" : "utf-16-codec")+") (eol-style none))) "
                + "(string=? "+literal+" (bytevector->string (string->bytevector "+literal+" tx) tx))"));
        }
    }
    @Test void eolNormalizationCoversAllStandardInputAndOutputSequences() {
        assertEquals("\"a\\nb\\nc\\nd\\ne\\nf\\ng\"",eval("(bytevector->string "
            + "(string->utf8 \"a\\r\\nb\\r\\x85;c\\rd\\x85;e\\x2028;f\\ng\") (native-transcoder))"));
        assertEquals("#vu8(65 13 133 66)",eval("(string->bytevector \"A\\nB\" (make-transcoder (latin-1-codec) (eol-style crnel)))"));
        assertEquals("\"\\r\\n\"",eval("(bytevector->string #vu8(13 10) (make-transcoder (utf-8-codec) (eol-style none)))"));
    }
    @Test void decodingErrorsAreLazyAndRetainTheActualPortCondition() {
        assertEquals("(#\\x41 #t #\\x42)",eval("(define p (open-bytevector-input-port #vu8(65 255 66) "
            + "(make-transcoder (utf-8-codec) (eol-style none) (error-handling-mode raise)))) "
            + "(list (get-char p) (guard (c ((i/o-decoding-error? c) (eq? (i/o-error-port c) p))) (get-char p)) (get-char p))"));
        assertEquals("\"A�B\"",eval("(bytevector->string #vu8(65 255 66) (native-transcoder))"));
        assertEquals("\"AB\"",eval("(bytevector->string #vu8(65 255 66) "
            + "(make-transcoder (utf-8-codec) (eol-style none) (error-handling-mode ignore)))"));
        assertEquals("\"�\"",eval("(bytevector->string #vu8(240 159) (native-transcoder))"));
    }
    @Test void lineNormalizationReturnsAValidCrBeforeReportingTheFollowingBadByte() {
        assertEquals("(#\\xa #t #\\x42)",eval("(define p (open-bytevector-input-port #vu8(13 255 66) "
            + "(make-transcoder (utf-8-codec) (eol-style lf) (error-handling-mode raise)))) "
            + "(list (get-char p) (guard (c ((i/o-decoding-error? c) #t)) (get-char p)) (get-char p))"));
    }
    @Test void latin1EncodingHonorsAllErrorModesAndReportsTheCharacter() {
        assertEquals("#vu8(65 63 66)",eval("(string->bytevector \"A\\x1f600;B\" (make-transcoder (latin-1-codec)))"));
        assertEquals("#vu8(65 66)",eval("(string->bytevector \"A\\x1f600;B\" "
            + "(make-transcoder (latin-1-codec) (eol-style none) (error-handling-mode ignore)))"));
        assertEquals("(#t #\\x1f600)",eval("(let-values (((p extract) (open-bytevector-output-port "
            + "(make-transcoder (latin-1-codec) (eol-style none) (error-handling-mode raise))))) "
            + "(guard (c ((i/o-encoding-error? c) (list (eq? (i/o-error-port c) p) (i/o-encoding-error-char c)))) (put-string p \"\\x1f600;\")))"));
    }
    @Test void transcodingTransfersBinaryOwnershipButPreservesOutputExtraction() {
        assertEquals("(#t #vu8(65 240 159 152 128) #vu8(66))",eval("(let-values (((raw extract) (open-bytevector-output-port))) "
            + "(let ((text (transcoded-port raw (native-transcoder)))) "
            + "(list (guard (c ((assertion-violation? c) #t)) (put-u8 raw 1)) "
            + "(begin (put-string text \"A\\x1f600;\") (extract)) (begin (put-char text #\\B) (close-port text) (extract)))))"));
        assertEquals("(#\\x42 #t)",eval("(define raw (open-bytevector-input-port #vu8(65 66))) "
            + "(define text (begin (get-u8 raw) (transcoded-port raw (native-transcoder)))) "
            + "(list (get-char text) (guard (c ((assertion-violation? c) #t)) (get-u8 raw)))"));
    }
    @Test void callWithPortPreservesMultipleValuesAndClosesOnlyOnNormalReturn() {
        assertEquals("(7 8 #t)",eval("(define p (open-string-input-port \"a\")) "
            + "(let-values (((x y) (call-with-port p (lambda (p) (values 7 8))))) "
            + "(list x y (guard (c ((assertion-violation? c) #t)) (get-char p))))"));
        assertEquals("#\\x61",eval("(define p (open-string-input-port \"a\")) "
            + "(call/cc (lambda (leave) (call-with-port p (lambda (p) (leave 1))))) (get-char p)"));
        assertEquals("\"ok\"",eval("(call-with-string-output-port (lambda (p) (put-string p \"ok\") (values 1 2)))"));
        assertEquals("#vu8(65 66)",eval("(call-with-bytevector-output-port (lambda (p) (put-string p \"AB\")) (native-transcoder))"));
    }
    @Test void standardTextPortsAreCreatedForEachEvaluation() {
        StringBuilder output=new StringBuilder(); Engine engine=new Engine(output::append);
        engine.evaluate("close","(display \"a\") (close-output-port (current-output-port))");
        engine.evaluate("next","(write-char #\\b) (newline)"); assertEquals("ab\n",output.toString());
        assertEquals("#t",eval("(and (eof-object? (read)) (not (eq? 'eof (eof-object))) (not (eq? '() (eof-object))))"));
    }
    @Test void enumSyntaxRejectsUnknownOptionsAndSupportsImportRenaming() {
        error("compile","(make-transcoder (utf-8-codec) (eol-style windows))");
        error("compile","(error-handling-mode other)");
        assertEquals("#t",new Engine().evaluate("renamed","(import (rnrs base) (rename (rnrs io ports) (buffer-mode mode))) "
            + "(buffer-mode? (mode block))").value.toString());
    }
    @Test void fileOptionsAreImmutableSetsOfOneSharedEnumerationType() {
        assertEquals("(no-create no-fail no-truncate)",eval("(enum-set->list (enum-set-universe (file-options)))"));
        assertEquals("(no-create no-truncate)",eval("(enum-set->list (enum-set-union (file-options no-create) (file-options no-truncate no-create)))"));
        assertEquals("#t",eval("(enum-set=? (file-options no-fail) (file-options no-fail no-fail))"));
        error("syntax","(file-options create)");
    }
    @Test void hostOutputFailuresBecomeIoConditionsAndKeepTheHostCause() {
        Engine engine=new Engine(text->{throw new IllegalStateException("output offline");});
        assertEquals("#t",engine.evaluate("output",IMPORTS
            + "(guard (c ((i/o-write-error? c) (eq? (i/o-error-port c) (current-output-port)))) (display \"x\"))").value.toString());
        Source.Error error=assertThrows(Source.Error.class,()->engine.evaluate("output","(display \"x\")"));
        assertEquals("i/o",error.code); assertInstanceOf(IllegalStateException.class,error.getCause()); assertTrue(error.raised.isPresent());
    }
}
