#!r6rs
(import (rnrs))
(define (input text custom?)
  (let ((source (open-string-input-port (string-append "#!r6rs\n" text))))
    (if custom?
        (make-custom-textual-input-port
          "nonfinite" (lambda (b s n)
                        (let ((k (get-string-n! source b s n)))
                          (if (eof-object? k) 0 k)))
          #f #f #f)
        source)))
(define (same-number? a b)
  (define (same-real? a b) (if (nan? a) (nan? b) (eqv? a b)))
  (and (same-real? (real-part a) (real-part b))
       (same-real? (imag-part a) (imag-part b))))
(write
  (for-all
    (lambda (prefix radix)
      (for-all
        (lambda (text)
          (let* ((source (string-append prefix text))
                 (body (if (= (string-length prefix) 4) (string-append "#i" text) text))
                 (expected (string->number body)))
            (and (same-number? (string->number source) expected)
                 (same-number? (string->number body radix) expected)
                 (for-all (lambda (custom?)
                            (same-number? (read (input source custom?)) expected))
                          '(#f #t)))))
        '("+inf.0" "-inf.0" "+nan.0" "-nan.0" "+inf.0i" "1+inf.0i" "+inf.0@0")))
    '("#b" "#o" "#d" "#x" "#i#b" "#i#o" "#i#d" "#i#x")
    '(2 8 10 16 2 8 10 16)))
(newline)
