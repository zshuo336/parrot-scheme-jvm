#!r6rs
(import (rnrs))
(define (input text custom?)
  (let ((source (open-string-input-port (string-append "#!r6rs\n" text))))
    (if custom?
        (make-custom-textual-input-port
          "comment" (lambda (b s n)
                      (let ((k (get-string-n! source b s n)))
                        (if (eof-object? k) 0 k)))
          #f #f #f)
        source)))
(write
  (for-all
    (lambda (custom?)
      (for-all
        (lambda (prefix)
          (for-all (lambda (text expected)
                     (equal? (read (input (string-append prefix text) custom?)) expected))
                   '("42" "'x" "X" "#t" "()")
                   '(42 (quote x) X #t ())))
        '("#!r6rs" "#!r6rs#!r6rs" "#|x|##!r6rs")))
    '(#f #t)))
(newline)
