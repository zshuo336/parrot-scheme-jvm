# R6RS 官方语法与过程声明索引

本索引从 R6RS 官方最终报告提取。机器可读条目见[r6rs-declarations.json](r6rs-declarations.json)。

本索引保留官方参数名和调用形状，供完整性核对；中文语义、导入库和示例见
[R6RS 语言手册](../R6RS-LANGUAGE-REFERENCE.md)。声明末尾的 procedure 表示过程，
syntax 表示语法。相同过程的不同参数形式分别列出。索引不是当前 VM 的实现声明。

来源 URL 和逐页 SHA-256 保存在同目录的 `r6rs-declarations.json`。

正文中的辅助关键字、记录子句和由模式批量定义的名称还需结合手册阅读；
本提取器不把叙述中的所有标识符误判为公开导出。

## 主报告：r6rs-Z-H-12.html

[官方原文](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-12.html)

```scheme
<number> syntax
<boolean> syntax
<character> syntax
<string> syntax
<bytevector> syntax
<variable> syntax
(<operator> <operand1> ...) syntax
```

## 主报告：r6rs-Z-H-14.html

[官方原文](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-14.html)

```scheme
(define <variable> <expression>) syntax
(define <variable>) syntax
(define (<variable> <formals>) <body>) syntax
(define (<variable> . <formal>) <body>) syntax
(define-syntax <keyword> <expression>) syntax
(quote <datum>) syntax
(lambda <formals> <body>) syntax
(if <test> <consequent> <alternate>) syntax
(if <test> <consequent>) syntax
(set! <variable> <expression>) syntax
(cond <cond clause1> <cond clause2> ...) syntax
=> auxiliary syntax
else auxiliary syntax
(case <key> <case clause1> <case clause2> ...) syntax
(and <test1> ...) syntax
(or <test1> ...) syntax
(let <bindings> <body>) syntax
(let* <bindings> <body>) syntax
(letrec <bindings> <body>) syntax
(letrec* <bindings> <body>) syntax
(let-values <mv-bindings> <body>) syntax
(let*-values <mv-bindings> <body>) syntax
(begin <form> ...) syntax
(begin <expression> <expression> ...) syntax
(eqv? obj1 obj2) procedure
(eq? obj1 obj2) procedure
(equal? obj1 obj2) procedure
(procedure? obj) procedure
(number? obj) procedure
(complex? obj) procedure
(real? obj) procedure
(rational? obj) procedure
(integer? obj) procedure
(real-valued? obj) procedure
(rational-valued? obj) procedure
(integer-valued? obj) procedure
(exact? z) procedure
(inexact? z) procedure
(inexact z) procedure
(exact z) procedure
(= z1 z2 z3 ...) procedure
(< x1 x2 x3 ...) procedure
(> x1 x2 x3 ...) procedure
(<= x1 x2 x3 ...) procedure
(>= x1 x2 x3 ...) procedure
(zero? z) procedure
(positive? x) procedure
(negative? x) procedure
(odd? n) procedure
(even? n) procedure
(finite? x) procedure
(infinite? x) procedure
(nan? x) procedure
(max x1 x2 ...) procedure
(min x1 x2 ...) procedure
(+ z1 ...) procedure
(* z1 ...) procedure
(- z) procedure
(- z1 z2 ...) procedure
(/ z) procedure
(/ z1 z2 ...) procedure
(abs x) procedure
(div-and-mod x1 x2) procedure
(div x1 x2) procedure
(mod x1 x2) procedure
(div0-and-mod0 x1 x2) procedure
(div0 x1 x2) procedure
(mod0 x1 x2) procedure
(gcd n1 ...) procedure
(lcm n1 ...) procedure
(numerator q) procedure
(denominator q) procedure
(floor x) procedure
(ceiling x) procedure
(truncate x) procedure
(round x) procedure
(rationalize x1 x2) procedure
(exp z) procedure
(log z) procedure
(log z1 z2) procedure
(sin z) procedure
(cos z) procedure
(tan z) procedure
(asin z) procedure
(acos z) procedure
(atan z) procedure
(atan x1 x2) procedure
(sqrt z) procedure
(exact-integer-sqrt k) procedure
(expt z1 z2) procedure
(make-rectangular x1 x2) procedure
(make-polar x3 x4) procedure
(real-part z) procedure
(imag-part z) procedure
(magnitude z) procedure
(angle z) procedure
(number->string z) procedure
(number->string z radix) procedure
(number->string z radix precision) procedure
(string->number string) procedure
(string->number string radix) procedure
(not obj) procedure
(boolean? obj) procedure
(boolean=? bool1 bool2 bool3 ...) procedure
(pair? obj) procedure
(cons obj1 obj2) procedure
(car pair) procedure
(cdr pair) procedure
(caar pair) procedure
(cadr pair) procedure
(cdddar pair) procedure
(cddddr pair) procedure
(null? obj) procedure
(list? obj) procedure
(list obj ...) procedure
(length list) procedure
(append list ... obj) procedure
(reverse list) procedure
(list-tail list k) procedure
(list-ref list k) procedure
(map proc list1 list2 ...) procedure
(for-each proc list1 list2 ...) procedure
(symbol? obj) procedure
(symbol->string symbol) procedure
(symbol=? symbol1 symbol2 symbol3 ...) procedure
(string->symbol string) procedure
(char? obj) procedure
(char->integer char) procedure
(integer->char sv) procedure
(char=? char1 char2 char3 ...) procedure
(char<? char1 char2 char3 ...) procedure
(char>? char1 char2 char3 ...) procedure
(char<=? char1 char2 char3 ...) procedure
(char>=? char1 char2 char3 ...) procedure
(string? obj) procedure
(make-string k) procedure
(make-string k char) procedure
(string char ...) procedure
(string-length string) procedure
(string-ref string k) procedure
(string=? string1 string2 string3 ...) procedure
(string<? string1 string2 string3 ...) procedure
(string>? string1 string2 string3 ...) procedure
(string<=? string1 string2 string3 ...) procedure
(string>=? string1 string2 string3 ...) procedure
(substring string start end) procedure
(string-append string ...) procedure
(string->list string) procedure
(list->string list) procedure
(string-for-each proc string1 string2 ...) procedure
(string-copy string) procedure
(vector? obj) procedure
(make-vector k) procedure
(make-vector k fill) procedure
(vector obj ...) procedure
(vector-length vector) procedure
(vector-ref vector k) procedure
(vector-set! vector k obj) procedure
(vector->list vector) procedure
(list->vector list) procedure
(vector-fill! vector fill) procedure
(vector-map proc vector1 vector2 ...) procedure
(vector-for-each proc vector1 vector2 ...) procedure
(error who message irritant1 ...) procedure
(assertion-violation who message irritant1 ...) procedure
(assert <expression>) syntax
(apply proc arg1 ... rest-args) procedure
(call-with-current-continuation proc) procedure
(call/cc proc) procedure
(values obj ...) procedure
(call-with-values producer consumer) procedure
(dynamic-wind before thunk after) procedure
(let <variable> <bindings> <body>) syntax
(quasiquote <qq template>) syntax
unquote auxiliary syntax
unquote-splicing auxiliary syntax
(let-syntax <bindings> <form> ...) syntax
(letrec-syntax <bindings> <form> ...) syntax
(syntax-rules (<literal> ...) <syntax rule> ...) syntax (expand)
_ auxiliary syntax (expand)
... auxiliary syntax (expand)
(identifier-syntax <template>) syntax (expand)
(identifier-syntax (<id1> <template1>) ((set! <id2> <pattern>) <template2>)) syntax (expand)
```

