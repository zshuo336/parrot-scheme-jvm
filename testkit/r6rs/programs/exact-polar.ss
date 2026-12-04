#!r6rs
(import (rnrs))
(define (reject? text)
  (let ((p (open-string-input-port (string-append "#!r6rs\n" text))))
    (and (not (string->number text))
         (guard (c ((lexical-violation? c) (and (i/o-read-error? c) (eq? p (i/o-error-port c)))))
           (read p) #f))))
(write
  (and
    (for-all reject? '("#e1@1" "#e1.0@1" "#e1@1.1|2"))
    (for-all (lambda (text) (eqv? (string->number text) 0)) '("#e0@1" "#e0.0@-1"))
    (eqv? (string->number "#e1.5@0") 3/2)))
(newline)
