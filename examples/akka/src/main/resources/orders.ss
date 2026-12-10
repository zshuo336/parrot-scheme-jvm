(import (rnrs) (parrot actor))

(define total 0)

;; Akka ASK handlers return a message. #f means unhandled and #t continues.
(define (handle-message msg)
  (cond
    ((string=? (message-type-key msg) "order.add.v1")
     (set! total (+ total (string->number (utf8->string (message-payload msg)))))
     (message "order.total.v1" (string->utf8 (number->string total))))
    ((string=? (message-type-key msg) "order.total.v1")
     (message "order.total.v1" (string->utf8 (number->string total))))
    (else #f)))