## 标准库报告：r6rs-lib-Z-H-2.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-2.html)

```scheme
(char-upcase char) procedure
(char-downcase char) procedure
(char-titlecase char) procedure
(char-foldcase char) procedure
(char-ci=? char1 char2 char3 ...) procedure
(char-ci<? char1 char2 char3 ...) procedure
(char-ci>? char1 char2 char3 ...) procedure
(char-ci<=? char1 char2 char3 ...) procedure
(char-ci>=? char1 char2 char3 ...) procedure
(char-alphabetic? char) procedure
(char-numeric? char) procedure
(char-whitespace? char) procedure
(char-upper-case? char) procedure
(char-lower-case? char) procedure
(char-title-case? char) procedure
(char-general-category char) procedure
(string-upcase string) procedure
(string-downcase string) procedure
(string-titlecase string) procedure
(string-foldcase string) procedure
(string-ci=? string1 string2 string3 ...) procedure
(string-ci<? string1 string2 string3 ...) procedure
(string-ci>? string1 string2 string3 ...) procedure
(string-ci<=? string1 string2 string3 ...) procedure
(string-ci>=? string1 string2 string3 ...) procedure
(string-normalize-nfd string) procedure
(string-normalize-nfkd string) procedure
(string-normalize-nfc string) procedure
(string-normalize-nfkc string) procedure
```

