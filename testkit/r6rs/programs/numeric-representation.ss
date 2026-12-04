#!r6rs
(import (rnrs))
(define (same-real? a b) (if (nan? a) (nan? b) (eqv? a b)))
(define (same-number? a b)
  (and (number? a) (number? b)
       (same-real? (real-part a) (real-part b))
       (same-real? (imag-part a) (imag-part b))))
(write
  (and
    (for-all
      (lambda (radix)
        (for-all
          (lambda (n) (same-number? n (string->number (number->string n radix) radix)))
          '(0.0 -0.0 0.5 1.1 -1.25 1e308 4.9e-324 1.5-0.0i
            -0.0+2.25i +inf.0 -inf.0 +nan.0 1.5+inf.0i -0.0+nan.0i)))
      '(2 8 10 16))
    (for-all
      (lambda (p)
        (for-all (lambda (n) (eqv? n (string->number (number->string n 10 p))))
                 '(0.0 -0.0 1.1 1.5 1e308 4.9e-324 1.5e-323 2.2250738585072014e-308)))
      '(1 2 3 52 53 54 1000))))
(newline)
