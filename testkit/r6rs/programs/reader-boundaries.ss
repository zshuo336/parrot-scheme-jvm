#!r6rs
(import (rnrs))
(define (two? text)
  (let ((p (open-string-input-port (string-append "#!r6rs\n" text))))
    (let* ((a (read p)) (b (read p)))
      (and (not (eof-object? a)) (not (eof-object? b)) (eof-object? (read p))))))
(write
  (and
    (for-all two? '("1#t" "name(2)" "()'x" "\"s\"'x" "1 'x" "#\\a ,x"))
    (for-all (lambda (text) (char? (read (open-string-input-port (string-append "#!r6rs\n" text)))))
             '("#\\'" "#\\`" "#\\,"))))
(newline)