## 标准库报告：r6rs-lib-Z-H-3.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-3.html)

```scheme
(endianness <endianness symbol>) syntax
(native-endianness) procedure
(bytevector? obj) procedure
(make-bytevector k) procedure
(make-bytevector k fill) procedure
(bytevector-length bytevector) procedure
(bytevector=? bytevector1 bytevector2) procedure
(bytevector-fill! bytevector fill) procedure
(bytevector-copy! source source-start target target-start k) procedure
(bytevector-copy bytevector) procedure
(bytevector-u8-ref bytevector k) procedure
(bytevector-s8-ref bytevector k) procedure
(bytevector-u8-set! bytevector k octet) procedure
(bytevector-s8-set! bytevector k byte) procedure
(bytevector->u8-list bytevector) procedure
(u8-list->bytevector list) procedure
(bytevector-uint-ref bytevector k endianness size) procedure
(bytevector-sint-ref bytevector k endianness size) procedure
(bytevector-uint-set! bytevector k n endianness size) procedure
(bytevector-sint-set! bytevector k n endianness size) procedure
(bytevector->uint-list bytevector endianness size) procedure
(bytevector->sint-list bytevector endianness size) procedure
(uint-list->bytevector list endianness size) procedure
(sint-list->bytevector list endianness size) procedure
(bytevector-u16-ref bytevector k endianness) procedure
(bytevector-s16-ref bytevector k endianness) procedure
(bytevector-u16-native-ref bytevector k) procedure
(bytevector-s16-native-ref bytevector k) procedure
(bytevector-u16-set! bytevector k n endianness) procedure
(bytevector-s16-set! bytevector k n endianness) procedure
(bytevector-u16-native-set! bytevector k n) procedure
(bytevector-s16-native-set! bytevector k n) procedure
(bytevector-u32-ref bytevector k endianness) procedure
(bytevector-s32-ref bytevector k endianness) procedure
(bytevector-u32-native-ref bytevector k) procedure
(bytevector-s32-native-ref bytevector k) procedure
(bytevector-u32-set! bytevector k n endianness) procedure
(bytevector-s32-set! bytevector k n endianness) procedure
(bytevector-u32-native-set! bytevector k n) procedure
(bytevector-s32-native-set! bytevector k n) procedure
(bytevector-u64-ref bytevector k endianness) procedure
(bytevector-s64-ref bytevector k endianness) procedure
(bytevector-u64-native-ref bytevector k) procedure
(bytevector-s64-native-ref bytevector k) procedure
(bytevector-u64-set! bytevector k n endianness) procedure
(bytevector-s64-set! bytevector k n endianness) procedure
(bytevector-u64-native-set! bytevector k n) procedure
(bytevector-s64-native-set! bytevector k n) procedure
(bytevector-ieee-single-native-ref bytevector k) procedure
(bytevector-ieee-single-ref bytevector k endianness) procedure
(bytevector-ieee-double-native-ref bytevector k) procedure
(bytevector-ieee-double-ref bytevector k endianness) procedure
(bytevector-ieee-single-native-set! bytevector k x) procedure
(bytevector-ieee-single-set! bytevector k x endianness) procedure
(bytevector-ieee-double-native-set! bytevector k x) procedure
(bytevector-ieee-double-set! bytevector k x endianness) procedure
(string->utf8 string) procedure
(string->utf16 string) procedure
(string->utf16 string endianness) procedure
(string->utf32 string) procedure
(string->utf32 string endianness) procedure
(utf8->string bytevector) procedure
(utf16->string bytevector endianness) procedure
(utf16->string bytevector endianness endianness-mandatory) procedure
(utf32->string bytevector endianness) procedure
(utf32->string bytevector endianness endianness-mandatory) procedure
```

