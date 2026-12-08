package parrot.lang.scheme;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class IntrinsicLimitTest {
    @TempDir Path directory;
    private static final String PREFIX = "(import (rnrs) (rnrs eval)) ";
    private static String evaluate(Engine engine, String body) {
        return Engine.write(engine.evaluate("intrinsic-limit.ss", PREFIX + body).value);
    }
    private static String classify(String form) {
        return "(guard (c ((implementation-restriction-violation? c) 'restriction) (else 'wrong)) "
            + form + " 'unexpected)";
    }
    private void restricted(String... forms) {
        try (Engine engine = new Engine()) {
            for (String form : forms) {
                assertEquals("restriction", evaluate(engine, classify(form)), form);
                assertEquals("42", evaluate(engine, "(+ 40 2)"));
            }
        }
    }
    @Test void exactMagnitudeExponentAndConversionLimitsAreCatchable() {
        restricted("(expt 2 18446744073709551616)", "(expt 2 -18446744073709551616)", "(expt 1+i 18446744073709551616)",
            "(bitwise-copy-bit 0 (expt 2 100) 1)");
    }
    @Test void numericStringConversionReturnsFalseForUnrepresentableInputs() {
        try (Engine engine = new Engine()) {
            for (String text : List.of("#e1e3000000000", "#e1e-3000000000", "#e1.1|18446744073709551616", "0/0"))
                assertEquals("#f", evaluate(engine, "(string->number \"" + text + "\")"), text);
            assertEquals("262145", evaluate(engine, "(bitwise-length (string->number (make-string 65537 #\\1) 16))"));
            assertEquals("#t", evaluate(engine, "(= (string->number \"#e1e19001\") (expt 10 19001))"));
            assertEquals("#t", evaluate(engine, "(= (string->number \"#e1e-19001\") (/ (expt 10 19001)))"));
            assertEquals("0", evaluate(engine, "(string->number \"#e-0.000e-999999999999\")"));
            assertEquals("1.1", evaluate(engine, "(string->number \"1.1|1048576\")"));
        }
    }
    @Test void decimalExponentOutsideBigDecimalRangeIsAReaderRestriction() {
        restricted("(read (open-string-input-port \"#e1e-2147483648\"))",
            "(get-datum (open-string-input-port \"#e1e2147483649\"))");
        try (Engine engine = new Engine()) {
            assertEquals("(#f 0 lexical)", evaluate(engine,
                "(list (string->number \"#e1e-2147483648\") "
                + "(read (open-string-input-port \"#e-0e2147483649\")) "
                + "(guard (c ((lexical-violation? c) 'lexical)) "
                + "(get-datum (open-string-input-port \"#e1e+\"))))"));
        }
    }
    @Test void stringAndUnicodeExpansionLimitsAreCatchable() {
        restricted("(string-upcase (make-string 400000 #\\xFB03))",
            "(string-append (make-string 600000 #\\a) (make-string 600000 #\\b))");
    }
    @Test void datumOutputLimitsAreCatchableBeforeWritingToThePort() {
        try (Engine engine = new Engine()) {
            String program = "(let-values (((p extract) (open-string-output-port))) "
                + "(let* ((data (make-bytevector 262144 255)) "
                + "(a " + classify("(write data p)") + ") "
                + "(b " + classify("(display data p)") + ") "
                + "(c " + classify("(put-datum p data)") + ")) "
                + "(put-datum p 42) (list a b c (extract))))";
            assertEquals("(restriction restriction restriction \"42\")", evaluate(engine, program));
        }
    }
    @Test void listMaterializationCapacityUsesTheDynamicHandler() {
        restricted("(let ((xs (cons 0 (cons 0 (vector->list (make-vector 1048575 0)))))) "
            + "(list->vector xs))");
        try (Engine engine = new Engine()) {
            assertEquals("assertion", evaluate(engine,
                "(guard (c ((assertion-violation? c) 'assertion) (else 'wrong)) (list->vector '(1 . 2)))"));
        }
    }
    @Test void ordinaryAndCallbackReadersRaiseRestrictionsForLegalDeepData() {
        String data = "(string-append (make-string 150 #\\() \"0\" (make-string 150 #\\)))";
        restricted("(get-datum (open-string-input-port " + data + "))",
            "(let* ((raw (open-string-input-port " + data + ")) "
            + "(p (make-custom-textual-input-port \"chunks\" "
            + "(lambda (b start n) (let ((k (get-string-n! raw b start (min n 1)))) "
            + "(if (eof-object? k) 0 k))) #f #f #f))) (get-datum p))");
    }
    @Test void evalDatumAndCompilerLimitsUseTheCallingDynamicHandler() {
        restricted("(eval (let loop ((n 150) (d 42)) (if (zero? n) d (loop (- n 1) (list 'begin d)))) "
                + "(environment '(rnrs)))",
            "(eval '(let () (define-syntax again (syntax-rules () ((_) (again)))) (again)) "
                + "(environment '(rnrs)))");
    }
    @Test void aTransformerMayHandleItsOwnImplementationRestriction() {
        try (Engine engine = new Engine()) {
            assertEquals("42", Engine.write(engine.evaluate("transformer-limit.ss",
                "(import (for (rnrs) run expand)) (define-syntax answer "
                + "(lambda (s) (guard (c ((implementation-restriction-violation? c) #'42)) "
                + "(expt 2 18446744073709551616) #'0))) (answer)").value));
        }
    }
    @Test void compoundConditionAndRecordDepthLimitsAreCatchable() {
        restricted("(apply condition (vector->list (make-vector 65537 (make-warning))))",
            "(let loop ((n 130) (parent #f)) (if (zero? n) parent "
            + "(loop (- n 1) (make-record-type-descriptor 'node parent #f #f #f '#()))))");
    }
    @Test void oversizedReadResultPreservesTheNextByteAndOutputRemainsUsable() {
        try (Engine engine = new Engine()) {
            assertEquals("(restriction 65 42)", evaluate(engine,
                "(define remaining 1048576) "
                + "(define (read! b start count) (if (zero? remaining) "
                + "(begin (bytevector-u8-set! b start 65) 1) "
                + "(let ((n (min remaining count))) (set! remaining (- remaining n)) n))) "
                + "(define p (make-custom-binary-input-port \"bounded\" read! #f #f #f)) "
                + "(let-values (((q extract) (open-bytevector-output-port))) "
                + "(let ((result " + classify("(get-bytevector-n p (expt 2 100))") + ")) "
                + "(put-u8 q 42) (list result (get-u8 p) (bytevector-u8-ref (extract) 0))))"));
        }
    }
    @Test void rejectedFileCapacityCanBeHandledAndClosedDescriptorsCanBeReused() {
        String filename = Engine.write(new Value.Str(directory.resolve("capacity.bin").toString(), false));
        try (Engine engine = new Engine()) {
            assertEquals("(restriction #t)", evaluate(engine,
                "(define ports '()) (define result " + classify(
                    "(do ((n 0 (+ n 1))) ((= n 257)) (set! ports "
                    + "(cons (open-file-output-port " + filename + " (file-options no-fail)) ports)))") + ") "
                + "(for-each close-port ports) (define next (open-file-output-port " + filename
                + " (file-options no-fail))) (put-u8 next 42) (close-port next) "
                + "(list result (file-exists? " + filename + "))"));
        }
    }
    @Test void restrictionUnwindsDynamicWindBeforeReturningToTheGuard() {
        try (Engine engine = new Engine()) {
            assertEquals("(restriction (after before))", evaluate(engine,
                "(define trace '()) (define result " + classify(
                    "(dynamic-wind (lambda () (set! trace (cons 'before trace))) "
                    + "(lambda () (expt 2 18446744073709551616)) (lambda () (set! trace (cons 'after trace))))")
                    + ") (list result trace)"));
        }
    }
    @Test void uncaughtRestrictionDiagnosticsDoNotPoisonTheInteraction() {
        try (Engine engine = new Engine(); Engine.Interaction session = engine.interaction()) {
            session.evaluate("init.ss", "(define n 40)");
            Source.Error error = assertThrows(Source.Error.class,
                () -> session.evaluate("limit.ss", "(expt 2 18446744073709551616)"));
            assertEquals("restriction", error.code);
            assertEquals("42", Engine.write(session.evaluate("reuse.ss", "(+ n 2)").value));
        }
    }
    @Test void explicitAllocationWorkAndInstructionBudgetsRemainHostFailures() {
        for (ResourceLimits limits : List.of(new ResourceLimits(2L << 20, 1L << 20, 1L << 20),
                new ResourceLimits(64L << 20, 1L << 20, 1L << 20, 100000))) {
            try (Engine engine = new Engine(text -> {}, Map.of(), List.of(), limits)) {
                Source.Error error = assertThrows(Source.Error.class, () -> evaluate(engine,
                    "(guard (c (else 'swallowed)) (let loop () (make-bytevector 65536) (loop)))"));
                assertEquals("resource", error.code);
                assertEquals("42", evaluate(engine, "42"));
            }
        }
        try (Engine engine = new Engine()) {
            Source.Error error = assertThrows(Source.Error.class, () -> engine.evaluate("instructions.ss",
                PREFIX + "(guard (c (else 'swallowed)) (let loop () (loop)))", 10000, new AtomicBoolean()));
            assertEquals("resource", error.code);
        }
    }
    @Test void cancellationRemainsAHostFailureEvenWithALanguageHandler() {
        try (Engine engine = new Engine()) {
            Source.Error error = assertThrows(Source.Error.class, () -> engine.evaluate("cancel.ss",
                PREFIX + "(guard (c (else 'swallowed)) 42)", 10000, new AtomicBoolean(true)));
            assertEquals("cancelled", error.code);
            assertEquals("42", evaluate(engine, "42"));
        }
    }
}
