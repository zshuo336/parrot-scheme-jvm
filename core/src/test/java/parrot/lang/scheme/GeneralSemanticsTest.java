package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GeneralSemanticsTest {
    @Test void unspecifiedResultsSucceedWithoutDependingOnTheirValueOrCount() {
        try (Engine engine = new Engine()) {
            assertEquals("#t", Engine.write(engine.evaluate("unspecified.ss",
                "(import (rnrs) (rnrs mutable-pairs) (rnrs mutable-strings)) "
                + "(define (ignore thunk) (call-with-values thunk (lambda ignored #t))) "
                + "(define n 0) (define p (cons 1 2)) (define v (vector 1)) (define s (string #\\a)) "
                + "(define b (make-bytevector 1)) (define h (make-eq-hashtable)) "
                + "(define-record-type cell (fields (mutable item))) (define r (make-cell 1)) "
                + "(and (ignore (lambda () (set! n 42))) (= n 42) "
                + "(ignore (lambda () (set-car! p 40))) (ignore (lambda () (set-cdr! p 2))) "
                + "(= (+ (car p) (cdr p)) 42) (ignore (lambda () (vector-set! v 0 42))) (= (vector-ref v 0) 42) "
                + "(ignore (lambda () (string-set! s 0 #\\z))) (string=? s \"z\") "
                + "(ignore (lambda () (bytevector-u8-set! b 0 42))) (= (bytevector-u8-ref b 0) 42) "
                + "(ignore (lambda () (cell-item-set! r 42))) (= (cell-item r) 42) "
                + "(ignore (lambda () (hashtable-set! h 'k 42))) (= (hashtable-ref h 'k #f) 42) "
                + "(ignore (lambda () (hashtable-delete! h 'k))) (zero? (hashtable-size h)) "
                + "(ignore (lambda () (hashtable-clear! h))) "
                + "(let-values (((q extract) (open-string-output-port))) "
                + "(and (ignore (lambda () (put-string q \"ok\"))) "
                + "(ignore (lambda () (flush-output-port q))) (string=? (extract) \"ok\") "
                + "(ignore (lambda () (close-port q))))))").value));
        }
    }
}