## 标准库报告：r6rs-lib-Z-H-4.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-4.html)

```scheme
(find proc list) procedure
(for-all proc list1 list2 ... listn) procedure
(exists proc list1 list2 ... listn) procedure
(filter proc list) procedure
(partition proc list) procedure
(fold-left combine nil list1 list2 ...listn) procedure
(fold-right combine nil list1 list2 ...listn) procedure
(remp proc list) procedure
(remove obj list) procedure
(remv obj list) procedure
(remq obj list) procedure
(memp proc list) procedure
(member obj list) procedure
(memv obj list) procedure
(memq obj list) procedure
(assp proc alist) procedure
(assoc obj alist) procedure
(assv obj alist) procedure
(assq obj alist) procedure
(cons* obj1 ... objn obj) procedure
(cons* obj) procedure
```

## 标准库报告：r6rs-lib-Z-H-5.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-5.html)

```scheme
(list-sort proc list) procedure
(vector-sort proc vector) procedure
(vector-sort! proc vector) procedure
```

## 标准库报告：r6rs-lib-Z-H-6.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-6.html)

```scheme
(when <test> <expression1> <expression2> ...) syntax
(unless <test> <expression1> <expression2> ...) syntax
(do ((<variable1> <init1> <step1>) ...) (<test> <expression> ...) <command> ...) syntax
(case-lambda <case-lambda clause> ...) syntax
```

## 标准库报告：r6rs-lib-Z-H-7.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-7.html)

```scheme
(define-record-type <name spec> <record clause>*) syntax
fields auxiliary syntax
mutable auxiliary syntax
immutable auxiliary syntax
parent auxiliary syntax
protocol auxiliary syntax
sealed auxiliary syntax
opaque auxiliary syntax
nongenerative auxiliary syntax
parent-rtd auxiliary syntax
(record-type-descriptor <record name>) syntax
(record-constructor-descriptor <record name>) syntax
(make-record-type-descriptor name parent uid sealed? opaque? fields) procedure
(record-type-descriptor? obj) procedure
(make-record-constructor-descriptor rtd parent-constructor-descriptor protocol) procedure
(record-constructor constructor-descriptor) procedure
(record-predicate rtd) procedure
(record-accessor rtd k) procedure
(record-mutator rtd k) procedure
(record? obj) procedure
(record-rtd record) procedure
(record-type-name rtd) procedure
(record-type-parent rtd) procedure
(record-type-uid rtd) procedure
(record-type-generative? rtd) procedure
(record-type-sealed? rtd) procedure
(record-type-opaque? rtd) procedure
(record-type-field-names rtd) procedure
(record-field-mutable? rtd k) procedure
```

## 标准库报告：r6rs-lib-Z-H-8.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-8.html)

```scheme
(with-exception-handler handler thunk) procedure
(guard (<variable> <cond clause1> <cond clause2> ...) <body>) syntax
=> auxiliary syntax
else auxiliary syntax
(raise obj) procedure
(raise-continuable obj) procedure
&condition condition type
(condition condition1 ...) procedure
(simple-conditions condition) procedure
(condition? obj) procedure
(condition-predicate rtd) procedure
(condition-accessor rtd proc) procedure
(define-condition-type <condition-type> <supertype> <constructor> <predicate> <field-spec1> ...) syntax
&message condition type
(make-message-condition message) procedure
(message-condition? obj) procedure
(condition-message condition) procedure
&warning condition type
(make-warning) procedure
(warning? obj) procedure
&serious condition type
(make-serious-condition) procedure
(serious-condition? obj) procedure
&error condition type
(make-error) procedure
(error? obj) procedure
&violation condition type
(make-violation) procedure
(violation? obj) procedure
&assertion condition type
(make-assertion-violation) procedure
(assertion-violation? obj) procedure
&irritants condition type
(make-irritants-condition irritants) procedure
(irritants-condition? obj) procedure
(condition-irritants condition) procedure
&who condition type
(make-who-condition who) procedure
(who-condition? obj) procedure
(condition-who condition) procedure
&non-continuable condition type
(make-non-continuable-violation) procedure
(non-continuable-violation? obj) procedure
&implementation-restriction condition type
(make-implementation-restriction-violation) procedure
(implementation-restriction-violation? obj) procedure
&lexical condition type
(make-lexical-violation) procedure
(lexical-violation? obj) procedure
&syntax condition type
(make-syntax-violation form subform) procedure
(syntax-violation? obj) procedure
(syntax-violation-form condition) procedure
(syntax-violation-subform condition) procedure
&undefined condition type
(make-undefined-violation) procedure
(undefined-violation? obj) procedure
```

