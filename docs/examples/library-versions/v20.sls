#!r6rs
(library (demo counter (2 0))
  (export version next!)
  (import (rnrs))
  (define version '(2 0))
  (define count 0)
  (define (next!) (set! count (+ count 1)) count))
