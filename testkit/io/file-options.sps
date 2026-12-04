(import (rnrs))

(define options
  (vector (file-options)
          (file-options no-create)
          (file-options no-fail)
          (file-options no-create no-fail)
          (file-options no-truncate)
          (file-options no-create no-truncate)
          (file-options no-fail no-truncate)
          (file-options no-create no-fail no-truncate)))

(define (contents name)
  (call-with-port (open-file-input-port name)
    (lambda (in)
      (let ((data (get-bytevector-all in)))
        (if (eof-object? data) '() (bytevector->u8-list data))))))

(define (exercise direction open bits initial)
  (let* ((name (string-append (symbol->string direction) "-" (number->string bits)
                              "-" (symbol->string initial)))
         (result
           (guard (c ((i/o-file-already-exists-error? c)
                      (list 'exists (equal? name (i/o-error-filename c))))
                     ((i/o-file-does-not-exist-error? c)
                      (list 'missing (equal? name (i/o-error-filename c)))))
             (open name (vector-ref options bits) (buffer-mode none)))))
    (write (list direction bits initial
      (if (port? result)
          (call-with-port result
            (lambda (port)
              (let* ((position (port-position port)) (before (contents name)))
                (unless (eq? direction 'input) (put-u8 port 90))
                (list 'opened position before))))
          result)))
    (newline)))

(for-each
  (lambda (direction open)
    (do ((bits 0 (+ bits 1))) ((= bits 8))
      (for-each (lambda (initial) (exercise direction open bits initial)) '(missing present))))
  '(input output duplex)
  (list open-file-input-port open-file-output-port open-file-input/output-port))