## 标准库报告：r6rs-lib-Z-H-9.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-9.html)

```scheme
&i/o condition type
(make-i/o-error) procedure
(i/o-error? obj) procedure
&i/o-read condition type
(make-i/o-read-error) procedure
(i/o-read-error? obj) procedure
&i/o-write condition type
(make-i/o-write-error) procedure
(i/o-write-error? obj) procedure
&i/o-invalid-position condition type
(make-i/o-invalid-position-error position) procedure
(i/o-invalid-position-error? obj) procedure
(i/o-error-position condition) procedure
&i/o-filename condition type
(make-i/o-filename-error filename) procedure
(i/o-filename-error? obj) procedure
(i/o-error-filename condition) procedure
&i/o-file-protection condition type
(make-i/o-file-protection-error filename) procedure
(i/o-file-protection-error? obj) procedure
&i/o-file-is-read-only condition type
(make-i/o-file-is-read-only-error filename) procedure
(i/o-file-is-read-only-error? obj) procedure
&i/o-file-already-exists condition type
(make-i/o-file-already-exists-error filename) procedure
(i/o-file-already-exists-error? obj) procedure
&i/o-file-does-not-exist condition type
(make-i/o-file-does-not-exist-error filename) procedure
(i/o-file-does-not-exist-error? obj) procedure
&i/o-port condition type
(make-i/o-port-error port) procedure
(i/o-port-error? obj) procedure
(i/o-error-port condition) procedure
(file-options <file-options symbol> ...) syntax
(buffer-mode <buffer-mode symbol>) syntax
(buffer-mode? obj) procedure
(latin-1-codec) procedure
(utf-8-codec) procedure
(utf-16-codec) procedure
(eol-style <eol-style symbol>) syntax
(native-eol-style) procedure
&i/o-decoding condition type
(make-i/o-decoding-error port) procedure
(i/o-decoding-error? obj) procedure
&i/o-encoding condition type
(make-i/o-encoding-error port char) procedure
(i/o-encoding-error? obj) procedure
(i/o-encoding-error-char condition) procedure
(error-handling-mode <error-handling-mode symbol>) syntax
(make-transcoder codec) procedure
(make-transcoder codec eol-style) procedure
(make-transcoder codec eol-style handling-mode) procedure
(native-transcoder) procedure
(transcoder-codec transcoder) procedure
(transcoder-eol-style transcoder) procedure
(transcoder-error-handling-mode transcoder) procedure
(bytevector->string bytevector transcoder) procedure
(string->bytevector string transcoder) procedure
(eof-object) procedure
(eof-object? obj) procedure
(port? obj) procedure
(port-transcoder port) procedure
(textual-port? port) procedure
(binary-port? port) procedure
(transcoded-port binary-port transcoder) procedure
(port-has-port-position? port) procedure
(port-position port) procedure
(port-has-set-port-position!? port) procedure
(set-port-position! port pos) procedure
(close-port port) procedure
(call-with-port port proc) procedure
(input-port? obj) procedure
(port-eof? input-port) procedure
(open-file-input-port filename) procedure
(open-file-input-port filename file-options) procedure
(open-file-input-port filename file-options buffer-mode) procedure
(open-file-input-port filename file-options buffer-mode maybe-transcoder) procedure
(open-bytevector-input-port bytevector) procedure
(open-bytevector-input-port bytevector maybe-transcoder) procedure
(open-string-input-port string) procedure
(standard-input-port) procedure
(current-input-port) procedure
(make-custom-binary-input-port id read! get-position set-position! close) procedure
(make-custom-textual-input-port id read! get-position set-position! close) procedure
(get-u8 binary-input-port) procedure
(lookahead-u8 binary-input-port) procedure
(get-bytevector-n binary-input-port count) procedure
(get-bytevector-n! binary-input-port bytevector start count) procedure
(get-bytevector-some binary-input-port) procedure
(get-bytevector-all binary-input-port) procedure
(get-char textual-input-port) procedure
(lookahead-char textual-input-port) procedure
(get-string-n textual-input-port count) procedure
(get-string-n! textual-input-port string start count) procedure
(get-string-all textual-input-port) procedure
(get-line textual-input-port) procedure
(get-datum textual-input-port) procedure
(output-port? obj) procedure
(flush-output-port output-port) procedure
(output-port-buffer-mode output-port) procedure
(open-file-output-port filename) procedure
(open-file-output-port filename file-options) procedure
(open-file-output-port filename file-options buffer-mode) procedure
(open-file-output-port filename file-options buffer-mode maybe-transcoder) procedure
(open-bytevector-output-port) procedure
(open-bytevector-output-port maybe-transcoder) procedure
(call-with-bytevector-output-port proc) procedure
(call-with-bytevector-output-port proc maybe-transcoder) procedure
(open-string-output-port) procedure
(call-with-string-output-port proc) procedure
(standard-output-port) procedure
(standard-error-port) procedure
(current-output-port) procedure
(current-error-port) procedure
(make-custom-binary-output-port id write! get-position set-position! close) procedure
(make-custom-textual-output-port id write! get-position set-position! close) procedure
(put-u8 binary-output-port octet) procedure
(put-bytevector binary-output-port bytevector) procedure
(put-bytevector binary-output-port bytevector start) procedure
(put-bytevector binary-output-port bytevector start count) procedure
(put-char textual-output-port char) procedure
(put-string textual-output-port string) procedure
(put-string textual-output-port string start) procedure
(put-string textual-output-port string start count) procedure
(put-datum textual-output-port datum) procedure
(open-file-input/output-port filename) procedure
(open-file-input/output-port filename file-options) procedure
(open-file-input/output-port filename file-options buffer-mode) procedure
(open-file-input/output-port filename file-options buffer-mode transcoder) procedure
(make-custom-binary-input/output-port id read! write! get-position set-position! close) procedure
(make-custom-textual-input/output-port id read! write! get-position set-position! close) procedure
(call-with-input-file filename proc) procedure
(call-with-output-file filename proc) procedure
(with-input-from-file filename thunk) procedure
(with-output-to-file filename thunk) procedure
(open-input-file filename) procedure
(open-output-file filename) procedure
(close-input-port input-port) procedure
(close-output-port output-port) procedure
(read-char) procedure
(read-char textual-input-port) procedure
(peek-char) procedure
(peek-char textual-input-port) procedure
(read) procedure
(read textual-input-port) procedure
(write-char char) procedure
(write-char char textual-output-port) procedure
(newline) procedure
(newline textual-output-port) procedure
(display obj) procedure
(display obj textual-output-port) procedure
(write obj) procedure
(write obj textual-output-port) procedure
```

