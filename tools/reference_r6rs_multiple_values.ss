#!r6rs
(import (rnrs))

(define (line x) (write x) (newline))
(define (emit-ordinary n expr expected) (line n) (line expr) (line expected))

;; 用可观察的调用识别模型返回的过程。每个观察器都在被测 VM 里执行。
(define (observable term)
  (cond
    ((integer? term) (list '(lambda (v) v) term))
    ((eq? term 'call-with-values)
     (list '(lambda (v) (list (v (lambda () (values)) list)
                              (v (lambda () (values 2 3)) list))) '(() (2 3))))
    ((and (list? term) (= (length term) 3) (eq? (car term) 'lambda)
          (equal? (cadr term) (list (caddr term))) (symbol? (caddr term)))
     (list '(lambda (v) (let ((token (list 'token))) (list (eq? token (v token)) (v 19)))) '(#t 19)))
    (else (error 'observable "多值组中出现未知的模型值" term))))

(define (observe-results expr terms)
  (let ((items (map observable terms)))
    (list
      `(call-with-values (lambda () ,expr)
         (lambda received
           (if (= (length received) ,(length items))
               (map (lambda (observer v) (observer v)) (list ,@(map car items)) received)
               (list 'wrong-count (length received)))))
      (map cadr items))))

(define (observe-locations expr bindings terms)
  ;; 此例的两个位置分别为计数器和捕获该位置的生产者。先保留原返回值，再观察闭包。
  (unless (and (eq? (car expr) 'letrec) (equal? (map car (cadr expr)) '(x f))
               (equal? bindings '((lx-x 2) (lx-f (lambda () (set! lx-x (+ lx-x 1)) (values lx-x lx-x)))))
               (equal? terms '(2)))
    (error 'observe-locations "局部位置与固定模型的显式终态不符" bindings terms))
  (let* ((body (reverse (cddr expr)))
         (last-observation
           `(call-with-values (lambda () ,(car body))
              (lambda results
                (let* ((before x) (next (call-with-values f list)) (after x))
                  (list results before next after))))))
    (list (append (list 'letrec (cadr expr)) (reverse (cons last-observation (cdr body))))
          '((2) 2 (3 3) 3))))

(define (emit-store n initial outcomes)
  (unless (and (eq? (car initial) 'store) (null? (cadr initial))
               (= 3 (length initial)) (= 1 (length outcomes)))
    (error 'emit-store "多值组初态或终态数量与预期不同" n))
  (let ((final (car outcomes)) (expr (caddr initial)))
    (line n)
    (if (eq? (car final) 'unknown)
        (begin (line 'unknown) (line final))
        (begin
          (unless (and (eq? (car final) 'store) (eq? (caaddr final) 'values))
            (error 'emit-store "多值组出现未知终态" final))
          (let ((pair (if (null? (cadr final))
                          (observe-results expr (cdaddr final))
                          (observe-locations expr (cadr final) (cdaddr final)))))
            (line (car pair))
            (line (cadr pair)))))))
