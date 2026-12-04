#!r6rs
(import (rnrs))
(write
  (let loop ((exponent -1074))
    (or (> exponent 1023)
        (let ((n (inexact (expt 2.0 exponent))))
          (and (eqv? n (string->number (number->string n)))
               (for-all (lambda (width)
                          (eqv? n (string->number (number->string n 10 width))))
                        '(1 2 3 52 53 54))
               (loop (+ exponent 1)))))))
(newline)
