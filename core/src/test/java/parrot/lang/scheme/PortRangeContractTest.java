package parrot.lang.scheme;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PortRangeContractTest {
    private static final String PREFIX="(import (rnrs) (rnrs mutable-strings)) "
        +"(define (rejected thunk) (guard (c ((assertion-violation? c) #t) (else #f)) (thunk) #f)) ";
    private void yes(String source) {
        assertEquals("#t",new Engine().evaluate("port-range.ss",PREFIX+source).value.toString());
    }
    @Test void allInvalidOctetsRaiseAnAssertionWithoutWriting() {
        yes("(let-values (((p extract) (open-bytevector-output-port))) "
            +"(and (for-all (lambda (n) (rejected (lambda () (put-u8 p n)))) "
            +"(list -1 256 (expt 2 100) (- (expt 2 100)) 1.0 1/2 #f)) "
            +"(zero? (bytevector-length (extract))) "
            +"(begin (put-u8 p 0) (put-u8 p 255) (equal? (extract) #vu8(0 255)))))");
    }
    @Test void invalidBinaryWriteSlicesAreRejectedBeforeOutput() {
        yes("(let-values (((p extract) (open-bytevector-output-port))) "
            +"(and (for-all (lambda (args) (rejected (lambda () (apply put-bytevector p #vu8(1 2) args)))) "
            +"(list (list (expt 2 100)) (list (expt 2 100) 0) (list 0 (expt 2 100)) "
            +"'(3 0) '(1 2) '(-1 0) '(0 -1) '(0 1.0) '(1.0))) "
            +"(zero? (bytevector-length (extract))) "
            +"(begin (put-bytevector p #vu8(1 2) 2 0) (put-bytevector p #vu8(1 2) 1) (equal? (extract) #vu8(2)))))");
    }
    @Test void invalidTextWriteSlicesAreRejectedBeforeOutput() {
        yes("(let-values (((p extract) (open-string-output-port))) "
            +"(and (for-all (lambda (args) (rejected (lambda () (apply put-string p \"A\\x1f600;\" args)))) "
            +"(list (list (expt 2 100)) (list (expt 2 100) 0) (list 0 (expt 2 100)) "
            +"'(3 0) '(1 2) '(-1 0) '(0 -1) '(0 1.0) '(1.0))) "
            +"(string=? (extract) \"\") "
            +"(begin (put-string p \"A\\x1f600;\" 2 0) (put-string p \"A\\x1f600;\" 1) (string=? (extract) \"\\x1f600;\"))))");
    }
    @Test void invalidBinaryReadSlicesPreserveInputAndTarget() {
        yes("(define p (open-bytevector-input-port #vu8(7 8))) (define b (make-bytevector 2 9)) "
            +"(and (for-all (lambda (args) (rejected (lambda () (apply get-bytevector-n! p b args)))) "
            +"(list (list (expt 2 100) 0) (list 0 (expt 2 100)) '(3 0) '(1 2) '(-1 0) '(0 -1) '(0 1.0) '(1.0 0))) "
            +"(equal? b #vu8(9 9)) (= (get-bytevector-n! p b 2 0) 0) (= (get-u8 p) 7) "
            +"(= (get-bytevector-n! p b 1 1) 1) (equal? b #vu8(9 8)))");
    }
    @Test void invalidTextReadSlicesPreserveInputAndTarget() {
        yes("(define p (open-string-input-port \"A\\x1f600;\")) (define b (make-string 2 #\\.)) "
            +"(and (for-all (lambda (args) (rejected (lambda () (apply get-string-n! p b args)))) "
            +"(list (list (expt 2 100) 0) (list 0 (expt 2 100)) '(3 0) '(1 2) '(-1 0) '(0 -1) '(0 1.0) '(1.0 0))) "
            +"(string=? b \"..\") (= (get-string-n! p b 2 0) 0) (char=? (get-char p) #\\A) "
            +"(= (get-string-n! p b 1 1) 1) (string=? b \".\\x1f600;\"))");
    }
    @Test void invalidRangesNeverInvokeCustomCallbacks() {
        yes("(define calls 0) (define (unexpected . args) (set! calls (+ calls 1)) (raise 'unexpected)) "
            +"(define p (make-custom-binary-input/output-port \"binary\" unexpected unexpected #f #f #f)) "
            +"(define q (make-custom-textual-input/output-port \"text\" unexpected unexpected #f #f #f)) "
            +"(and (rejected (lambda () (put-u8 p (expt 2 100)))) "
            +"(rejected (lambda () (put-bytevector p #vu8(1) 0 (expt 2 100)))) "
            +"(rejected (lambda () (put-string q \"A\" 0 (expt 2 100)))) "
            +"(rejected (lambda () (get-bytevector-n! p (make-bytevector 1) 0 (expt 2 100)))) "
            +"(rejected (lambda () (get-string-n! q (make-string 1) 0 (expt 2 100)))) (= calls 0))");
    }
    @Test void oversizedCountsReturnAvailableDataOrEof() {
        yes("(define n (expt 2 100)) (define p (open-bytevector-input-port #vu8(1))) "
            +"(define q (open-string-input-port \"a\\x1f600;\")) "
            +"(and (equal? (get-bytevector-n p n) #vu8(1)) (eof-object? (get-bytevector-n p n)) "
            +"(equal? (get-string-n q n) \"a\\x1f600;\") (eof-object? (get-string-n q n)))");
    }
    @Test void oversizedCountStopsAtFirstCallbackEof() {
        yes("(define calls 0) (define (read! s start count) (set! calls (+ calls 1)) "
            +"(case calls ((1) (string-set! s start #\\Q) 1) ((2) 0) (else (raise 'extra-read)))) "
            +"(define p (make-custom-textual-input-port \"partial\" read! #f #f #f)) "
            +"(and (rejected (lambda () (get-string-n p -1))) (rejected (lambda () (get-string-n p 1.0))) "
            +"(string=? (get-string-n p 0) \"\") (= calls 0) "
            +"(string=? (get-string-n p 1048577) \"Q\") (= calls 2))");
    }
    @Test void actualResultLimitRetainsNextByteForTheCaller() {
        yes("(define remaining 1048577) (define (read! b start count) "
            +"(let ((n (min remaining count))) (set! remaining (- remaining n)) n)) "
            +"(define p (make-custom-binary-input-port \"bounded\" read! #f #f #f)) "
            +"(and (guard (c ((implementation-restriction-violation? c) #t)) "
            +"(get-bytevector-n p 1048577) #f) (zero? (get-u8 p)) (eof-object? (get-u8 p)))");
    }
    @Test void requestingExactlyTheLimitDoesNotLookAhead() {
        yes("(define remaining 1048576) (define (read! b start count) "
            +"(when (zero? remaining) (raise 'extra-read)) "
            +"(let ((n (min remaining count))) (set! remaining (- remaining n)) n)) "
            +"(define p (make-custom-binary-input-port \"bounded\" read! #f #f #f)) "
            +"(= (bytevector-length (get-bytevector-n p 1048576)) 1048576)");
    }
}
