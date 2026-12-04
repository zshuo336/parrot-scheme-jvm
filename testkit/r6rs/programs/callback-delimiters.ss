#!r6rs
(import (rnrs))
(define (input text)
  (let ((source (open-string-input-port (string-append "#!r6rs\n" text))))
    (make-custom-textual-input-port
      "lexical"
      (lambda (buffer start count)
        (let ((n (get-string-n! source buffer start count)))
          (if (eof-object? n) 0 n)))
      #f #f #f)))
(define (reject? text)
  (let ((p (input text)))
    (guard (c ((lexical-violation? c)
               (and (i/o-read-error? c) (eq? p (i/o-error-port c)))))
      (read p)
      #f)))
(write (for-all reject? '("name'x" "1`x" "#t,x" "#\\a,@x" "(a .'x)")))
(newline)
