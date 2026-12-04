#!r6rs
(import (rnrs))
(write (for-all (lambda (text) (not (string->number text)))
                '("1/0" "#i1/0" "#i0/0" "#i#x-f/0" "#i1/0+1i")))
(newline)
