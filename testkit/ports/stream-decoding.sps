#!r6rs
(import (rnrs))

(define (observe p)
  (let loop ((seen '()) (budget 96))
    (if (zero? budget) (reverse (cons 'stalled seen))
        (let ((v (guard (c ((i/o-decoding-error? c)
                            (if (eq? p (i/o-error-port c)) -1 'wrong-port))
                           (else 'other-error))
                   (get-char p))))
          (cond ((eof-object? v) (reverse seen))
                ((symbol? v) (reverse (cons v seen)))
                (else (loop (cons (if (char? v) (char->integer v) v) seen)
                            (- budget 1))))))))

(define (open-source source bytes tx)
  (case source
    ((memory) (open-bytevector-input-port bytes tx))
    ((file) (open-file-input-port "octets.bin" (file-options) (buffer-mode none) tx))
    ((callback)
     (let ((raw (open-bytevector-input-port bytes)))
       (transcoded-port
        (make-custom-binary-input-port
         "single-byte"
         (lambda (buf start count)
           (let ((n (get-bytevector-n! raw buf start (min 1 count))))
             (if (eof-object? n) 0 n)))
         #f #f (lambda () (close-port raw))) tx)))))

(define (sample row)
  (let ((id (car row)) (codec (cadr row)) (bytes (caddr row)))
    (call-with-port
     (open-file-output-port "octets.bin" (file-options no-fail))
     (lambda (p) (put-bytevector p bytes)))
    (for-each
     (lambda (mode)
       (let ((tx (make-transcoder (if (eq? codec 'utf8) (utf-8-codec) (utf-16-codec))
                                  (eol-style none) mode)))
         (for-each
          (lambda (source)
            (let ((values
                   (if (eq? source 'direct)
                       (guard (c ((i/o-decoding-error? c) '(decoding-error))
                                 (else '(other-error)))
                         (map char->integer (string->list (bytevector->string bytes tx))))
                       (call-with-port (open-source source bytes tx) observe))))
              (write (append (list id mode source) values)) (newline)))
          '(direct memory file callback))))
     '(ignore replace raise))
    (when (eq? codec 'utf16)
      (write (append (list id 'replace 'bytevector-library)
                     (map char->integer (string->list (utf16->string bytes (endianness big))))))
      (newline))))

(for-each sample (call-with-input-file "cases.scm" read))