## 标准库报告：r6rs-lib-Z-H-10.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-10.html)

```scheme
(file-exists? filename) procedure
(delete-file filename) procedure
```

## 标准库报告：r6rs-lib-Z-H-11.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-11.html)

```scheme
(command-line) procedure
(exit) procedure
(exit obj) procedure
```

## 标准库报告：r6rs-lib-Z-H-12.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-12.html)

```scheme
(fixnum? obj) procedure
(fixnum-width) procedure
(least-fixnum) procedure
(greatest-fixnum) procedure
(fx=? fx1 fx2 fx3 ...) procedure
(fx>? fx1 fx2 fx3 ...) procedure
(fx<? fx1 fx2 fx3 ...) procedure
(fx>=? fx1 fx2 fx3 ...) procedure
(fx<=? fx1 fx2 fx3 ...) procedure
(fxzero? fx) procedure
(fxpositive? fx) procedure
(fxnegative? fx) procedure
(fxodd? fx) procedure
(fxeven? fx) procedure
(fxmax fx1 fx2 ...) procedure
(fxmin fx1 fx2 ...) procedure
(fx+ fx1 fx2) procedure
(fx* fx1 fx2) procedure
(fx- fx1 fx2) procedure
(fx- fx) procedure
(fxdiv-and-mod fx1 fx2) procedure
(fxdiv fx1 fx2) procedure
(fxmod fx1 fx2) procedure
(fxdiv0-and-mod0 fx1 fx2) procedure
(fxdiv0 fx1 fx2) procedure
(fxmod0 fx1 fx2) procedure
(fx+/carry fx1 fx2 fx3) procedure
(fx-/carry fx1 fx2 fx3) procedure
(fx*/carry fx1 fx2 fx3) procedure
(fxnot fx) procedure
(fxand fx1 ...) procedure
(fxior fx1 ...) procedure
(fxxor fx1 ...) procedure
(fxif fx1 fx2 fx3) procedure
(fxbit-count fx) procedure
(fxlength fx) procedure
(fxfirst-bit-set fx) procedure
(fxbit-set? fx1 fx2) procedure
(fxcopy-bit fx1 fx2 fx3) procedure
(fxbit-field fx1 fx2 fx3) procedure
(fxcopy-bit-field fx1 fx2 fx3 fx4) procedure
(fxarithmetic-shift fx1 fx2) procedure
(fxarithmetic-shift-left fx1 fx2) procedure
(fxarithmetic-shift-right fx1 fx2) procedure
(fxrotate-bit-field fx1 fx2 fx3 fx4) procedure
(fxreverse-bit-field fx1 fx2 fx3) procedure
(flonum? obj) procedure
(real->flonum x) procedure
(fl=? fl1 fl2 fl3 ...) procedure
(fl<? fl1 fl2 fl3 ...) procedure
(fl<=? fl1 fl2 fl3 ...) procedure
(fl>? fl1 fl2 fl3 ...) procedure
(fl>=? fl1 fl2 fl3 ...) procedure
(flinteger? fl) procedure
(flzero? fl) procedure
(flpositive? fl) procedure
(flnegative? fl) procedure
(flodd? ifl) procedure
(fleven? ifl) procedure
(flfinite? fl) procedure
(flinfinite? fl) procedure
(flnan? fl) procedure
(flmax fl1 fl2 ...) procedure
(flmin fl1 fl2 ...) procedure
(fl+ fl1 ...) procedure
(fl* fl1 ...) procedure
(fl- fl1 fl2 ...) procedure
(fl- fl) procedure
(fl/ fl1 fl2 ...) procedure
(fl/ fl) procedure
(flabs fl) procedure
(fldiv-and-mod fl1 fl2) procedure
(fldiv fl1 fl2) procedure
(flmod fl1 fl2) procedure
(fldiv0-and-mod0 fl1 fl2) procedure
(fldiv0 fl1 fl2) procedure
(flmod0 fl1 fl2) procedure
(flnumerator fl) procedure
(fldenominator fl) procedure
(flfloor fl) procedure
(flceiling fl) procedure
(fltruncate fl) procedure
(flround fl) procedure
(flexp fl) procedure
(fllog fl) procedure
(fllog fl1 fl2) procedure
(flsin fl) procedure
(flcos fl) procedure
(fltan fl) procedure
(flasin fl) procedure
(flacos fl) procedure
(flatan fl) procedure
(flatan fl1 fl2) procedure
(flsqrt fl) procedure
(flexpt fl1 fl2) procedure
&no-infinities condition type
(make-no-infinities-violation obj) procedure
(no-infinities-violation? obj) procedure
&no-nans condition type
(make-no-nans-violation obj) procedure
(no-nans-violation? obj) procedure
(fixnum->flonum fx) procedure
(bitwise-not ei) procedure
(bitwise-and ei1 ...) procedure
(bitwise-ior ei1 ...) procedure
(bitwise-xor ei1 ...) procedure
(bitwise-if ei1 ei2 ei3) procedure
(bitwise-bit-count ei) procedure
(bitwise-length ei) procedure
(bitwise-first-bit-set ei) procedure
(bitwise-bit-set? ei1 ei2) procedure
(bitwise-copy-bit ei1 ei2 ei3) procedure
(bitwise-bit-field ei1 ei2 ei3) procedure
(bitwise-copy-bit-field ei1 ei2 ei3 ei4) procedure
(bitwise-arithmetic-shift ei1 ei2) procedure
(bitwise-arithmetic-shift-left ei1 ei2) procedure
(bitwise-arithmetic-shift-right ei1 ei2) procedure
(bitwise-rotate-bit-field ei1 ei2 ei3 ei4) procedure
(bitwise-reverse-bit-field ei1 ei2 ei3) procedure
```

