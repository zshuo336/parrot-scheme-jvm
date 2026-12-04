#!r6rs
(import (rnrs))
(write
  (and
    (for-all
      (lambda (text expected) (eqv? (string->number text) expected))
      '("#e1.1|1" "#e1.1|53" "#e1.1|54" "#e1.1|0" "#e1.25000000000000001|2"
        "#e1.1" "#e1.1|1+1.75|2i" "#e1.5|1000")
      '(1 2476979795053773/2251799813685248 9907919180215091/9007199254740992
        0 3/2 11/10 1+2i 3/2))
    (= (string->number "#e1e400|1") (expt 2 1329))
    (= (string->number "#e1e-400|1") (expt 2 -1329))))
(newline)
