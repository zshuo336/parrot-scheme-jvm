#!r6rs
(library (demo counter (1 2))
  (export version next!)
  (import (rnrs))
  (define version '(1 2))
  (define count 0)
  (define (next!) (set! count (+ count 1)) count))
