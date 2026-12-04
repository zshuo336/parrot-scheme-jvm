#!r6rs
(import (rnrs))
(write
  (and
    (for-all
      (lambda (radix)
        (for-all
          (lambda (n)
            (let ((text (number->string n radix)))
              (and (eqv? n (string->number text radix))
                   (eqv? (inexact n) (string->number (string-append "#i" text) radix)))))
          '(1/2 3/4 255 -255 1/2+3/4i)))
      '(2 8 10 16))
    (for-all
      (lambda (p)
        (for-all (lambda (n) (eqv? n (string->number (number->string n 10 p))))
                 '(0.0 -0.0 1.1 1.5 1e308 4.9e-324 1.5e-323 2.2250738585072014e-308)))
      '(1 2 3 52 53 54 1000))))
(newline)
