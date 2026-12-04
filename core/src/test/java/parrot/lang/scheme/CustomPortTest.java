package parrot.lang.scheme;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CustomPortTest {
    private static final String IMPORT="(import (rnrs) (rnrs eval)) ";
    private String eval(String text) { return new Engine().evaluate("custom-ports.ss",IMPORT+text).value.toString(); }
    private static final String SEGMENT_SOURCE="(define (make-segments . events) "
        +"(make-custom-binary-input-port \"segments\" "
        +"(lambda (bv start count) (if (null? events) 0 (let ((v (car events))) "
        +"(set! events (cdr events)) (if v (begin (bytevector-u8-set! bv start v) 1) 0)))) #f #f #f)) ";
    private static final String SEGMENTS=SEGMENT_SOURCE
        +"(define p (transcoded-port (make-segments 65 #f 66 #f 67) (native-transcoder))) ";
    @Test void transcodedTemporaryEofSeparatesBulkReads() {
        assertEquals("(\"A\" \"B\" \"C\" #t)",eval(SEGMENTS+"(let* ((a (get-string-all p)) (b (get-string-all p)) "
            +"(c (get-string-all p)) (end (get-string-all p))) (list a b c (eof-object? end)))"));
    }
    @Test void lookaheadLeavesTemporaryEofForTheNextGet() {
        assertEquals("(65 #t #t #t 66)",eval(SEGMENTS+"(let* ((a (get-char p)) (x (lookahead-char p)) "
            +"(y (port-eof? p)) (z (get-char p)) (b (get-char p))) "
            +"(list (char->integer a) (eof-object? x) y (eof-object? z) (char->integer b)))"));
    }
    @Test void datumReaderCanConsumeEofBetweenTokens() {
        assertEquals("((1) #t (2) #t (3))",eval(SEGMENT_SOURCE
            +"(define p (transcoded-port (make-segments 40 49 41 #f 40 50 41 #f 40 51 41) (native-transcoder))) "
            +"(let* ((a (get-datum p)) (x (read p)) (b (read p)) "
            +"(y (get-datum p)) (c (read p))) (list a (eof-object? x) b (eof-object? y) c))"));
    }
    private static String input(boolean textual,String data) {
        String kind=textual ? "string" : "bytevector";
        return "(define source (open-"+kind+"-input-port "+data+")) "
            +"(define p (make-custom-"+(textual ? "textual" : "binary")+"-input-port \"fixture\" "
            +"(lambda (buffer start count) (let ((n (get-"+kind+"-n! source buffer start count))) (if (eof-object? n) 0 n))) "
            +"(lambda () (port-position source)) (lambda (position) (set-port-position! source position)) #f)) ";
    }
    @Test void allSixConstructorsCheckArgumentsWithoutCallingCallbacks() {
        assertEquals("((#t #f #t) (#f #t #t) (#t #t #t) (#t #f #f) (#f #t #f) (#t #t #f))",eval(
            "(define (fail . args) (raise 'unexpected)) (map (lambda (p) (list (input-port? p) (output-port? p) (binary-port? p))) "
            +"(list (make-custom-binary-input-port \"i\" fail #f #f #f) (make-custom-binary-output-port \"o\" fail #f #f #f) "
            +"(make-custom-binary-input/output-port \"io\" fail fail #f #f #f) (make-custom-textual-input-port \"i\" fail #f #f #f) "
            +"(make-custom-textual-output-port \"o\" fail #f #f #f) (make-custom-textual-input/output-port \"io\" fail fail #f #f #f)))"));
        for(String args:new String[]{"1 (lambda args 0) #f #f #f","\"x\" #f #f #f #f","\"x\" (lambda args 0) 1 #f #f"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (make-custom-binary-input-port "+args+"))"));
    }
    @Test void textualReadLookaheadAndSlicesUseUnicodeScalars() {
        assertEquals("(#\\x1f600 #\\x1f600 2 \".AB.\" #t #t)",eval(input(true,"\"\\x1f600;AB\"")
            +"(define target (make-string 4 #\\.)) (list (peek-char p) (get-char p) (get-string-n! p target 1 3) target "
            +"(eof-object? (get-string-n p 2)) (port-eof? p))"));
    }
    @Test void binaryLookaheadPositionsAndSeekDoNotLoseBufferedBytes() {
        assertEquals("(0 4 0 4 1 #vu8(5 255) #t 4)",eval(input(false,"#vu8(4 5 255)")
            +"(list (port-position p) (lookahead-u8 p) (port-position p) (get-u8 p) (port-position p) "
            +"(get-bytevector-all p) (eof-object? (get-u8 p)) (begin (set-port-position! p 0) (get-u8 p)))"));
    }
    @Test void readAllStopsAtFirstEofWithOrWithoutPrecedingData() {
        for(boolean textual: new boolean[]{true,false}) {
            String constructor=textual ? "make-custom-textual-input-port" : "make-custom-binary-input-port";
            String readAll=textual ? "get-string-all" : "get-bytevector-all";
            String store=textual ? "(string-set! b s #\\A)" : "(bytevector-u8-set! b s 65)";
            for(boolean hasData: new boolean[]{true,false}) {
                String code="(import (rnrs) (rnrs mutable-strings)) "
                    +"(define stage "+(hasData ? "0" : "1")+") "
                    +"(define p ("+constructor+" \"segment\" (lambda (b s n) "
                    +"(case stage ((0) "+store+" (set! stage 1) 1) "
                    +"((1) (set! stage 2) 0) (else (raise 'past-eof)))) #f #f #f)) "
                    +"(let ((v ("+readAll+" p))) (if (eof-object? v) 'eof v))";
                try(Engine engine=new Engine()) {
                    String expected=hasData ? (textual ? "\"A\"" : "#vu8(65)") : "eof";
                    assertEquals(expected,Engine.write(engine.evaluate("segment.ss",code).value));
                }
            }
        }
    }
    @Test void readAllChecksCapacityOnlyAtTheLimitAndPreservesTheNextByte() {
        String code="(define (source length) (make-custom-binary-input-port \"limit\" "
            +"(lambda (b s n) (let ((k (min length n))) (set! length (- length k)) k)) #f #f #f)) "
            +"(define size "+Ports.LIMIT+") (define p (source (+ size 1))) "
            +"(define full-length (bytevector-length (get-bytevector-all (source size)))) "
            +"(define overflow (guard (c ((implementation-restriction-violation? c) 'limit)) (get-bytevector-all p))) "
            +"(let* ((extra (get-u8 p)) (end (get-u8 p))) (list full-length overflow extra (eof-object? end)))";
        assertEquals("("+Ports.LIMIT+" limit 0 #t)",eval(code));
    }
    @Test void textualPositionCookiesPreserveLookaheadAndAreOpaque() {
        assertEquals("(#\\x1f600 #\\x1f600 #\\x41 #t)",eval(input(true,"\"\\x1f600;A\"")
            +"(define pos (begin (peek-char p) (port-position p))) (define first (get-char p)) (set-port-position! p pos) "
            +"(list first (get-char p) (get-char p) (eof-object? (get-char p)))"));
        assertEquals("(marker)",eval("(define received #f) (define p (make-custom-textual-input-port \"cookie\" "
            +"(lambda args 0) (lambda () '(marker)) (lambda (pos) (set! received pos)) #f)) "
            +"(set-port-position! p (port-position p)) received"));
    }
    @Test void getAndSetPositionCapabilitiesAreIndependent() {
        assertEquals("(#t #f #f #t 7 1000000000000000000000000000000)",eval(
            "(define stored 0) (define r (make-custom-binary-input-port \"r\" (lambda args 0) (lambda () 7) #f #f)) "
            +"(define w (make-custom-binary-output-port \"w\" (lambda args 1) #f (lambda (pos) (set! stored pos)) #f)) "
            +"(set-port-position! w 1000000000000000000000000000000) "
            +"(list (port-has-port-position? r) (port-has-set-port-position!? r) "
            +"(port-has-port-position? w) (port-has-set-port-position!? w) (port-position r) stored)"));
    }
    @Test void callbacksValidateCountsAndPositionOnlyWhenRequested() {
        for(String result:new String[]{"-1","2","1.0","#f","(values)","(values 0 1)"}) {
            assertEquals("#t",eval("(define p (make-custom-binary-input-port \"bad\" (lambda args "+result+") #f #f #f)) "
                +"(guard (c ((assertion-violation? c) #t)) (get-u8 p))"),result);
            assertEquals("#t",eval("(define p (make-custom-textual-output-port \"bad\" (lambda args "+result+") #f #f #f)) "
                +"(guard (c ((assertion-violation? c) #t)) (put-char p #\\a))"),result);
        }
        for(String result:new String[]{"-1","1.0","'cookie","(values)","(values 0 1)"})
            assertEquals("#t",eval("(define p (make-custom-binary-input-port \"bad\" (lambda args 0) (lambda () "+result+") #f #f)) "
                +"(guard (c ((assertion-violation? c) #t)) (port-position p))"),result);
    }
    @Test void zeroCountOperationsDoNotCallTheReadOrWriteHandlers() {
        assertEquals("(\"\" 0 #vu8() 0)",eval("(define (fail . args) (raise 'unexpected)) "
            +"(define p (make-custom-textual-input/output-port \"t\" fail fail #f #f #f)) "
            +"(define q (make-custom-binary-input/output-port \"b\" fail fail #f #f #f)) "
            +"(put-string p \"\") (put-bytevector q #vu8()) "
            +"(list (get-string-n p 0) (get-string-n! p (make-string 0) 0 0) "
            +"(get-bytevector-n q 0) (get-bytevector-n! q (make-bytevector 0) 0 0))"));
    }
    @Test void customOutputHandlesZeroProgressAndRetainsTheSliceOrder() {
        assertEquals("(\"A😀\\n\" 4)",eval("(define count 0) (define text \"\") "
            +"(define p (make-custom-textual-output-port \"out\" (lambda (buffer start n) (set! count (+ count 1)) "
            +"(if (= count 1) 0 (begin (set! text (string-append text (substring buffer start (+ start 1)))) 1))) #f #f #f)) "
            +"(put-string p \".A\\x1f600;.\" 1 2) (newline p) (flush-output-port p) (list text count)"));
    }
    @Test void closeRunsOnceEvenWhenTheHandlerFailsAndAcceptsMultipleValues() {
        assertEquals("(1 #t)",eval("(define n 0) (define p (make-custom-binary-output-port \"out\" (lambda args 1) #f #f "
            +"(lambda () (set! n (+ n 1)) (values 1 2)))) (close-port p) (close-output-port p) "
            +"(list n (guard (c ((assertion-violation? c) #t)) (put-u8 p 1)))"));
        assertEquals("(failure 1)",eval("(define n 0) (define p (make-custom-binary-input-port \"in\" (lambda args 0) #f #f "
            +"(lambda () (set! n (+ n 1)) (raise 'failure)))) "
            +"(define caught (guard (c (else c)) (close-port p))) (close-port p) (list caught n)"));
    }
    @Test void schemeExceptionsAndContinuableHandlersKeepTheCurrentDynamicContext() {
        assertEquals("read-failure",eval("(define p (make-custom-binary-input-port \"in\" (lambda args (raise 'read-failure)) #f #f #f)) "
            +"(guard (c (else c)) (get-u8 p))"));
        assertEquals("(9 (before condition after))",eval("(define events '()) (define (add x) (set! events (append events (list x)))) "
            +"(define p (make-custom-binary-input-port \"in\" (lambda (b s n) (bytevector-u8-set! b s 9) (raise-continuable 'resume)) #f #f #f)) "
            +"(let ((n (dynamic-wind (lambda () (add 'before)) "
            +"(lambda () (with-exception-handler (lambda (c) (add 'condition) 1) (lambda () (get-u8 p)))) "
            +"(lambda () (add 'after))))) (list n events))"));
    }
    @Test void oldCallbackContinuationsCannotCommitTwice() {
        assertEquals("(#t 1)",eval("(define saved #f) (define phase 0) (define calls 0) "
            +"(define p (make-custom-binary-input-port \"in\" (lambda (b s n) (set! calls (+ calls 1)) "
            +"(bytevector-u8-set! b s 7) (call/cc (lambda (k) (set! saved k) 1))) #f #f #f)) "
            +"(let ((answer (guard (c ((assertion-violation? c) #t)) (get-u8 p)))) "
            +"(if (= phase 0) (begin (set! phase 1) (saved 1)) (list answer calls)))"));
    }
    @Test void closingAPortInsideItsReadHandlerRejectsThePendingResult() {
        assertEquals("#t",eval("(define p (make-custom-binary-input-port \"in\" (lambda (b s n) "
            +"(close-port p) (bytevector-u8-set! b s 1) 1) #f #f #f)) "
            +"(guard (c ((assertion-violation? c) #t)) (get-u8 p))"));
    }
    @Test void datumReaderAndCharacterReadsShareTheSameCustomBuffer() {
        assertEquals("((1 \"😀\") #\\x20 #(2 3) #t)",eval(input(true,"\"#;ignored (1 \\\"\\x1f600;\\\") #(2 3)\"")
            +"(list (get-datum p) (get-char p) (read p) (eof-object? (read p)))"));
        assertEquals("(#t #t)",eval(input(true,"\"(\"")
            +"(guard (c ((lexical-violation? c) (list (i/o-read-error? c) (eq? (i/o-error-port c) p)))) (get-datum p))"));
    }
    @Test void transcodingCustomBinaryInputPreservesBomSurrogatesAndCrLookahead() {
        assertEquals("\"A😀\\nB\\nC\"",eval(input(false,"#vu8(255 254 65 0 61 216 0 222 13 0 10 0 66 0 13 0 67 0)")
            +"(define text (transcoded-port p (make-transcoder (utf-16-codec)))) (get-string-all text)"));
        assertEquals("(#t #\\x1f600 #\\xa #t)",eval(input(false,"#vu8(239 187 191 240 159 152 128 13 10)")
            +"(define text (transcoded-port p (native-transcoder))) (list "
            +"(guard (c ((assertion-violation? c) #t)) (get-u8 p)) (get-char text) (get-char text) (port-eof? text))"));
    }
    @Test void transcodingCustomOutputFlushesAndClosesTheTransferredOwner() {
        assertEquals("(#vu8(254 255 0 65 216 61 222 0 0 13 0 10) 1)",eval(
            "(let-values (((sink extract) (open-bytevector-output-port))) (let ((closed 0)) "
            +"(let* ((raw (make-custom-binary-output-port \"out\" (lambda (b s n) (put-bytevector sink b s n) n) #f #f "
            +"(lambda () (set! closed (+ closed 1))))) "
            +"(text (transcoded-port raw (make-transcoder (utf-16-codec) (eol-style crlf))))) "
            +"(display \"A\\x1f600;\" text) (newline text) (flush-output-port text) (close-port text) (close-port text) (list (extract) closed))))"));
    }
    @Test void customCallbackWorkAndZeroProgressUseTheEvaluationBudget() {
        for(String callback:new String[]{"(lambda args 0)","(lambda args (let loop () (loop)))"}) {
            Source.Error failure=assertThrows(Source.Error.class,()->new Engine().evaluate("budget.ss",IMPORT
                +"(put-u8 (make-custom-binary-output-port \"blocked\" "+callback+" #f #f #f) 1)",5000,new AtomicBoolean()));
            assertEquals("resource",failure.code);
        }
    }
    @Test void escapedReadCallbacksCanReenterOnceWithoutLosingTheDynamicWind() {
        assertEquals("(7 (before after before after))",eval("(define saved #f) (define phase 0) (define leave #f) (define events '()) "
            +"(define (add x) (set! events (append events (list x)))) "
            +"(define p (make-custom-binary-input-port \"in\" (lambda (b s n) (bytevector-u8-set! b s 7) "
            +"(call/cc (lambda (k) (set! saved k) (leave 'escaped)))) #f #f #f)) "
            +"(let ((answer (call/cc (lambda (k) (set! leave k) (dynamic-wind (lambda () (add 'before)) "
            +"(lambda () (get-u8 p)) (lambda () (add 'after))))))) "
            +"(if (= phase 0) (begin (set! phase 1) (saved 1)) (list answer events)))"));
    }
    @Test void reentrantReadsCannotCommitAnOuterResultAfterTheInnerRead() {
        assertEquals("#t",eval("(define nested #f) (define p (make-custom-binary-input-port \"in\" "
            +"(lambda (b s n) (unless nested (set! nested #t) (get-u8 p)) (bytevector-u8-set! b s 7) 1) #f #f #f)) "
            +"(guard (c ((assertion-violation? c) #t)) (get-u8 p))"));
    }
    @Test void dualDirectionPortsComposeWithDatumWriterAndLineReader() {
        assertEquals("(\"input\" \"(a 1)\\n\")",eval("(let-values (((sink extract) (open-string-output-port))) "
            +"(let* ((source (open-string-input-port \"input\\n\")) "
            +"(p (make-custom-textual-input/output-port \"duplex\" "
            +"(lambda (b s n) (let ((read (get-string-n! source b s n))) (if (eof-object? read) 0 read))) "
            +"(lambda (b s n) (put-string sink b s n) n) #f #f #f))) "
            +"(put-datum p '(a 1)) (newline p) (list (get-line p) (extract))))"));
    }
    @Test void longCallbackStreamsUseBoundedVmFramesAndNativeLoopsCheckTheBudget() {
        Engine.Result result=new Engine().evaluate("long.ss",IMPORT+input(true,"(make-string 5000 #\\a)")+"(string-length (get-string-all p))");
        assertEquals("5000",result.value.toString()); assertTrue(result.maxFrames<30,"Callback frames accumulated");
        Source.Error failure=assertThrows(Source.Error.class,()->new Engine().evaluate("native-budget.ss",IMPORT
            +"(get-string-all (open-string-input-port (make-string 100000 #\\a)))",5000,new AtomicBoolean()));
        assertEquals("resource",failure.code);
    }
    @Test void customDatumStateMachineReadsLongTokensWithoutReplayingThePrefix() {
        assertEquals("5000",eval(input(true,"(make-string 5000 #\\a)")+"(string-length (symbol->string (read p)))"));
    }
    @Test void evaluationCancellationIsObservedInsideCustomCallbackExecution() {
        AtomicBoolean cancelled=new AtomicBoolean(); Engine engine=new Engine(text->cancelled.set(true));
        Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("cancel.ss",IMPORT
            +"(define p (make-custom-binary-input-port \"in\" (lambda (b s n) (display \"cancel\") "
            +"(bytevector-u8-set! b s 9) 1) #f #f #f)) (get-u8 p)",100000,cancelled));
        assertEquals("cancelled",failure.code);
    }
    @Test void customTranscoderErrorModesKeepTheTextPortIdentityAndRecoverAtTheNextByte() {
        assertEquals("(#\\xa #t #\\x42)",eval(input(false,"#vu8(13 255 66)")
            +"(define text (transcoded-port p (make-transcoder (utf-8-codec) (eol-style lf) (error-handling-mode raise)))) "
            +"(list (get-char text) (guard (c ((i/o-decoding-error? c) (eq? text (i/o-error-port c)))) (get-char text)) (get-char text))"));
    }
}
