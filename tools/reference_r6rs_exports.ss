(import (chezscheme))

(define libraries
  '(() (base) (unicode) (bytevectors) (lists) (sorting) (control)
    (records syntactic) (records procedural) (records inspection)
    (exceptions) (conditions) (io ports) (io simple) (files) (programs)
    (arithmetic fixnums) (arithmetic flonums) (arithmetic bitwise) (syntax-case)
    (hashtables) (enums) (eval) (mutable-pairs) (mutable-strings) (r5rs)))

(for-each
 (lambda (parts)
   (let* ((library (cons 'rnrs parts))
          (env (environment (append library '((6))))))
     (for-each
      (lambda (name)
        (write library) (display "\t") (write name) (display "\t")
        (cond ((not (top-level-bound? name env)) (display "syntax"))
              ((procedure? (eval name env)) (display "values"))
              (else (error 'exports "unexpected non-procedure value" library name)))
        (newline))
      (list-sort (lambda (a b) (string<? (symbol->string a) (symbol->string b)))
                 (environment-symbols env)))))
 libraries)