## 标准库报告：r6rs-lib-Z-H-13.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-13.html)

```scheme
(make-variable-transformer proc) procedure
(syntax-case <expression> (<literal> ...) <syntax-case clause> ...) syntax
_ auxiliary syntax
... auxiliary syntax
(syntax <template>) syntax
(identifier? obj) procedure
(bound-identifier=? id1 id2) procedure
(free-identifier=? id1 id2) procedure
(syntax->datum syntax-object) procedure
(datum->syntax template-id datum) procedure
(generate-temporaries l) procedure
(with-syntax ((<pattern> <expression>) ...) <body>) syntax
(quasisyntax <template>) syntax
unsyntax auxiliary syntax
unsyntax-splicing auxiliary syntax
(syntax-violation who message form) procedure
(syntax-violation who message form subform) procedure
```

## 标准库报告：r6rs-lib-Z-H-14.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-14.html)

```scheme
(make-eq-hashtable) procedure
(make-eq-hashtable k) procedure
(make-eqv-hashtable) procedure
(make-eqv-hashtable k) procedure
(make-hashtable hash-function equiv) procedure
(make-hashtable hash-function equiv k) procedure
(hashtable? hashtable) procedure
(hashtable-size hashtable) procedure
(hashtable-ref hashtable key default) procedure
(hashtable-set! hashtable key obj) procedure
(hashtable-delete! hashtable key) procedure
(hashtable-contains? hashtable key) procedure
(hashtable-update! hashtable key proc default) procedure
(hashtable-copy hashtable) procedure
(hashtable-copy hashtable mutable) procedure
(hashtable-clear! hashtable) procedure
(hashtable-clear! hashtable k) procedure
(hashtable-keys hashtable) procedure
(hashtable-entries hashtable) procedure
(hashtable-equivalence-function hashtable) procedure
(hashtable-hash-function hashtable) procedure
(hashtable-mutable? hashtable) procedure
(equal-hash obj) procedure
(string-hash string) procedure
(string-ci-hash string) procedure
(symbol-hash symbol) procedure
```

