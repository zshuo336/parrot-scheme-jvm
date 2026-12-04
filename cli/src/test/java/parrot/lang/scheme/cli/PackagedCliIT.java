package parrot.lang.scheme.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PackagedCliIT {
    @Test void vmContractsRunAgainstTheFinalJar() throws Exception {
        embeddingProbe("VmContractProbe", "vm-contract-probe: 8 passed\n", "64m");
    }
    @TempDir Path directory;
    @Test void compilationInspectionAndCallerOwnedInteractionCancellationSurvivePackaging() throws Exception {
        embeddingProbe("CompilationToolsProbe", "compilation-tools-probe: 6 passed\n", "64m");
    }
    @Test void intrinsicRestrictionsAndHostPoliciesSurvivePackaging() throws Exception {
        embeddingProbe("IntrinsicLimitProbe", "intrinsic-limit-probe: 10 passed\n", "64m");
    }
    @Test void deepControlAndConfiguredResourceBoundariesSurvivePackaging() throws Exception {
        embeddingProbe("ControlDepthProbe","control-depth-probe: 7 passed\n","64m");
    }
    @Test void retainedInputPublicContractsIncludeImportedDeclarationRejections() throws Exception {
        embeddingProbe("RetainedInputProbe","retained-input-probe: 7 passed\n","64m");
    }
    @Test void retainedInputAntimarksCancelAcrossLibrariesAndDynamicEval() throws Exception {
        Path library=source("retained.sls","(library (retained inputs) (export m) (import (rnrs)) "
            + "(define-syntax m (let ((saved #f)) (lambda (stx) (syntax-case stx () "
            + "((_ id) (if saved (with-syntax ((old saved)) #'(let ((old 42)) id)) "
            + "(begin (set! saved #'id) #'0))))))))");
        Path script=source("retained.ss","(import (rnrs) (rnrs eval) (retained inputs)) (m x) "
            + "(write (eval '(m x) (environment '(rnrs) '(retained inputs)))) (newline)");
        assertEquals("42\n",execute(0,"--library",library.toString(),script.toString()));
    }
    @Test void supportedDomainsAndImplementationRestrictionsSurvivePackaging() throws Exception {
        embeddingProbe("ImplementationRestrictionProbe","implementation-restriction-probe: 6 passed\n","64m");
    }
    @Test void nativeReentryCannotSubmitToOrDisposeAnotherInteraction() throws Exception {
        embeddingProbe("InteractionBoundaryProbe","interaction-boundary-probe: 5 passed\n","64m");
    }
    @Test void publicDiagnosticsAndInputInspectionRunInASmallIndependentJvm() throws Exception {
        embeddingProbe("DiagnosticsProbe","diagnostics-probe: 7 passed\n","64m");
    }
    @Test void packagedControlChecksRemainLazyAcrossRenamedLibrariesAndEval() throws Exception {
        Path library=source("control.sls","(library (contract control) (export escape-before) (import (rnrs)) "
            +"(define (escape-before value) (call/cc (lambda (escape) "
            +"(dynamic-wind (lambda () (escape value)) #f #f)))))");
        Path script=source("control.ss","(import (rnrs) (rnrs eval) (rename (contract control) (escape-before first))) "
            +"(write (list (first 42) (eval '(first 43) (environment '(rnrs) '(rename (contract control) (escape-before first)))) "
            +"(guard (c ((syntax-violation? c) #t)) (eval '(when #t) (environment '(rnrs))) #f) "
            +"(call-with-values (lambda () (unless #f (values 7 8))) list))) (newline)");
        assertEquals("(42 43 #t (7 8))\n",execute(0,"--library",library.toString(),script.toString()));
    }
    @Test void packagedScalarCollectionsAndUnicodeCrossLibrariesAndEval() throws Exception {
        Path library=source("objects.sls","(library (contract objects) (export transform) (import (rnrs)) "
            +"(define (transform s) (list->vector (map char->integer (string->list (string-foldcase s))))))");
        Path script=source("objects.ss","(import (rnrs) (rnrs eval) (contract objects)) "
            +"(write (list (transform \"Stra\\xDF;e\\x1F600;\") "
            +"(eval '(transform \"\\x130;\") (environment '(rnrs) '(contract objects))) "
            +"(call-with-values (lambda () (partition even? '(1 2 3 4))) list))) (newline)");
        assertEquals("(#(115 116 114 97 115 115 101 128512) #(105 775) ((2 4) (1 3)))\n",
            execute(0,"--library",library.toString(),script.toString()));
    }
    @Test void packagedPortRangeAssertionsRemainCatchableAcrossLibrariesAndEval() throws Exception {
        Path library=source("port-contract.sls","(library (contract port) (export rejected) (import (rnrs)) "
            +"(define (rejected thunk) (guard (c ((assertion-violation? c) #t) (else #f)) (thunk) #f)))");
        Path program=source("port-contract.ss","(import (rnrs) (rnrs eval) (contract port)) "
            +"(write (list (let-values (((p extract) (open-bytevector-output-port))) "
            +"(and (rejected (lambda () (put-u8 p (expt 2 100)))) (zero? (bytevector-length (extract))))) "
            +"(eval '(let ((p (open-string-input-port \"A\")) (b (make-string 1))) "
            +"(and (rejected (lambda () (get-string-n! p b 0 (expt 2 100)))) (char=? (get-char p) #\\A))) "
            +"(environment '(rnrs) '(contract port))))) (newline)");
        assertEquals("(#t #t)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedRationalizeKeepsFiniteExactMagnitudeAcrossLibraryAndEval() throws Exception {
        Path library=source("rationalize.sls","(library (contract rationalize) (export simplify) (import (rnrs)) "
            +"(define (simplify x t) (rationalize x t)))");
        Path program=source("rationalize.ss","(import (rnrs) (rnrs eval) (contract rationalize)) "
            +"(define h (expt 10 1000)) (write (list (simplify h +inf.0) (simplify +inf.0 h) "
            +"(eval '(simplify (- (expt 10 1000)) -inf.0) (environment '(rnrs) '(contract rationalize))) "
            +"(call-with-values (lambda () (div0-and-mod0 3 2)) list) "
            +"(eval '(< 0.9e100 (* (expt 10 400) 1e-300) 1.1e100) (environment '(rnrs))) "
            +"(= (+ +inf.0 (- h)) +inf.0))) (newline)");
        assertEquals("(0.0 +inf.0 0.0 (2 -1) #t #t)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedBitwiseUsesExactIndexesAndRotationCountsAcrossLibrariesAndEval() throws Exception {
        Path library=source("bits.sls","(library (contract bits) (export inspect) (import (rnrs)) "
            +"(define (inspect n index) (list (bitwise-bit-set? n index) (bitwise-copy-bit n index (if (< n 0) 1 0)) "
            +"(bitwise-bit-field n index (+ index 1)) (bitwise-reverse-bit-field n index index))))");
        Path program=source("bits.ss","(import (rnrs) (rnrs eval) (contract bits)) (define huge (expt 2 100)) "
            +"(write (list (inspect 42 huge) (inspect -42 huge) "
            +"(bitwise-rotate-bit-field 1 0 8 (+ huge 1)) "
            +"(eval '(inspect -42 (expt 2 100)) (environment '(rnrs) '(contract bits))))) (newline)");
        assertEquals("((#f 42 0 42) (#t -42 1 -42) 2 (#t -42 1 -42))\n",
            execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedUtf16PreservesDataBomAcrossLibrariesEvalAndCustomPorts() throws Exception {
        Path library=source("transcoder.sls","(library (transcoder contract) (export decode) (import (rnrs)) "
            +"(define (decode b) (map char->integer (string->list (bytevector->string b "
            +"(make-transcoder (utf-16-codec) (eol-style none)))))))");
        Path program=source("transcoder.ss","(import (rnrs) (rnrs eval) (transcoder contract)) "
            +"(write (list (decode #vu8(254 255 254 255 0 65)) "
            +"(eval '(decode #vu8(255 254 255 254 65 0)) (environment '(rnrs) '(transcoder contract))) "
            +"(let* ((raw (open-bytevector-input-port #vu8(254 255 254 255 0 65))) "
            +"(p (transcoded-port (make-custom-binary-input-port \"one-byte\" "
            +"(lambda (b start count) (let ((n (get-bytevector-n! raw b start (min count 1)))) "
            +"(if (eof-object? n) 0 n))) #f #f #f) (make-transcoder (utf-16-codec) (eol-style none))))) "
            +"(map char->integer (string->list (get-string-all p)))))) (newline)");
        assertEquals("((65279 65) (65279 65) (65279 65))\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedUtfBytevectorFlagsAcceptAllTrueValuesAcrossLibraryAndEval() throws Exception {
        Path library=source("bytevector-flags.sls","(library (bytevector flags) (export decode) (import (rnrs)) "
            +"(define (decode flag) (map char->integer (string->list (utf16->string #vu8(254 255 0 65) (endianness big) flag)))))");
        Path program=source("bytevector-flags.ss","(import (rnrs) (rnrs eval) (bytevector flags)) "
            +"(write (list (decode 'mandatory) (decode #f) "
            +"(eval '(map char->integer (string->list (utf32->string #vu8(0 0 254 255 0 0 0 65) (endianness big) '()))) (environment '(rnrs))))) (newline)");
        assertEquals("((65279 65) (65) (65279 65))\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedDynamicLibraryInitializersResumeWithCurrentHandlersAndPrivateDependencies() throws Exception {
        Path helper=source("invocation-helper.sls","(library (invocation helper) (export value) (import (rnrs)) "
            +"(define value (raise-continuable 'need)))");
        Path macros=source("invocation-macros.sls","(library (invocation macros) (export result) "
            +"(import (rnrs) (invocation helper)) (define-syntax result (syntax-rules () ((_) value))))");
        Path program=source("invocation.ss","(import (rnrs) (rnrs eval)) "
            +"(write (with-exception-handler (lambda (x) (if (eq? x 'need) 42 (raise x))) "
            +"(lambda () (let ((e (environment '(rnrs) '(for (invocation macros) expand)))) "
            +"(list (eval '(result) e) (eval '(result) e)))))) (newline)");
        assertEquals("(42 42)\n",execute(0,"--library",helper.toString(),"--library",macros.toString(),program.toString()));
    }
    @Test void packagedMutableRecordNamesRetainMixedMacroContexts() throws Exception {
        Path library=source("mixed-record.sls","(library (mixed record) (export build) (import (rnrs)) "
            +"(define-syntax build (syntax-rules () ((_ field) (let () "
            +"(define-record-type t (fields (mutable field))) (define r (make-t 1)) "
            +"(t-x-set! r 42) (t-x r))))))");
        Path program=source("mixed-record-use.ss","(import (rnrs) (rnrs eval) (mixed record)) "
            +"(write (list (let ((t-x-set! 0)) (build x)) "
            +"(eval '(build x) (environment '(rnrs) '(mixed record))))) (newline)");
        assertEquals("(42 42)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedCustomConditionsAndContinuableHandlersCrossLibrariesAndEval() throws Exception {
        Path library=source("conditions.sls","(library (contract condition) "
            +"(export &custom make-custom custom? custom-x) (import (rnrs)) "
            +"(define-condition-type &custom &error make-custom custom? (x custom-x)))");
        Path program=source("conditions-use.ss","(import (rnrs) (rnrs eval) (contract condition)) "
            +"(define get (condition-accessor (record-type-descriptor &custom) "
            +"(lambda (c) (raise-continuable (custom-x c))))) "
            +"(write (list (with-exception-handler (lambda (x) (values x 43)) "
            +"(lambda () (call-with-values (lambda () (get (condition (make-warning) (make-custom 42)))) list))) "
            +"(eval '(let ((c (condition (make-custom 44) (make-custom 99)))) "
            +"(list (custom? c) (custom-x c) (error? c))) "
            +"(environment '(rnrs) '(contract condition))))) (newline)");
        assertEquals("((42 43) (#t 44 #t))\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedRecordMacrosKeepImplicitBindingsAcrossLibraryAndEval() throws Exception {
        Path library=source("record-maker.sls","(library (record maker) (export build) (import (rnrs)) "
            +"(define-syntax build (syntax-rules () ((_ v) (let () "
            +"(define-record-type t (fields (mutable x))) (define r (make-t v)) "
            +"(t-x-set! r (+ (t-x r) 1)) (list (t-x r) (t? r)))))))");
        Path program=source("record-use.ss","(import (rnrs) (rnrs eval) "
            +"(rename (record maker) (build construct))) "
            +"(write (list (let ((make-t 0) (t-x 0) (t-x-set! 0) (t? 0)) (construct 41)) "
            +"(eval '(let ((make-t 0) (t-x 0) (t-x-set! 0) (t? 0)) (build 42)) "
            +"(environment '(rnrs) '(record maker))))) (newline)");
        assertEquals("((42 #t) (43 #t))\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedSyntacticRecordClausesEnforceRuntimeDescriptorAndProtocolDomains() throws Exception {
        Path program=source("record-domains.ss","(import (rnrs) (rnrs eval)) "
            +"(define (rejected? expression) (guard (c ((assertion-violation? c) #t) (else #f)) "
            +"(eval expression (environment '(rnrs))) #f)) "
            +"(write (list (rejected? '(let () (define-record-type t (protocol #f)) (make-t))) "
            +"(rejected? '(let () (define-record-type t (parent-rtd #f #f)) (make-t))) "
            +"(rejected? '(let () (define-record-type t) (define-record-type u "
            +"(parent-rtd (record-type-descriptor t) #f)) (make-u)))))(newline)");
        assertEquals("(#t #t #t)\n",execute(0,program.toString()));
    }
    @Test void packagedEnumerationsKeepLibraryTypesAndSortingRemainsStableThroughEval() throws Exception {
        Path library=source("colors-contract.sls","(library (colors contract) (export colors) (import (rnrs enums)) "
            +"(define-enumeration color (red green blue) colors))");
        Path program=source("enum-sort-contract.ss","(import (rnrs) (rnrs eval) (colors contract) (prefix (colors contract) c:)) "
            +"(define e (environment '(rnrs) '(colors contract))) "
            +"(write (list (enum-set->list (enum-set-union (colors red) (c:colors blue))) "
            +"(eval '(enum-set->list (colors blue red blue)) e) "
            +"(eval '(list-sort (lambda (x y) (< (car x) (car y))) '((2 a) (1 b) (2 c) (1 d))) e) "
            +"(guard (c ((assertion-violation? c) #t)) "
            +"(enum-set-union (colors red) (make-enumeration '(red green blue))) #f))) (newline)");
        assertEquals("((red blue) (red blue) ((1 b) (1 d) (2 a) (2 c)) #t)\n",
            execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedListSearchesRespectTheInspectedPrefixThroughEval() throws Exception {
        Path program=source("list-prefix.ss","(import (rnrs) (rnrs eval)) "
            +"(write (list (for-all even? '(3 1 . bad)) (find even? '(1 4 . bad)) "
            +"(memp even? '(1 4 . bad)) (assp even? '((1 . a) (2 . b) . bad)) "
            +"(eval '(exists even? '(1 2 . bad)) (environment '(rnrs))))) (newline)");
        assertEquals("(#f 4 (4 . bad) (2 . b) #t)\n",execute(0,program.toString()));
    }
    @Test void evalAssignmentAssertionsSurvivePackagingWithoutChangingSyntaxErrors() throws Exception {
        Path program=source("eval-condition.ss","(import (rnrs) (rnrs eval)) "
            +"(define env (environment '(rnrs))) "
            +"(define (check form) (guard (c (else (list (assertion-violation? c) (syntax-violation? c)))) (eval form env))) "
            +"(write (list (check '(set! + 2)) (check '(lambda () (set! + 2))) "
            +"(check '(define x 1)) (check '(let ((+ 1)) (set! + 42) +)) (check '(+ 40 2)))) (newline)");
        assertEquals("((#t #f) (#t #f) (#f #t) 42 42)\n",execute(0,program.toString()));
    }
    @Test void packagedOrdinaryBindingsCaptureEquivalentIdentifiersAcrossLibrariesAndEval() throws Exception {
        Path library=source("binding-maker.sls","(library (binding maker) (export build) (import (rnrs)) "
            +"(define-syntax build (lambda (stx) (let-syntax ((x (identifier-syntax 1))) "
            +"(let ((outer #'x)) (let-syntax ((x (identifier-syntax 2))) "
            +"(with-syntax ((p outer) (q #'x)) #'(let ((p 40)) (set! q 42) q))))))))");
        Path program=source("binding-use.ss","(import (rnrs) (rnrs eval) (binding maker)) "
            +"(write (list (build) (eval '(build) (environment '(rnrs) '(binding maker))))) (newline)");
        assertEquals("(42 42)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedPatternBindingsUseMarksAcrossLexicalSubstitutions() throws Exception {
        Path program=source("pattern-identity.ss","(import (rnrs) (rnrs eval)) "
            +"(define-syntax build (lambda (stx) "
            +"(let-syntax ((x (identifier-syntax 1))) (let ((a #'x)) "
            +"(let-syntax ((x (identifier-syntax 2))) (with-syntax ((p a) (q #'x)) "
            +"#'(list (syntax-case '42 () (p (syntax->datum #'q))) "
            +"(let-syntax ((test (syntax-rules () ((_ p) q)))) (test 43))))))))) "
            +"(write (build)) (newline) "
            +"(write (guard (c ((syntax-violation? c) 'rejected)) "
            +"(eval '(let () (define-syntax build (lambda (stx) "
            +"(let-syntax ((x (identifier-syntax 1))) (let ((a #'x)) "
            +"(let-syntax ((x (identifier-syntax 2))) (with-syntax ((p a) (q #'x)) "
            +"#'(syntax-case '(1 2) () ((p q) 'wrong)))))))) (build)) (environment '(rnrs))))) (newline)");
        assertEquals("(42 43)\nrejected\n",execute(0,program.toString()));
    }
    @Test void unusedMacroTemplateErrorsSurvivePackagingAndPreventSideEffects() throws Exception {
        Path invalid = source("unused-template.ss", "(import (rnrs)) (display 'wrong) "
            + "(define-syntax m (syntax-rules () ((_ (x ...)) x)))");
        assertEquals("", execute(1, invalid.toString()));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("[syntax]"));
        Path program = source("template-eval.ss", "(import (rnrs) (rnrs eval)) "
            + "(write (guard (c ((syntax-violation? c) #t) (else #f)) "
            + "(eval '(let () (define-syntax m (syntax-rules () ((_ (x ...)) '(x ... ...)))) "
            + "(m ())) (environment '(rnrs))) #f)) (newline)");
        assertEquals("#t\n", execute(0, program.toString()));
    }
    @Test void macroLiteralMarksSurviveLibraryExpansionAndEval() throws Exception {
        Path library = source("literal-marks.sls", "(library (literal marks) (export make) (import (rnrs)) "
            + "(define x 1) (define-syntax make (syntax-rules () "
            + "((_ p) (let-syntax ((m (syntax-rules (x x) ((_ p) 'variable) ((_ x) 'literal)))) "
            + "(list (m 9) (m x)))))))");
        Path program = source("literal-marks.ss", "(import (rnrs) (rnrs eval) (literal marks)) "
            + "(write (let ((x 2)) (make x))) (newline) "
            + "(write (eval '(syntax-case #'tag (tag tag) (tag 'ok)) (environment '(rnrs)))) (newline)");
        assertEquals("(variable variable)\nok\n", execute(0, "--library", library.toString(), program.toString()));
    }
    @Test void titlecaseDefaultWordRulesSurvivePackagingAndEval() throws Exception {
        Path program = source("titlecase-words.ss", "(import (rnrs) (rnrs eval)) "
            + "(write (map string-titlecase '(\"a:A\" \"a::A\" \"a\\xFE55;A\" \"a\\xFF1A;A\"))) (newline) "
            + "(write (eval '(string-titlecase \"a:\\x308;A\") (environment '(rnrs)))) (newline)");
        assertEquals("(\"A:a\" \"A::A\" \"A\ufe55a\" \"A\uff1aa\")\n\"A:\u0308a\"\n", execute(0, program.toString()));
    }
    @Test void titlecaseCombiningCharactersSurviveEvalAndPackagedUnicodeData() throws Exception {
        Path program = source("titlecase-combining.ss", "(import (rnrs) (rnrs eval)) "
            + "(write (map char->integer (string->list (string-titlecase \"\\x345;A\")))) (newline) "
            + "(write (eval '(map char->integer (string->list (string-titlecase \"a \\x345;B\"))) "
            + "(environment '(rnrs)))) (newline)");
        assertEquals("(921 65)\n(65 32 921 66)\n", execute(0, program.toString()));
    }
    @Test void expansionBindingViolationsAreSyntaxConditionsAcrossEvalAndPackaging() throws Exception {
        Path program = source("binding-eval.ss", "(import (rnrs) (rnrs eval)) "
            + "(write (guard (c ((syntax-violation? c) #t) (else #f)) "
            + "(eval '(let () (define define 17) (list define)) (environment '(rnrs))) #f)) (newline)");
        assertEquals("#t\n", execute(0, program.toString()));
        Path invalid = source("binding-invalid.ss", "(import (rnrs)) "
            + "(let () (define-syntax foo (lambda (e) (+ 1 2))) (define + 2) (foo))");
        assertEquals("", execute(1, invalid.toString()));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("[syntax]"));
    }
    @Test void internalDefinitionRegionsSurviveLibraryMacrosAndEval() throws Exception {
        Path library = source("body.sls", "(library (body-region) (export run shadow) (import (rnrs)) "
            + "(define (run x) (define x 42) x) "
            + "(define-syntax shadow (syntax-rules () ((_ name) (define name 43)))))");
        Path program = source("body.ss", "(import (rnrs) (rnrs eval) (body-region)) "
            + "(write (list (run 1) (let ((x 2)) (shadow x) x) "
            + "(eval '(letrec* ((x 3)) (define x 44) x) (environment '(rnrs))))) (newline)");
        assertEquals("(42 43 44)\n", execute(0, "--library", library.toString(), program.toString()));
    }
    @Test void packagedReplKeepsStateRecoversErrorsAndSharesSchemeInput() throws Exception {
        String input="(define x 40)\n(+ x 2)\n(read)\n你好\n(car 1)\n:error\nx\n";
        String output=executeWithInput(1,input,"","--no-prompt");
        assertTrue(output.startsWith("42\n你好\n")); assertTrue(output.contains("#0")); assertTrue(output.endsWith("40\n"));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("Expected pair"));
    }
    @Test void packagedReplDebuggerRunsTheActualClosureAndPrintsInternalState() throws Exception {
        String output=executeWithInput(0,"(define (f x) (+ x 1))\n:break f\n(f 41)\n:args\n:istep\n:locals\n:bt\n:bytecode f\n:state\n:continue\n","","--no-prompt");
        assertTrue(output.contains("暂停: breakpoint")); assertTrue(output.contains("0 = 41"));
        assertTrue(output.contains("x = 41")); assertTrue(output.contains("parameters=[x]"));
        assertTrue(output.contains("paused=true")); assertTrue(output.endsWith("42\n"));
    }
    @Test void minMaxNaNCheckingSurvivesImportsAndEval() throws Exception {
        Path program = source("minmax.ss","(import (rnrs) (rnrs eval)) "
            + "(write (list (guard (c ((assertion-violation? c) #t) (else #f)) (min +nan.0 #f) #f) "
            + "(guard (c ((assertion-violation? c) #t) (else #f)) "
            + "(eval '(max 1 +nan.0 'bad) (environment '(rnrs))) #f) "
            + "(nan? (max 1 +nan.0 2)))) (newline)");
        assertEquals("(#t #t #t)\n",execute(0,program.toString()));
    }
    @Test void quasiquoteLiteralsSurviveLibraryMacrosAndEval() throws Exception {
        Path library = source("literal.sls", "(library (literal) (export q) (import (rnrs)) "
            + "(define-syntax q (syntax-rules () ((_ x) `((1 2) ,x 4)))))");
        Path program = source("literal.ss", "(import (rnrs) (rnrs mutable-pairs) (rnrs eval) (literal)) "
            + "(define (protected? p) (guard (c ((assertion-violation? c) #t) (else #f)) (set-car! p 9) #f)) "
            + "(write (list (q 3) (protected? (car (q 3))) (protected? (cddr (q 3))) "
            + "(protected? (eval '(car `((1 2) ,3)) (environment '(rnrs)))))) (newline)");
        assertEquals("(((1 2) 3 4) #t #t #t)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void textAndNonfiniteDivisionRegressionsSurvivePackaging() throws Exception {
        Path program = source("text.ss", "(import (rnrs)) "
            + "(write (char->integer (string-ref (utf16->string #vu8(254 255) 'little #t) 0))) (newline) "
            + "(write (let ((p (make-custom-textual-input-port \"p\" (lambda args 0) (lambda () 'private) #f #f))) "
            + "(call-with-string-output-port (lambda (out) (write (port-position p) out))))) (newline) "
            + "(write (call-with-values (lambda () (div-and-mod 17 +inf.0)) "
            + "(lambda (q r) (and (nan? q) (nan? r) (eqv? (+ -0.0 -0.0) -0.0) (eqv? (- 0.0) -0.0))))) (newline)");
        assertEquals("65534\n\"#<custom-port-position>\"\n#t\n",execute(0,program.toString()));
    }
    @Test void externalR6rsRegressionsSurviveLibraryExportsAndDynamicEvaluation() throws Exception {
        Path library = source("external.sls", "(library (external) (export run) (import (rnrs)) "
            + "(define (run) (let ((v (make-bytevector 2))) (bytevector-fill! v -1) "
            + "(list `((unquote 1 2) (unquote-splicing '(3) '(4))) v "
            + "(bitwise-arithmetic-shift-right -42 (expt 2 1000)) "
            + "(guard (c ((implementation-restriction-violation? c) #t)) (fx- (least-fixnum)))))))");
        Path program = source("external.ss", "(import (rnrs) (rnrs eval) (external)) "
            + "(write (run)) (newline) "
            + "(write (eval '`#((unquote) (unquote 5 6) (unquote-splicing '(7) '(8))) (environment '(rnrs)))) (newline)");
        assertEquals("((1 2 3 4) #vu8(255 255) -1 #t)\n#(5 6 7 8)\n",
            execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void topLevelInterleavingSurvivesPackagedLibraryMacroExpansion() throws Exception {
        Path library = source("top-def.sls", "(library (top def) (export def) (import (rnrs)) "
            + "(define-syntax def (syntax-rules () ((_ name value) (define name value)))))");
        Path program = source("interleaved.ss", "(import (rnrs) (top def)) "
            + "(define (get) later) (display 'start) (def later 42) (write (get)) "
            + "(define-syntax answer (syntax-rules () ((_) 43))) (write (answer)) (newline)");
        assertEquals("start4243\n", execute(0, "--library", library.toString(), program.toString()));
    }
    private Path source(String name,String text) throws Exception {
        Path path = directory.resolve(name); Files.writeString(path,text,StandardCharsets.UTF_8); return path;
    }
    private String execute(int expected,String... arguments) throws Exception {
        return executeWithInput(expected,"","",arguments);
    }
    private String executeWithInput(int expected,String input,String expectedErrors,String... arguments) throws Exception {
        return executeWithJvmOptions(List.of(),expected,input,expectedErrors,arguments);
    }
    private String executeWithJvmOptions(List<String> options,int expected,String input,String expectedErrors,String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Xmx128m"));
        command.addAll(options);
        command.addAll(List.of("-jar",Path.of(System.getProperty("cli.jar")).toAbsolutePath().toString()));
        command.addAll(List.of(arguments));
        Path output = directory.resolve("stdout.txt"), errors = directory.resolve("stderr.txt");
        Process child = new ProcessBuilder(command).directory(directory.toFile()).redirectOutput(output.toFile()).redirectError(errors.toFile()).start();
        try {
            try(java.io.OutputStream stdin=child.getOutputStream()) { stdin.write(input.getBytes(StandardCharsets.UTF_8)); }
            assertTrue(child.waitFor(20,TimeUnit.SECONDS),"CLI did not terminate within the integration budget");
            String diagnostic = Files.readString(errors);
            assertEquals(expected,child.exitValue(),diagnostic);
            if (expected==0) assertEquals(expectedErrors,diagnostic);
            else assertFalse(diagnostic.isEmpty());
            return Files.readString(output);
        } finally {
            if (child.isAlive()) { child.destroyForcibly(); assertTrue(child.waitFor(5,TimeUnit.SECONDS)); }
        }
    }
    @Test void defaultTranscoderUsesTheHostLineSeparator() throws Exception {
        Path script=source("host-eol.ss","(import (rnrs)) "
            +"(define (encode tx) (bytevector->u8-list (string->bytevector \"\\n\" tx))) "
            +"(write (list (native-eol-style) (encode (native-transcoder)) "
            +"(encode (make-transcoder (utf-8-codec))) (encode (make-transcoder (utf-8-codec) (eol-style lf))))) (newline)");
        assertEquals("(crlf (13 10) (13 10) (10))\r\n",
            executeWithJvmOptions(List.of("-Dline.separator=\r\n"),0,"","",script.toString()));
    }
    @Test void finalJarIncludesBootstrapUnicodeDataAndHashtables() throws Exception {
        Path script = source("unicode-table.ss","(import (rnrs)) "
            + "(define h (make-hashtable string-ci-hash string-ci=?)) "
            + "(hashtable-set! h \"Stra\\xDF;e\" 1) (hashtable-update! h \"STRASSE\" (lambda (n) (fx+ n 1)) 0) "
            + "(values (hashtable-ref h \"strasse\" #f) (flsqrt 4.0) (string-titlecase \"who's there?\"))");
        assertEquals("2\n2.0\n\"Who's There?\"\n",execute(0,script.toString()));
    }
    @Test void finalJarLoadsLibrariesAndExpandsExportedMacrosFromAnotherDirectory() throws Exception {
        Path library = source("counter.sls","(library (counter (1)) (export next!) (import (rnrs)) "
            + "(define h (make-eq-hashtable)) (define-syntax next! (syntax-rules () "
            + "((_ key) (begin (hashtable-update! h key (lambda (n) (+ n 1)) 0) (hashtable-ref h key 0))))))");
        Path program = source("counter.ss","(import (rnrs) (counter (1))) (list (next! 'a) (next! 'a) (next! 'b))");
        assertEquals("(1 2 1)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void packagedExpansionLibrariesShareStateAndExposePrivateReferencesAtRuntime() throws Exception {
        Path helper=source("helper.sls","(library (helper) (export next) (import (rnrs)) "
            +"(define n 40) (define (next) (set! n (+ n 1)) n))");
        Path macros=source("macros.sls","(library (macros) (export a b) (import (rnrs) (for (helper) expand)) "
            +"(define hidden 99) "
            +"(define-syntax a (lambda (stx) (with-syntax ((n (datum->syntax #'a (next)))) #'(list n hidden)))) "
            +"(define-syntax b (lambda (stx) (datum->syntax #'b (next)))))");
        Path script=source("phases.ss","(import (rnrs) (rnrs eval) (macros)) "
            +"(define e (environment '(rnrs) '(macros))) "
            +"(write (list (a) (b))) (newline) (write (eval '(a) e)) (newline)");
        assertEquals("((41 99) 42)\n(43 99)\n",execute(0,"--library",helper.toString(),"--library",macros.toString(),script.toString()));
    }
    @Test void packagedNestedExpansionVisitsExternalLibrariesAndEscapesToItsOuterContinuation() throws Exception {
        Path shared=source("shared.sls","(library (shared) (export box) (import (rnrs)) (define box (vector #f)))");
        Path inner=source("inner.sls","(library (inner) (export inner) (import (rnrs) (for (shared) expand)) "
            +"(define-syntax inner (lambda (stx) ((vector-ref box 0) #'42))))");
        Path program=source("nested.ss","(import (rnrs) (for (rnrs eval) expand) (for (shared) expand)) "
            +"(define-syntax outer (lambda (stx) (call/cc (lambda (leave) (vector-set! box 0 leave) "
            +"(eval '(inner) (environment '(rnrs) '(inner))) #'0)))) (outer)");
        assertEquals("42\n",execute(0,"--library",shared.toString(),"--library",inner.toString(),program.toString()));
    }
    @Test void packagedLocalSyntaxSplicesExportDefinitionsAndSurviveDynamicEvaluation() throws Exception {
        Path library=source("spliced.sls","(library (spliced) (export answer get retained) (import (rnrs)) "
            +"(let-syntax ((def (syntax-rules () ((_ name value) (define name value)))) "
            +"(defmacro (syntax-rules () ((_ name value) (define-syntax name (syntax-rules () ((_) value))))))) "
            +"(def answer 42) (defmacro get 43)) "
            +"(let-syntax ((private (syntax-rules () ((_) 44)))) "
            +"(define-syntax retained (syntax-rules () ((_) (private))))))");
        Path program=source("spliced.ss","(import (rnrs) (rnrs eval) (spliced)) "
            +"(define env (environment '(rnrs) '(spliced))) "
            +"(list answer (get) (retained) (eval '(list answer (get) (retained)) env) "
            +"(eval '(let () (let-syntax ((def (syntax-rules () ((_ n v) (define n v))))) (def n 45)) n) env))");
        assertEquals("(42 43 44 (42 43 44) 45)\n",execute(0,"--library",library.toString(),program.toString()));
    }
    @Test void callbackContinuationsAndConditionsCrossTheLibraryAndProcessBoundaries() throws Exception {
        Path script = source("callback.ss","(import (rnrs)) (define h (make-eq-hashtable)) "
            + "(define saved #f) (define phase 0) "
            + "(let ((answer (guard (c ((assertion-violation? c) 'rejected)) "
            + "(hashtable-update! h 'a (lambda (n) (call/cc (lambda (k) (set! saved k) 7))) 0) 'written))) "
            + "(if (= phase 0) (begin (set! phase 1) (saved 99)) (list answer (hashtable-ref h 'a #f))))");
        assertEquals("(rejected 7)\n",execute(0,script.toString()));
    }
    @Test void malformedInputAndUnknownLibrariesProduceNonzeroExitStatuses() throws Exception {
        Path malformed = source("malformed.ss","(import (rnrs)) (list 1");
        assertEquals("",execute(1,malformed.toString()));
        Path missing = source("missing.ss","(import (does not exist))");
        assertEquals("",execute(1,missing.toString()));
    }
    @Test void exactZeroLogarithmsRaiseThroughThePackagedCli() throws Exception {
        Path handled = source("log-zero-handled.ss", "(import (rnrs)) "
            + "(write (list (guard (c ((assertion-violation? c) #t) (else #f)) (log 0 1+i) #f) "
            + "(eqv? (log 0.0) -inf.0))) (newline)");
        assertEquals("(#t #t)\n", execute(0, handled.toString()));
        Path unhandled = source("log-zero-unhandled.ss", "(import (rnrs)) (log 1+i 0)");
        assertEquals("", execute(1, unhandled.toString()));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("[assertion]"));
    }
    @Test void zeroBaseExponentiationUsesItsDomainRulesThroughThePackagedCli() throws Exception {
        Path handled = source("zero-expt-handled.ss", "(import (rnrs)) "
            + "(write (list (= (expt 0 1+i) 0) (= (expt 0.0 1-i) 0.0) (expt 0 0) "
            + "(guard (c ((implementation-restriction-violation? c) #t) (else #f)) (expt 0 +i) #f))) (newline)");
        assertEquals("(#t #t 1 #t)\n", execute(0, handled.toString()));
        Path unhandled = source("zero-expt-unhandled.ss", "(import (rnrs)) (expt 0 -1)");
        assertEquals("", execute(1, unhandled.toString()));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("[unsupported]"));
    }
    @Test void exactBaseExponentiationRetainsRangeAndSmallOffsetsThroughThePackagedCli() throws Exception {
        Path script=source("exact-expt-range.ss","(import (rnrs)) (define n (expt 10 400)) "
            +"(define probe-third (/ 1.0 3.0)) (write (list "
            +"(< (abs (- (/ (expt (* n n) 1/4) 1e200) 1)) 1e-12) "
            +"(< (abs (- (expt (/ (+ n 1) n) (/ n 3)) (exp probe-third))) 1e-12) "
            +"(< (magnitude (- (expt (make-rectangular 1 (/ 1 n)) (/ n 3)) "
            +"(make-rectangular (cos probe-third) (sin probe-third)))) 1e-12))) (newline)");
        assertEquals("(#t #t #t)\n",execute(0,script.toString()));
    }
    @Test void exactAxisExponentiationRetainsPeriodicPhasesAndFiniteComponentsThroughThePackagedCli() throws Exception {
        Path script=source("axis-expt.ss","(import (rnrs) (rnrs eval) "
            +"(rename (only (rnrs base) expt) (expt power))) (define n (expt 10 400)) "
            +"(define z (power +i (/ n 3))) (define w (power (- (* n n)) (+ 1/2 (/ 1 n)))) "
            +"(write (list (and (< (abs (+ (real-part z) 0.5)) 1e-12) "
            +"(< (abs (- (imag-part z) (/ (sqrt 3.0) 2))) 1e-12)) "
            +"(and (< (abs (+ (real-part w) (angle -1))) 1e-11) (eqv? (imag-part w) +inf.0)) "
            +"(eval '(< (abs (- (imag-part (expt +i (/ (+ (expt 10 400) 1) 3))) 0.5)) 1e-12) "
            +"(environment '(rnrs))))) (newline)");
        assertEquals("(#t #t #t)\n",execute(0,script.toString()));
    }
    @Test void libraryComponentIdentityAndRepeatedImportExportsSurviveThePackagedCli() throws Exception {
        Path libraries=source("identities.sls","(library (a b) (export n) (import (rnrs)) (define n 11)) "
            +"(library (a\\x20;b) (export n n (rename (n value) (n value))) (import (rnrs)) (define n 42))");
        Path script=source("identities.ss","(import (rnrs) (prefix (a b) x:) (prefix (a\\x20;b) y:) "
            +"(prefix (only (rnrs base) + +) a:) (prefix (except (only (rnrs base) + -) - -) b:) "
            +"(rename (only (rnrs base) if) (if choose) (if branch))) "
            +"(write (list x:n y:n (eq? y:n y:value) (a:+ 20 22) (b:+ 40 2) "
            +"(choose #t 1 (error #f \"wrong branch\")) (branch #f (error #f \"wrong branch\") 2))) (newline)");
        assertEquals("(11 42 #t 42 42 1 2)\n",execute(0,"--library",libraries.toString(),script.toString()));
    }
    @Test void unboundedCallbacksExhaustTheVmBudgetAndExitTheProcess() throws Exception {
        Path script = source("budget.ss","(import (rnrs)) "
            + "(hashtable-ref (make-hashtable (lambda (key) (let loop () (loop))) eq?) 'key #f)");
        assertEquals("",execute(1,"--instruction-budget","10000",script.toString()));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("Instruction budget exhausted"));
    }
    @Test void finalJarExposesWorkLimitsToScriptsAndPublicEmbeddedProbes() throws Exception {
        Path script=source("work.ss","(import (rnrs)) (guard (c (else 'caught)) (let loop () (loop)))");
        assertEquals("",execute(1,"--work-budget","20000",script.toString()));
        assertTrue(Files.readString(directory.resolve("stderr.txt")).contains("Work budget exhausted"));
        embeddingProbe("WorkBudgetProbe","work-budget-probe: 9 passed\n","64m");
    }
    @Test void finalJarRoundTripsComplexDataThroughTranscodedPorts() throws Exception {
        Path script=source("ports.ss","(import (rnrs)) "
            + "(define bytes (call-with-bytevector-output-port (lambda (p) (put-datum p '(1+2i \"中文\" #vu8(0 255)))) "
            + "(make-transcoder (utf-16-codec) (eol-style none)))) "
            + "(define p (open-bytevector-input-port bytes (make-transcoder (utf-16-codec)))) "
            + "(list (get-datum p) (eof-object? (get-datum p)))");
        assertEquals("((1+2i \"中文\" #vu8(0 255)) #t)\n",execute(0,script.toString()));
    }
    @Test void dynamicEvaluationLoadsAnExplicitExternalLibraryThroughTheSameVm() throws Exception {
        Path library=source("dynamic.sls","(library (dynamic) (export next) (import (rnrs)) "
            + "(define n 40) (define (next) (set! n (+ n 1)) n))");
        Path script=source("dynamic.ss","(import (rnrs) (rnrs eval)) "
            + "(define a (environment '(rnrs) '(dynamic))) (define b (environment '(dynamic))) "
            + "(list (eval '(next) a) (eval '(next) b))");
        assertEquals("(41 42)\n",execute(0,"--library",library.toString(),script.toString()));
    }
    @Test void reportEnvironmentsAndProgramArgumentsSurvivePackaging() throws Exception {
        Path script=source("report.ss","(import (rnrs) (rnrs eval) (rnrs r5rs)) "
            + "(list (cdr (command-line)) (eval '(force (delay (+ 40 2))) (scheme-report-environment 5)))");
        assertEquals("((\"\" \"--flag\" \"中文\") 42)\n",execute(0,script.toString(),"","--flag","中文"));
    }
    @Test void packagedFileIoSupportsDynamicRedirectionAndExclusiveCreation() throws Exception {
        Path script=source("files.ss","(import (rnrs)) "
            + "(with-output-to-file \"data.txt\" (lambda () (write '(\"中文\" 1+2i)) (newline))) "
            + "(let ((result (with-input-from-file \"data.txt\" (lambda () (list (read) (eof-object? (read))))))) "
            + "(list result (guard (c ((i/o-file-already-exists-error? c) 'protected)) (open-output-file \"data.txt\")) "
            + "(begin (delete-file \"data.txt\") (file-exists? \"data.txt\"))))");
        assertEquals("(((\"中文\" 1+2i) #t) protected #f)\n",execute(0,script.toString()));
        assertFalse(Files.exists(directory.resolve("data.txt")));
    }
    @Test void packagedStdinStdoutAndStderrRemainIndependent() throws Exception {
        Path script=source("streams.ss","(import (rnrs)) (display \"warn\" (current-error-port)) "
            + "(put-u8 (standard-output-port) 65) (list (get-line (current-input-port)) (read) (eof-object? (read)))");
        assertEquals("A(\"中文\" 9 #t)\n",executeWithInput(0,"中文\n9","warn",script.toString()));
    }
    @Test void packagedIdentifierTemplatesCrossLibraryAndDynamicEvaluationBoundaries() throws Exception {
        Path library=source("property.sls","(library (property) (export view) (import (rnrs)) "
            + "(define state (vector 1)) (define-syntax view (identifier-syntax (_ (vector-ref state 0)) "
            + "((set! _ e) (vector-set! state 0 e)))))");
        Path script=source("property.ss","(import (rnrs) (rnrs eval) (rename (property) (view v))) "
            + "(define env (environment '(rnrs) '(property))) (set! v 7) "
            + "(list v (eval '(set! view 8) env) (eval 'view env) v)");
        assertEquals("(7 #<unspecified> 8 8)\n",execute(0,"--library",library.toString(),script.toString()));
    }
    @Test void packagedIdentifierProtocolBindsNamesAndMatchesStructuredSetters() throws Exception {
        Path library=source("names.sls","(library (names) (export view) (import (rnrs)) "
            +"(define-syntax view (identifier-syntax (id 'id) ((set! target (value)) (list 'target value)))))");
        Path script=source("names.ss","(import (rnrs) (rnrs eval) (rename (names) (view alias))) "
            +"(define-syntax items (let () (identifier-syntax (_ #f) ((set! target #(x ... tail)) (list 'target x ... tail))))) "
            +"(define e (environment '(rnrs) '(rename (names) (view alias)))) "
            +"(write (list alias (set! alias (42)) (set! items #(1 2 3)) (eval 'alias e) (eval '(set! alias (9)) e))) (newline)");
        assertEquals("(alias (alias 42) (items 1 2 3) alias (alias 9))\n",execute(0,"--library",library.toString(),script.toString()));
    }
    @Test void packagedCustomPortCallbacksCrossLibraryEvalAndCodecBoundaries() throws Exception {
        Path library=source("custom.sls","(library (custom) (export connect) (import (rnrs)) "
            +"(define (connect bytes) (let ((source (open-bytevector-input-port bytes))) "
            +"(transcoded-port (make-custom-binary-input-port \"fixture\" "
            +"(lambda (buffer start count) (let ((n (get-bytevector-n! source buffer start count))) (if (eof-object? n) 0 n))) "
            +"#f #f #f) (make-transcoder (utf-16-codec))))))");
        Path script=source("custom.ss","(import (rnrs) (rnrs eval) (custom)) "
            +"(define p (connect (string->bytevector \"(1 \\\"中文\\\")\\r\\n\" (make-transcoder (utf-16-codec) (eol-style none))))) "
            +"(list (get-datum p) (get-char p) (port-eof? p) "
            +"(eval '(let ((p (make-custom-textual-input-port \"eof\" (lambda args 0) #f #f #f))) (port-eof? p)) (environment '(rnrs))))");
        assertEquals("((1 \"中文\") #\\xa #t #t)\n",execute(0,"--library",library.toString(),script.toString()));
    }

    @Test void publicFiberEmbeddingProbeRunsAgainstTheFinalJarInAnIndependentProcess() throws Exception {
        embeddingProbe("FiberProbe","fiber-probe: 6 passed\n");
    }
    @Test void publicExecutorProbeRunsAgainstTheFinalJarInAnIndependentProcess() throws Exception {
        embeddingProbe("ExecutorProbe","executor-probe: 5 passed\n");
    }
    @Test void publicCompilationCancellationProbeRunsAgainstTheFinalJarInAnIndependentProcess() throws Exception {
        embeddingProbe("CompilationCancellationProbe","compilation-cancellation-probe: 7 passed\n");
    }
    @Test void publicPrimitiveCancellationProbeRunsAgainstTheFinalJarInAnIndependentProcess() throws Exception {
        embeddingProbe("PrimitiveCancellationProbe","primitive-cancellation-probe: 6 passed\n");
    }
    private void embeddingProbe(String name,String expected) throws Exception {
        embeddingProbe(name,expected,"128m");
    }
    @Test void publicResourceBudgetProbeRunsAgainstTheFinalJarInASmallIndependentJvm() throws Exception {
        embeddingProbe("ResourceBudgetProbe","resource-budget-probe: 10 passed\n","64m");
    }
    @Test void publicCompilationResourceProbeRunsAgainstTheFinalJarInASmallIndependentJvm() throws Exception {
        embeddingProbe("CompilationResourceProbe","compilation-resource-probe: 4 passed\n","64m");
    }
    private void embeddingProbe(String name,String expected,String heap) throws Exception {
        Path jar=Path.of(System.getProperty("cli.jar")).toAbsolutePath();
        Path probe=Path.of("../testkit/java/parrot/lang/scheme/testkit/"+name+".java").toAbsolutePath();
        java.io.ByteArrayOutputStream diagnostics=new java.io.ByteArrayOutputStream();
        int compiled=javax.tools.ToolProvider.getSystemJavaCompiler().run(null,diagnostics,diagnostics,
            "--release","11","-encoding","UTF-8","-cp",jar.toString(),"-d",directory.toString(),probe.toString());
        assertEquals(0,compiled,diagnostics.toString(StandardCharsets.UTF_8));
        Path output=directory.resolve("probe.stdout"), errors=directory.resolve("probe.stderr");
        Process child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-Xmx"+heap,
            "-cp",jar+java.io.File.pathSeparator+directory,"parrot.lang.scheme.testkit."+name)
            .directory(directory.toFile()).redirectOutput(output.toFile()).redirectError(errors.toFile()).start();
        try {
            child.getOutputStream().close();
            assertTrue(child.waitFor(20,TimeUnit.SECONDS),"Embedding probe did not terminate");
            assertEquals(0,child.exitValue(),Files.readString(errors)); assertEquals("",Files.readString(errors));
            assertEquals(expected,Files.readString(output));
        } finally {
            if(child.isAlive()) { child.destroyForcibly(); assertTrue(child.waitFor(5,TimeUnit.SECONDS)); }
        }
    }
    @Test void packagedCompatibilityRangeDiagnosticsAndMutableReportEnvironmentAreUsable() throws Exception {
        Path script=source("r5rs-range.ss","(import (rnrs) (rnrs r5rs) (rnrs eval)) "
            +"(define (restricted thunk) (guard (c ((implementation-restriction-violation? c) 'restricted)) (thunk) 'unexpected)) "
            +"(write (list (restricted (lambda () (quotient (expt 10 400) 1.0))) "
            +"(restricted (lambda () (eval '(modulo -1.0 (expt 10 400)) (scheme-report-environment 5)))) "
            +"(eval '(let ((p (list 1)) (s (make-string 1))) (set-car! p 42) (string-fill! s #\\x1F600) "
            +"(list (car p) (char->integer (string-ref s 0)))) (scheme-report-environment 5)) "
            +"(let ((x 42)) (force (delay x))))) (newline)");
        assertEquals("(restricted restricted (42 128512) 42)\n",execute(0,script.toString()));
    }
    @Test void packagedProceduralMacrosKeepTheirVmAcrossLibraryAndDynamicEvalCalls() throws Exception {
        Path library=source("procedural.sls","(library (procedural) (export next get) (import (for (rnrs) run expand)) "
            +"(define secret 42) (define-syntax get (lambda (s) #'secret)) "
            +"(define-syntax next (let ((n 0)) (lambda (s) (set! n (+ n 1)) "
            +"(syntax-case s () ((k) (datum->syntax #'k n)))))))");
        Path script=source("procedural.ss","(import (rnrs) (rnrs eval) (procedural)) "
            +"(define env (environment '(rnrs) '(procedural))) "
            +"(list (get) (next) (eval '(next) env) (eval '(next) env) "
            +"(with-syntax (((x ...) #'(a b))) (syntax->datum #`#(start x ... #,@(list #'end)))))");
        assertEquals("(42 1 2 3 #(start a b end))\n",execute(0,"--library",library.toString(),script.toString()));
    }
}
