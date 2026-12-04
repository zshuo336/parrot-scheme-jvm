#!r6rs
(import (rnrs))
(define (input text custom?)
  (let ((source (open-string-input-port (string-append "#!r6rs\n" text))))
    (if custom?
        (make-custom-textual-input-port
          "mantissa" (lambda (b s n)
                       (let ((k (get-string-n! source b s n)))
                         (if (eof-object? k) 0 k)))
          #f #f #f)
        source)))
(write
  (for-all
    (lambda (text expected)
      (and (eqv? (string->number text) expected)
           (for-all (lambda (custom?) (eqv? (read (input text custom?)) expected))
                    '(#f #t))))
    '("1.1|1" "1.25|2" "1.75|2" "7|2" "-1.25|2" "-1.75|2"
      "1.25000000000000001|2" "1.24999999999999999|2"
      "-1.25000000000000001|2" "1.0|0" "-1.0|0"
      "3e-324|1" "-3e-324|1" "1.1|1+1.75|2i")
    '(1.0 1.0 2.0 8.0 -1.0 -2.0 1.5 1.0 -1.5 0.0 -0.0 0.0 -0.0 1.0+2.0i)))
(newline)