## 标准库报告：r6rs-lib-Z-H-15.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-15.html)

```scheme
(make-enumeration symbol-list) procedure
(enum-set-universe enum-set) procedure
(enum-set-indexer enum-set) procedure
(enum-set-constructor enum-set) procedure
(enum-set->list enum-set) procedure
(enum-set-member? symbol enum-set) procedure
(enum-set-subset? enum-set1 enum-set2) procedure
(enum-set=? enum-set1 enum-set2) procedure
(enum-set-union enum-set1 enum-set2) procedure
(enum-set-intersection enum-set1 enum-set2) procedure
(enum-set-difference enum-set1 enum-set2) procedure
(enum-set-complement enum-set) procedure
(enum-set-projection enum-set1 enum-set2) procedure
(define-enumeration <type-name> (<symbol> ...) <constructor-syntax>) syntax
```

## 标准库报告：r6rs-lib-Z-H-17.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-17.html)

```scheme
(eval expression environment) procedure
(environment import-spec ...) procedure
```

## 标准库报告：r6rs-lib-Z-H-18.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-18.html)

```scheme
(set-car! pair obj) procedure
(set-cdr! pair obj) procedure
```

## 标准库报告：r6rs-lib-Z-H-19.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-19.html)

```scheme
(string-set! string k char) procedure
(string-fill! string char) procedure
```

## 标准库报告：r6rs-lib-Z-H-20.html

[官方原文](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-20.html)

```scheme
(exact->inexact z) procedure
(inexact->exact z) procedure
(quotient n1 n2) procedure
(remainder n1 n2) procedure
(modulo n1 n2) procedure
(delay <expression>) syntax
(force promise) procedure
(null-environment n) procedure
(scheme-report-environment n) procedure
```

共提取 748 条声明形式；这不是独立导出名称数量，也不是符合性测试数量。
