package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExternalR6rsRegressionTest {
    private String eval(String source) {
        return new Engine().evaluate("external-r6rs.ss", "(import (rnrs)) " + source).value.toString();
    }
    private void syntaxError(String source) {
        assertEquals("compile",assertThrows(Source.Error.class,() -> eval(source)).code);
    }
    @Test void arithmeticFoldsPreserveSignedZeroWithoutAddingAnIdentityOperand() {
        assertEquals("#t",eval("(and (eqv? (+ -0.0 -0.0) -0.0) (eqv? (+ -0.0) -0.0) "
            + "(eqv? (+ 0.0 -0.0) 0.0) (eqv? (+ -0.0 0.0) 0.0) (eqv? (* -0.0) -0.0) "
            + "(eqv? (* -0.0 1.0) -0.0) (= (+) 0) (= (*) 1))"));
    }
    @Test void unaryNegationFlipsBothComplexCoordinatesIncludingZero() {
        assertEquals("#t",eval("(and (eqv? (- 0.0) -0.0) (eqv? (- -0.0) 0.0) "
            + "(eqv? (- 0.0-0.0i) -0.0+0.0i) (eqv? (- -0.0+0.0i) 0.0-0.0i) "
            + "(eqv? (- 2/3) -2/3) (= (- 2+i) -2-i))"));
    }
    @Test void foldEntryPointsContinueToRejectNonNumbers() {
        for (String source : new String[] {"(+ #f)","(* #f)","(- #f)","(/ #f)","(+ 1 #f)","(- 1 #f)"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) " + source + " #f)"));
    }
    @Test void unquoteInsertsZeroOrManySingleValuesIntoListsAndVectors() {
        assertEquals("(a b c d)",eval("`(a (unquote 'b 'c) (unquote) d)"));
        assertEquals("#(a b c d)",eval("`#(a (unquote 'b 'c) (unquote) d)"));
        assertEquals("(1 2 . 3)",eval("`((unquote 1 2) . ,3)"));
        assertEquals("()",eval("`((unquote))"));
    }
    @Test void splicingInsertsZeroOrManyProperLists() {
        assertEquals("(a b c d)",eval("`(a (unquote-splicing '(b) '(c)) (unquote-splicing) d)"));
        assertEquals("#(a b c d)",eval("`#(a (unquote-splicing '(b) '(c)) (unquote-splicing) d)"));
        assertEquals("(1 2 . 3)",eval("`((unquote-splicing '(1) '(2)) . ,3)"));
        assertEquals("()",eval("`((unquote-splicing))"));
    }
    @Test void nestedMarkersRetainOperandsAndAllowInnerSplicing() {
        assertEquals("(quasiquote (foo (unquote (append x y) (sqrt 9))))",
            eval("(let ((q '((append x y) (sqrt 9)))) ``(foo ,,@q))"));
        assertEquals("(quasiquote ((unquote 1 2) (unquote-splicing (3) (4))))",
            eval("``((unquote ,1 ,2) (unquote-splicing ,'(3) ,'(4)))"));
        assertEquals("(quasiquote (unquote a b))",eval("(let ((q '(a b))) ``,,@q)"));
    }
    @Test void renamedMarkersUseBindingIdentityAtEveryDepth() {
        Engine engine = new Engine();
        assertEquals("(1 2)",engine.evaluate("renamed.ss","(import (prefix (rnrs base) s:)) "
            + "(s:quasiquote ((s:unquote 1 2) (s:unquote-splicing)))").value.toString());
        assertEquals("(s:quasiquote ((s:unquote 1 2)))",engine.evaluate("nested.ss",
            "(import (prefix (rnrs base) s:)) (s:quasiquote (s:quasiquote ((s:unquote 1 2))))").value.toString());
        assertEquals("((unquote 1 2))",eval("(let ((unquote #f)) `((unquote 1 2)))"));
    }
    @Test void scalarAndTailContextsRejectZeroOrManyOperandsAndSplicing() {
        for (String source : new String[] {"`(unquote)","`(unquote 1 2)","`(unquote-splicing)",
                "`(unquote-splicing '(1))","`(a . (unquote 1 2))","`(a unquote)",
                "`(a unquote 1 2)","`((unquote 1 . 2))","`((unquote-splicing '(1) . 2))",
                "`#(unquote x)","`(quasiquote 1 2)","`#(quasiquote)","`unquote"}) syntaxError(source);
    }
    @Test void insertedExpressionsRetainSingleValueChecksAndExceptions() {
        assertEquals("values",assertThrows(Source.Error.class,() -> eval("`((unquote (values 1 2)))")).code);
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) `((unquote-splicing '(1) 2)) #f)"));
        assertEquals("caught",eval("(guard (c (else c)) `((unquote 1 (raise 'caught))))"));
    }
    @Test void enormousRightShiftsReturnSignExtensionWithoutAllocation() {
        assertEquals("(0 -1 0 -1 0)",eval("(let ((n (expt 2 1000))) (list "
            + "(bitwise-arithmetic-shift-right 42 n) (bitwise-arithmetic-shift-right -42 n) "
            + "(bitwise-arithmetic-shift 42 (- n)) (bitwise-arithmetic-shift -42 (- n)) "
            + "(bitwise-arithmetic-shift-left 0 n)))"));
        assertEquals("(0 -1 1 -2)",eval("(list (bitwise-arithmetic-shift-right 7 3) "
            + "(bitwise-arithmetic-shift-right -8 3) (bitwise-arithmetic-shift-right 8 3) "
            + "(bitwise-arithmetic-shift-right -9 3))"));
    }
    @Test void shiftingStillChecksTypesDirectionsAndLeftShiftBudget() {
        for (String source : new String[] {"(bitwise-arithmetic-shift-right 1 -1)",
                "(bitwise-arithmetic-shift-left 0 (- (expt 2 1000)))",
                "(bitwise-arithmetic-shift-right #f (expt 2 1000))"})
            assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t) (else #f)) " + source + " #f)"));
        assertEquals("restriction",assertThrows(Source.Error.class,() -> eval("(bitwise-arithmetic-shift-left 1 (expt 2 64))")).code);
    }
    @Test void explicitDefaultParentDescriptorSupportsCustomChildProtocol() {
        assertEquals("(1 2)",eval("(let* ((p (make-record-type-descriptor 'p #f #f #f #f '#((immutable x)))) "
            + "(c (make-record-type-descriptor 'c p #f #f #f '#((immutable y)))) "
            + "(pd (make-record-constructor-descriptor p #f #f)) "
            + "(cd (make-record-constructor-descriptor c pd (lambda (k) (lambda (x y) ((k x) y))))) "
            + "(value ((record-constructor cd) 1 2))) "
            + "(list ((record-accessor p 0) value) ((record-accessor c 0) value)))"));
    }
    @Test void bytevectorFillIsAvailableThroughBothStandardImports() {
        for (String library : new String[] {"(rnrs)","(rnrs bytevectors)"})
            assertEquals("#vu8(255 255 255)",new Engine().evaluate("fill.ss","(import (rnrs base) " + library + ") "
                + "(let ((v (make-bytevector 3))) (bytevector-fill! v -1) v)").value.toString());
    }
    @Test void utf16MandatoryEndiannessPreservesNoncharacters() {
        assertEquals("(65534 65534 65279 65534 1114111)",eval("(map char->integer (list "
            + "(string-ref (utf16->string #vu8(254 255) 'little #t) 0) "
            + "(string-ref (utf16->string #vu8(255 254) 'big #t) 0) "
            + "(string-ref (utf16->string #vu8(254 255) 'big #t) 0) "
            + "(string-ref (utf16->string (string->utf16 (string (integer->char 65534)) 'little) 'little #t) 0) "
            + "(string-ref (utf16->string #vu8(219 255 223 255) 'big #t) 0)))"));
        assertEquals("(\"A\" \"A\")",eval("(list (utf16->string #vu8(254 255 0 65) 'little) "
            + "(utf16->string #vu8(255 254 65 0) 'big))"));
    }
    @Test void malformedUtf16RetainsFollowingScalarsAndReplacementPolicy() {
        assertEquals("(65533 65 65533 65533)",eval("(map char->integer "
            + "(string->list (utf16->string #vu8(216 0 0 65 220 0 0) 'big #t)))"));
    }
    @Test void nonfiniteDivisorsReturnConsistentNanPairs() {
        for (String divisor : new String[] {"+nan.0","+inf.0","-inf.0"}) {
            assertEquals("#t",eval("(let ((y " + divisor + ")) (and "
                + "(nan? (div 17 y)) (nan? (mod 17 y)) (nan? (div0 -17 y)) (nan? (mod0 -17 y)) "
                + "(call-with-values (lambda () (div-and-mod 17 y)) (lambda (q r) (and (nan? q) (nan? r)))) "
                + "(call-with-values (lambda () (div0-and-mod0 -17 y)) (lambda (q r) (and (nan? q) (nan? r))))))"));
        }
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) (div 1 0) #f)"));
        for (String arguments : new String[] {"+inf.0 1","-inf.0 1","+nan.0 1","1 0.0","0 -0.0"})
            assertEquals("#t",eval("(nan? (div " + arguments + "))"));
    }
    @Test void textualPositionPrintingDoesNotRevealCallbackCookieOrBreakSeeking() {
        assertEquals("(#<custom-port-position> #t)",eval("(let* ((cookie (list 'private)) (restored #f) "
            + "(p (make-custom-textual-input-port \"p\" (lambda args 0) (lambda () cookie) "
            + "(lambda (x) (set! restored (eq? x cookie))) #f)) (position (port-position p))) "
            + "(set-port-position! p position) (list position restored))"));
        assertEquals("\"#<custom-port-position>\"",eval("(let ((p (make-custom-textual-output-port \"p\" "
            + "(lambda (s start count) count) (lambda () 0) #f #f))) "
            + "(call-with-string-output-port (lambda (out) (write (port-position p) out))))"));
    }
}
