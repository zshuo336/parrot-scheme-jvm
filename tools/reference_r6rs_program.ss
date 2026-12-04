(import (chezscheme))

(define arguments (cdr (command-line)))
(unless (= (length arguments) 3)
  (error 'reference-r6rs-program "Expected source, strict copy and program paths"))
(define source-path (car arguments))
(define strict-path (cadr arguments))
(define program-path (caddr arguments))

(define (binary-input path)
  (open-file-input-port path (file-options) (buffer-mode block) #f))
(define (binary-output path)
  (open-file-output-port path (file-options no-fail) (buffer-mode block) #f))

; The Chez reader handles comments, quoted names and library component syntax.
; Preserve the main program bytes so its R6RS reader still checks the original text.
(call-with-port (binary-output strict-path)
  (lambda (output)
    (put-bytevector output (string->utf8 "#!r6rs\n"))
    (call-with-port (binary-input source-path)
      (lambda (input) (put-bytevector output (get-bytevector-all input))))))

(let ((input (open-input-file strict-path)))
  (let loop ((start 0))
    (let ((form (read input)))
      (if (and (pair? form) (eq? (car form) 'library))
          (begin
            (eval form (interaction-environment))
            (loop (file-position input)))
          (begin
            (close-input-port input)
            (call-with-port (binary-output program-path)
              (lambda (output)
                (call-with-port (binary-input strict-path)
                  (lambda (binary)
                    (set-port-position! binary start)
                    (let ((remaining (get-bytevector-all binary)))
                      (unless (eof-object? remaining)
                        (put-bytevector output remaining)))))))
            (load-program program-path))))))
