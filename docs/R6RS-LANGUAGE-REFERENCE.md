# R6RS 完整语法、语义清单与中文使用手册

独立 JVM 版 · 2026-12-04

本文覆盖 R6RS 主报告、全部标准库及 R5RS 兼容库的语言使用范围。它是中文解释性手册，不是逐字译本；形式语法、边界条件和实现检查责任以官方报告为准。遇到冲突以官方定义为准，不把本手册中的项目限制冒充标准。

各过程的调用形式可查声明索引。主报告和库报告的 82 条官方勘误另有按章节排列的中文说明及离线原文。[示例目录](../examples/README.md) · [官方声明索引](reference/R6RS-DECLARATIONS.md) · [官方勘误中文索引](reference/R6RS-ERRATA.md)

## 目录

1. 标准来源与范围
2. 第一个程序与基本阅读规则
3. 词法、字面量与 datum
4. 类型、绑定、求值和内存语义
5. 表达式、定义和全部基本语法
6. 宏、语法对象和展开阶段
7. 库、导入、导出与程序结构
8. 基础库的数据与过程
9. Unicode、字节向量、列表和排序
10. 记录
11. 异常与条件
12. 端口、文件、输入输出与进程
13. fixnum、flonum 和位运算
14. 哈希表、枚举和 eval
15. 可变性与 R5RS 兼容
16. 完整标准库清单
17. 组合示例与常见错误
18. 实现检查清单与迁移政策

## 1. 标准来源与范围

依据 2007-09-26 发布的最终 R6RS：

- [主报告及目录](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-2.html)：数值、词法/datum、语义、库、顶层程序、展开、基础库和形式语义。
- [标准库报告及目录](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-1.html)：Unicode、字节向量、记录、异常、I/O、算术、syntax-case、哈希表、枚举等。
- [主报告形式语法](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-7.html)和[形式语义](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-15.html)。

R6RS 包括主报告和标准库报告，不能只实现 `lambda`、`if`、列表就宣称兼容。R6RS 与 R7RS-small 是不同标准，R6RS 不是所有方面都更小：记录、条件系统、过程式卫生宏和展开阶段必须单独落实。


本手册的记号：`expr` 是表达式；`id` 是标识符；`body ...` 是主体；`[参数]` 表示文字说明中的可选参数，不是要求用户输入方括号；语法示例中的方括号可作为与圆括号配对的实际 Scheme 括号。`=>` 在注释里表示结果，程序语法中的 `=>` 则按 cond/guard 规则解释。

## 2. 第一个程序与基本阅读规则

完整 R6RS 程序先导入库，再写定义和表达式：

```scheme
#!r6rs
(import (rnrs (6)))

(define (square x) (* x x))
(display (square 12))
(newline)                         ; 输出 144
```

`(rnrs (6))` 是组合库。通常也可写 `(rnrs)`，省略版本表示由实现的库解析策略选择匹配版本；需要可追溯时保留 `(6)`。文件后缀与启动命令由实现规定，不是 R6RS 语法。

- 过程调用是 `(过程 参数 ...)`：`(+ 1 2)`、`(square 4)`。
- 嵌套调用由括号表达，不依赖运算符优先级：`(* (+ 1 2) 3)` 得到 9。
- `;` 开始行注释，空白和缩进不改变程序结构。
- 字符串用双引号，符号数据用 quote：`"hello"` 与 `'hello` 不同。
- `?` 常表示谓词，`!` 常表示修改；这是命名惯例，不是类型系统。
- 标准代码不要依赖 REPL 隐式导入；库搜索路径、交互环境和脚本路径是实现的启动约定。

## 3. 词法、字面量与 datum

### 3.1 大小写、标识符和分隔

标识符区分大小写，`count`、`Count` 是不同名称。Unicode 标识符允许符合标准分类的字符，例：`总数`、`λ`。符号与变量共用标识符写法，但 `'总数` 表示符号对象，`总数` 表示读取绑定。

ASCII 普通首字符为字母及 `! $ % & * / : < = > ? ^ _ ~`，后续还允许数字、`+ - . @`。特殊独立标识符包括 `+`、`-`、`...`，以及以 `->` 开始并满足后续规则的名称。Unicode 分类规则见官方词法产生式，不能简单用 Java 标识符规则代替。

标识符可包含 `\x十六进制;` 转义，例如 `H\x65;llo` 就是 `Hello`。R6RS 不使用 R7RS 的竖线包围标识符 `|a b|`。圆括号、方括号、双引号、分号、`#` 和标准空白构成分隔；`{`、`}` 保留。数字、标识符、字符、布尔和独立点号必须正确终止，不能随意粘连。

### 3.2 空白、换行和注释

支持 Unicode 标准规定的空白。换行包括 LF、CR、CRLF、NEL、CR+NEL、U+2028；CRLF 和 CR+NEL 各算一个换行。段落分隔也影响注释结束，源码位置须遵循标准。

```scheme
; 行注释
#| 块注释，可嵌套 #| 内层 |# 外层 |#
#;(+ 1 2)                       ; 丢弃后面的一个完整 datum
#!r6rs                          ; 标明后续采用 R6RS 词法，也作为注释
```

`#;` 不是“注释到行尾”，而是连同后续一个 datum 一起跳过。标准模式不能任意添加词法或 datum 扩展；其他 `#!标识符` 可用作实现扩展模式声明。项目扩展必须与标准模式分开。

### 3.3 布尔、字符和字符串

R6RS 第 4 章把数据的外部表示称为数据语法（datum syntax）。词法产生式中使用的具名码位有 U+0009、U+000A、U+000D、U+000B、U+000C、U+0020、U+0085、U+2028 和 U+2029。每个码位是否可以出现在标识符、空白或换行处，分别由相应产生式决定。

字符字面量保留大小写。十六进制字符以小写 `#\x` 引入，其后的十六进制数字允许大写和小写，例如 `#\xAf` 与 `#\xaF` 表示同一个字符。

布尔：`#t #T #f #F`。只有假对象为假；0、空字符串和空列表都是真值。

字符写作 `#\a`、`#\中`、`#\x1F600`。字符是 Unicode 标量值，不是 UTF-16 的一个 char；范围 0—U+10FFFF，排除代理区 D800—DFFF。标准命名字符完整列表：`nul`、`alarm`、`backspace`、`tab`、`linefeed`、`newline`、`vtab`、`page`、`return`、`esc`、`space`、`delete`。名称区分大小写；`newline` 保留兼容但推荐 `linefeed`。

字符串：`"你好"`、`"第一行\n第二行"`、`"\x1F600;"`。完整转义为 `\a \b \t \n \v \f \r \" \\`、`\x标量值;` 以及反斜线加行内空白、换行、行内空白的续行。续行不产生字符；非转义换行规范成 LF。未知转义是词法错误，不能默默保留。

### 3.4 数值字面量完整类别

十进制小数点后可以有零个数字，也可以接指数。`12.` 表示 12.0，`12.e1` 表示 120.0，这两种拼写使用同一条小数产生式。

```scheme
42 -17 +3                  ; 默认精确整数
3/4 -22/7                  ; 精确有理数
3.5 .25 2. 1e3             ; 默认非精确数
#e1.25                     ; 精确数 5/4
#i42                       ; 非精确整数值
#b1010 #o12 #d10 #xA        ; 基数 2/8/10/16
#e#xA #x#eA                ; 精确性与基数前缀可交换
1+2i 1-2i +i -i 2@0        ; 直角坐标和极坐标复数
+inf.0 -inf.0 +nan.0       ; 非精确无穷及 NaN
1.1|53                     ; 指定有效位精度的非精确表示
1.0s0 1.0f0 1.0d0 1.0l0   ; 精度相关指数标记
```

指数标记为 `e s f d l` 及大写。精确性为 `#e/#i`，基数前缀为 `#b/#o/#d/#x`，相关字母大小写不敏感。小数点、指数和有效位语法只用于十进制。分母不能为 0；精确无穷不存在。具体浮点精度映射、数值实现限制须查实现说明。完整各基数的产生式、复数实虚部组合和 mantissa width 见官方第 4.2.1 节，不能仅按上述样例正则实现 Reader。

默认 CLI 和 Java Engine 可计算 `(bitwise-length (expt 2 65536))`，结果为 `65537`。分子和分母分别按位宽检查。每个运行实例的单个整数幅度须能放入宿主分配预算，并受 Java BigInteger 的索引范围约束。运算还计入累计分配和工作预算，调用方可通过 Java 的 ResourceLimits 调整。普通输入、字符串转数和端口读取均可读取超过 65,536 位的数；单个数字记号仍有 1 Mi 字符上限，源文件另有字节限制。超出表示范围产生实现限制条件，宿主累计资源耗尽则结束本次求值。

显式有效位宽会影响数值：`1.1|2`按两位二进制有效数字舍入为1.0，
`1.75|2`在中点取偶后为2.0；`#e1.1|2`为精确整数1，不能忽略后缀。
`+inf.0`和`+nan.0`可出现在其它基数前缀下，如`#x+inf.0`。
`#!r6rs`是注释，`#!r6rs42`读成42；`name'x`则缺少合法分隔符，应拒绝。
本实现的精度回退、资源上限和验证边界见[词法与数值文本](../testkit/r6rs/reader-grammar.json)。

### 3.5 列表、点对、向量与字节向量

向量和字节向量的元素之间只能出现 datum 和词法分隔。独立的点号只用于列表，例如 `(a . (b))` 表示 `(a b)`。`#(a . (b))` 和 `#vu8(1 . ())` 都是词法错误。向量元素可以是点对，如 `'#((a . b))`，也可以是以点开头的数字，如 `'#(.5)`。

```scheme
'()                        ; 空列表
'(a b c)                   ; 正规列表
'(a . b)                   ; Pair，cdr 为符号 b
'(a b . c)                 ; 非正规列表
'[a b c]                   ; 方括号必须正确配对
'#(1 a "x")                ; 向量 datum，表达式中仍需 quote
#vu8(0 127 255)             ; R6RS 字节向量，可自求值
```

正规列表是以空列表结尾的 Pair 链。点号前须有元素，点号后恰好一个 datum。`(a b)` 在表达式位置是调用，不是自动创建数据列表；引用后才是数据。向量 `#(...)` 不能按 R7RS 规则直接当自求值表达式；使用 quote 或 `vector`。

R6RS 字节向量前缀为 **`#vu8`**，不是 `#u8`。八位无符号元素范围为 0—255。R6RS 标准 datum 没有 `#0=`/`#0#` 共享图标签；若需要循环图读写，应列为扩展，不能误列标准必需项。

### 3.6 全部缩写与 datum 结构

```scheme
'x       ; (quote x)
`x       ; (quasiquote x)
,x       ; (unquote x)，只能在合适 quasiquote 上下文
,@x      ; (unquote-splicing x)
#'x      ; (syntax x)
#`x      ; (quasisyntax x)
#,x      ; (unsyntax x)
#,@x     ; (unsyntax-splicing x)
```

datum 包括布尔、数值、字符、字符串、符号、列表/点对、向量、字节向量和上述缩写对应的结构。合法 datum 不一定是合法表达式；例如空列表、未引用符号列表和宏模板须在相应上下文解释。

## 4. 类型、绑定、求值和内存语义

### 4.1 类型模型

标准对象包括布尔、数值、字符、字符串、符号、Pair/空表、向量、字节向量、过程、记录、条件、端口、哈希表、枚举集以及库定义的对象。动态类型不等于没有类型检查。续体通过过程接口调用，语法对象属于展开期操作对象。

数值塔是整数 ⊆ 有理数 ⊆ 实数 ⊆ 复数 ⊆ 数；精确性是独立维度。`3.0` 可满足 `integer?`，但不是精确整数。`fixnum` 是实现范围内的精确整数，`flonum` 是特定非精确实数表示，不等于所有整数和实数。

### 4.2 词法作用域和存储位置

变量绑定对应位置，读取取当前值，`set!` 修改位置；闭包捕获定义处的绑定。新调用创建新参数绑定，共享同一绑定的闭包会看到修改。

```scheme
(define (make-counter)
  (let ([n 0])
    (lambda () (set! n (+ n 1)) n)))
(define next (make-counter))
(next) ; 1
(next) ; 2
```

新构造的可变对象有独立位置；字面量、常量共享及允许的对象身份有标准限制。不要用 eq? 判断一般数值大小，也不要修改引用的常量。

### 4.3 求值顺序、结果与未指定行为

调用的操作符和各操作数求值顺序未指定，但效果须与某种顺序求值一致；不要写依赖它们相对修改顺序的可移植程序。项目当前选择从左到右，是实现策略。`begin`、主体表达式、`let*`、`letrec*` 等自身另有顺序规则。

表达式可返回零个、一个或多个值，`values` 不是创建列表。普通单值上下文只能按标准接收所需值数，错误或未指定场景不能当隐式打包。未指定结果不应拿来比较或用于业务判断；`set!`、很多输出/修改操作的结果没有有用的可移植含义。

### 4.4 尾调用、动态范围与异常

正确尾递归是标准要求。尾位置包括 lambda 主体的最后表达式、条件选中分支、相关序列/绑定主体等；不能让深尾递归不断增长 JVM 调用栈。续体保存的是后续计算和动态上下文，不是数据库快照。

动态范围涉及异常处理器和 dynamic-wind；改变控制流可能退出和重新进入动态范围。语言异常、语法错误、实现限制与 I/O 错误有标准条件类型。标准对“必须检测”“应该检测”和未指定行为有不同责任，不能把所有情况都定义为 Java 异常或强行统一。

## 5. 表达式、定义和全部基本语法

本章主要来自 `(rnrs base (6))`；`when/unless/do/case-lambda` 来自 `(rnrs control (6))`，组合库已包含这些。

### 5.1 变量、常量与 quote

宏展开中的 `bound-identifier=?` 检查标识符的名称和引入标记。两个同名输入标识符即使引用不同的局部绑定，也可能在这项检查中相等。`free-identifier=?` 检查它们引用的绑定。[遮蔽作用域的运行例](../testkit/r6rs/errata-conversions-and-ports.json)

从变量、点对或向量取回过程时，取回的过程应保持存入时的行为。`(eq? car car)` 的结果由实现决定，程序应允许两个布尔结果。数值的 `eqv?` 规则中，用算术组合区分非精确数的判据只适用于计算过程未涉及 NaN 的情形。R6RS 允许不同源位置上的字面常量共享存储；程序可以依照标准中各对象的等价规则判断取回的值。

主报告第 11.5 节勘误删除了关于实现可在任意时刻复制常量的说法。需要跟踪某个对象身份时，可把已经得到的值存入变量并引用它。比较两个分别写出的字面常量时，按对应种类的等价规则处理。

例如，`(list-ref '(a b c) 1)` 取得元素 `b`，`(list-tail '(a b c) 1)` 取得尾部 `(b c)`。示范 `case` 的素数与合数分支时，1 应单独归为两者之外。`for-all` 的列表参数应是正规列表，对带点尾的输入，求值可以在短路前报告参数错误。[取值、列表与 case 示例](../testkit/r6rs/errata-language-forms.json)
对带非列表尾的链，`list-tail` 可以恰好走到尾对象。再走一步会触发断言。对用 `set-cdr!` 构造的环，两个过程都接受超出 Java `int` 和 `long` 范围的非负精确下标。`list-tail` 返回链中原有的对象，因此可以用 `eq?` 检查身份。


```scheme
x                               ; 读取变量
123 #t #\a "abc" #vu8(1 2)       ; 自求值常量类别
(quote datum)
'datum
```

quote 产生数据，不查变量、不执行列表。引用结构是常量，不能依赖修改它。空表使用 `'()`。

### 5.2 lambda 与过程调用

```scheme
(lambda (x y) body ...)
(lambda args body ...)          ; 所有参数组成列表
(lambda (x y . rest) body ...)   ; 固定部分加剩余参数
((lambda (x) (+ x 1)) 4)         ; 5
```

固定参数数目须匹配；剩余参数列表可为空。主体可先包含内部定义，再包含表达式；局部定义规则见 5.9。过程是值，可作为参数、返回值或保存到容器。

### 5.3 if、set!、begin

```scheme
(if test consequent alternate)
(if test consequent)
(set! variable expr)
(begin expr1 expr2 ...)
```

R6RS 的 if 可以省略 alternate；此时测试为假则结果未指定。需要明确结果时写完整两分支。if 只求值选中分支。set! 要求已有可赋值绑定；不能给导入的变量绑定赋值。begin 在表达式上下文按顺序执行并返回最后表达式的值；在定义上下文拼接定义/表达式，不是任意位置都能插入 define。

### 5.4 cond 与 case

```scheme
(cond [test expr ...]
      [test => receiver]
      [test]
      [else expr ...])
(case key
  [(datum ...) expr ...]
  [else expr ...])
```

每个 `cond` 和 `case` 至少需要一个子句。`(cond)` 和 `(case key)` 会触发语法错误。cond 从前到后测试；单 test 子句返回真测试值；`=>` 把测试真值传给 receiver；else 须最后。case 先求 key 一次，用 eqv? 与各 datum 比较，datum 不求值；不要把字符串 case 误当字符串内容比较。无命中且无 else 时结果未指定。R6RS case 没有 R7RS 的 `=>` 子句。

### 5.5 and、or、when、unless

```scheme
(and test ...)                  ; 空时 #t，遇假短路
(or test ...)                   ; 空时 #f，遇真短路
(when test expr ...)
(unless test expr ...)
```

and/or 返回相应表达式的实际值，不强制转成布尔；最后操作数保留尾位置。when/unless 用于条件副作用，未执行主体时结果未指定。

### 5.6 let、let*、具名 let

```scheme
(let ([x init] [y init]) body ...)
(let* ([x init] [y init-using-x]) body ...)
(let loop ([n 5] [acc 1])
  (if (= n 0) acc (loop (- n 1) (* acc n)))) ; 120
```

let 的所有 init 在外层环境求值，再建立绑定；init 间顺序未指定，不得同一绑定表重复名字。let* 从左到右逐个建立，后者可用前者，也可重复名字遮蔽。具名 let 的名字用于主体递归，不把该递归绑定泄漏进初始化表达式。

### 5.7 letrec 与 letrec*

```scheme
(letrec ([even? (lambda (n) (or (= n 0) (odd? (- n 1))))]
         [odd? (lambda (n) (and (not (= n 0)) (even? (- n 1))))])
  (even? 10))
(letrec* ([x 1] [y (+ x 2)]) y) ; 3
```

两者都先建立全部绑定。letrec 初始化表达式在包含全部绑定的环境求值，但不得读取或赋值尚不允许使用的绑定，计算结果后再完成绑定赋值；init 求值顺序未指定。letrec* 依次求值并立即赋值，可引用先前已初始化绑定，不能提前读取后者。初始化续体重复进入也有标准限制和检测责任，不能只测普通顺序执行。

### 5.8 let-values 与 let*-values

```scheme
(let-values ([(q r) (div-and-mod 17 5)])
  (list q r))                    ; (3 2)
(let*-values ([(x y) (values 1 2)]
              [(z) (+ x y)]) z) ; 3
```

每个形式参数可采用 lambda 的固定/剩余参数规则，必须匹配该 init 的值数。let-values 的 init 不看到同组新绑定，let*-values 逐组可见；不要把 `(values 1 2)` 写成普通列表参数。

### 5.9 define、define-syntax 与主体

```scheme
(define x expr)
(define (f x . rest) body ...)
(define-syntax keyword transformer-expr)
```

过程定义是 lambda 绑定的缩写。R6RS 也有不带初始化表达式的 `(define x)` 形式，初始值未指定，不能用它表达宿主 null。内部定义在主体展开时按 letrec* 的相应规则形成递归区域；宏引入的定义和 begin 也参与展开。顶层程序/库的主体规则与任意表达式位置不同，不能将 define 放进一般 if 分支。

R6RS 没有标准 `define-values`；需要时用 let-values 或将其作为明确扩展。

### 5.10 do 与 case-lambda

```scheme
(do ([i 0 (+ i 1)] [sum 0 (+ sum i)])
    [(= i 5) sum]
  (display i))                   ; 返回 10

(define add
  (case-lambda
    [() 0]
    [(x) x]
    [(x y) (+ x y)]
    [(x y . more) (apply + x y more)]))
```

do 先计算初值，逐轮先检查结束条件；若未结束则顺序执行命令，再求各 step 建立下一轮绑定，step 不是 let* 顺序赋值；省略 step 表示保留旧值。case-lambda 按子句顺序选择第一个参数形状匹配者。

### 5.11 quasiquote

```scheme
(define x 3)
`(a ,x ,@(list 4 5))             ; (a 3 4 5)
`#(a ,x)                        ; 向量模板
`(a (unquote 1 2) b)            ; (a 1 2 b)
`#((unquote) (unquote 1 2))      ; #(1 2)
`((unquote-splicing '(a) '(b)))  ; (a b)
`(a (unquote-splicing) b)        ; (a b)
```

quasiquote 模板通常作为数据，unquote 求值插入，unquote-splicing 要求列表并在合法列表/向量模板位置展开。嵌套 quasiquote 需要按深度匹配，不能见逗号就立即求值。语法模板对应 quasisyntax，处理的是带作用域的语法对象。

R6RS 允许元素位置的 `unquote`、`unquote-splicing` 带零个或多个表达式。前者每个
表达式必须返回一个值，依次插入；后者每个表达式必须返回正常列表，依次拼接。
这不是让一个表达式返回多个值。整个模板及点尾位置只允许单表达式 `unquote`，
不能使用拼接或零／多表达式形式。嵌套时按深度处理每个操作数，支持 `,,@q`。
三个关键字通过绑定身份识别，支持导入重命名；在模板中出现在其它非法位置则是
语法违规。例：`(let ((q '((+ x y) (sqrt 9)))) ``(foo ,,@q))` 的结果为
`(quasiquote (foo (unquote (+ x y) (sqrt 9))))`。

不需要重新构造的子结构和尾段必须是常量，例如 `` `((1 2) ,x 4 5) `` 中的
`(1 2)` 与尾段 `(4 5)`。本 VM 拒绝修改这些常量，Scheme 层报告断言违规。
需要运行时构造的结构可以是可变对象或常量，不应依赖其可变性。插值引用已有
可变对象时，保留该对象的身份和可变性。详见[准引用常量合同](../testkit/r6rs/quasiquote-literals.json)。

### 5.12 assert 与辅助关键字

```scheme
(assert (> n 0))                ; 假时抛断言违规
(assert 42)                     ; => 42
(assert '())                    ; => ()，空列表是真
```

`assert`将表达式求值一次；结果不是`#f`时返回该原值，保留可变对象的身份。
结果为`#f`时抛出同时具有`&assertion`和`&message`类型的异常。
此返回值由R6RS §11.14明确规定，不是未指定值。

`else`、`=>`、`_`、`...`、`unquote`、`unquote-splicing` 及其他结构性关键字仅在相应语法内有意义，不能当普通过程调用。`_`/`...` 与宏模式绑定身份有关；宏卫生不是字符串名匹配。

## 6. 宏、语法对象和展开阶段

### 6.1 syntax-rules 与局部宏

```scheme
(define-syntax when-positive
  (syntax-rules ()
    [(_ n body ...) (if (> n 0) (begin body ...) (values))]))

(let-syntax ([twice (syntax-rules () [(_ x) (+ x x)])])
  (twice 3))                     ; 6
(letrec-syntax ([m transformer-expr]) body ...)
```

syntax-rules 的完整形状是 `(syntax-rules (literal ...) (pattern template) ...)`。literal 用绑定身份比较，pattern variable 收集匹配项；`_` 是通配模式；`...` 表示重复，嵌套时须遵守重复维度；模板引入绑定不会捕获使用者名字。R6RS 不能直接照搬其他 Scheme 的自定义 ellipsis 标识符扩展。

字面量列表允许重复标识符，如`(tag tag)`。模式标识符属于哪个字面量按名称及卫生
标记识别，因此生成宏中的原输入与新引入的同名标识符可以不同；识别后再与输入
比较词法绑定。导入别名共享绑定不等于两个模式标识符相同。详见
[宏字面量语义与验收](../testkit/r6rs/macro-literal-identity.json)。

模式可以是标识符、普通 datum、列表/点对或向量结构，可在合法子模式后用 ellipsis 重复；同一模式变量不能随意重复绑定。模板可以引用模式变量、引入标识符、组成列表/点对或向量，再按重复层级展开。`(... template)` 用于模板中的 ellipsis 转义规则。syntax-case 使用相应模式语言并增加 fender/输出表达式；不要把输入 datum 相等当作 literal 标识符绑定相等。

模板约束在宏定义展开时检查，包括从不调用的宏和从不匹配的规则。模式中 `x ...`
捕获的 `x` 在模板中也需要相应省略号；每一重复维度必须有控制变量。空输入不能
隐藏超额维度。低阶固定变量可以在有控制变量的重复模板中复制；`(... template)`
内部的省略号按普通标识符处理。详见[模板定义期校验](../testkit/r6rs/template-validation.json)。

let-syntax 中各 transformer 的关键字作用范围不包含同组 transformer 表达式；letrec-syntax 则允许相互可见。展开期计算不应获得 UI、网络或进程权限。

若列名匹配 `(col ...)`，每一行数据匹配 `((value ...) ...)`，模板
`(((col value) ...) ...)` 会让每一行都从第一个列名开始。列名 `(a b)` 和两行
`((1 2) (3 4))` 展开为 `(((a 1) (b 2)) ((a 3) (b 4)))`。这里外层省略号由数据行数决定，内层同时消耗列名和本行的值，每行的长度必须与列数相同。[运行示例](../testkit/r6rs/macro-sequence-shapes.json)

### 6.2 syntax-case 完整接口

导入 `(rnrs syntax-case (6))`。核心形式：

```scheme
(syntax-case input (literal ...)
  [pattern output-expr]
  [pattern fender-expr output-expr])
(syntax template)               ; 缩写 #'template
(quasisyntax template)          ; 缩写 #`template
(with-syntax ([pattern expr] ...) body ...)
(identifier-syntax template)
(identifier-syntax
  [id reference-template]
  [(set! id value) assignment-template])
```

`syntax-case` 匹配语法对象，fender 为附加条件；output-expr 计算新的语法对象，不是任意裸列表。syntax 模板、quasisyntax、unsyntax、unsyntax-splicing 保留词法信息。`identifier-syntax` 来自基础库，用于标识符宏；`make-variable-transformer` 能处理引用、调用及赋值场景。

相关过程完整清单：

- `(identifier? obj)`：是否标识符语法对象。
- `(bound-identifier=? id1 id2)`：作为绑定位置时身份是否等同。
- `(free-identifier=? id1 id2)`：引用绑定是否相同。
- `(syntax->datum syntax)`：剥离语法信息。
- `(datum->syntax template-id datum)`：用模板标识符词法上下文建立语法对象；错误使用会主动引入捕获。
- `(generate-temporaries list)`：按输入数量生成互异临时标识符。
- `(make-variable-transformer procedure)`：创建变量变换器。
- `(syntax-violation who message form)`、`(syntax-violation who message form subform)`：报告语法条件及位置。

完整宏示例：

```scheme
(import (rnrs (6)))
(define-syntax swap!
  (lambda (stx)
    (syntax-case stx ()
      [(_ a b)
       (and (identifier? #'a) (identifier? #'b))
       #'(let ([temp a]) (set! a b) (set! b temp))])))

(let ([temp 10] [other 20])
  (swap! temp other)
  (write (list temp other))
  (newline))
```

运行后输出 `(20 10)`。宏模板引入的 `temp` 是一个新的局部绑定。传给 `swap!` 的两个标识符仍然引用调用处的变量，所以两次 `set!` 会交换它们的值。

## 7. 库、导入、导出与程序结构

### 7.1 library 与顶层程序

```scheme
(library (demo math (1 0))
  (export square (rename (cube power3)))
  (import (rnrs base (6)))
  (define (square x) (* x x))
  (define (cube x) (* x x x)))
```

库名是标识符序列加可选版本号列表；如何映射到文件及搜索路径由实现规定，不是把名字直接拼成任意磁盘路径。库主体包含定义和表达式，导出绑定必须合法存在。

```scheme
(import (rnrs (6)) (demo math (1 0)))
(display (power3 3))
(newline)
```

将上面两段分别保存为 UTF-8 文件 `math.sls` 和 `main.ss`。在解压的 SDK 中可以执行以下命令。库对外使用名字 `power3`，程序输出 `27`。

```sh
java -jar cli.jar --library math.sls main.ss
```

程序以 import 开头，随后定义/表达式。R6RS 没有 `define-library`、`include`、`include-ci`、`cond-expand` 的标准库声明；如项目需要，另列扩展。

### 7.2 全部 import/export 形状

```scheme
(import library-reference ...)
(import (library library-reference))
(import (only import-set id ...))
(import (except import-set id ...))
(import (prefix import-set prefix-id))
(import (rename import-set (old new) ...))
(import (for import-set import-level ...))
(export id ... (rename (internal external) ...))
```

`only`、`except`、`prefix`、`rename` 可以嵌套。`for` 只能出现在单条导入规格的最外层，每个 `import-level` 可以是 `run`、`expand` 或 `(meta integer)`。库名的第一个标识符为 `for`、`library`、`only`、`except`、`prefix` 或 `rename` 时，引用整个库名必须加上 `library` 包装。例如，导入库 `(for helpers)` 并给其导出名加前缀，可写 `(import (for (prefix (library (for helpers)) x:) run))`。动态环境使用同一语法，例如 `(environment '(library (for helpers)))`。

导入的变量绑定不可赋值。尝试修改该绑定是语法违规；对绑定所指对象的修改遵循该对象与相应过程的可变性规则。

库版本引用支持整数子版本、`(>= n)`、`(<= n)`、以及 and/or/not 组合的标准版本约束；完整递归版本引用语法见主报告第 7.1 节。不要把库版本约束误作运行时表达式求值。

假设两个库分别声明为 `(demo counter (1 2))` 和 `(demo counter (2 0))`。导入 `(demo counter (1 (>= 2)))` 要求第一段等于 1、第二段至少为 2，因此只匹配 `(1 2)`。导入 `(demo counter ((>= 1)))` 只约束第一段，两版都匹配。R6RS 允许实现决定此时选哪一版；Parrot Scheme JVM 按整数分段比较，选择满足约束的最高版本。可移植程序需要特定版本时，应写出足以区分它的约束。

同一个程序可分别通过静态 `import` 和 `(environment '(demo counter (2)))` 访问同一版本。示例依次从静态绑定、动态 `eval` 和原静态绑定调用库的计数过程，得到 `(1 2 3)`。静态请求不存在的版本会在执行程序正文前报告库错误。动态请求可用 `guard` 捕获断言条件。[主程序](examples/library-versions/main.sps) · [库 1.2](examples/library-versions/v12.sls) · [库 2.0](examples/library-versions/v20.sls)

在解压后的 SDK 根目录执行以下命令。源码构建可将 `java -jar cli.jar` 换为 `./bin/parrot-scheme`。三行结果依次为 `((2 0) (2 0))`、`(1 2 3)`、`rejected`。

```sh
java -jar cli.jar --library docs/examples/library-versions/v12.sls --library docs/examples/library-versions/v20.sls docs/examples/library-versions/main.sps
```

### 7.3 run、expand、meta 和初始化

run 为层级 0，expand 为层级 1，`(meta n)` 指明确层级。transformer 表达式在比其使用处高一阶段求值；引用的绑定须满足相应导入/导出层级。

库的访问用于建立宏，实例化用于执行变量定义/表达式；不能只用“每个库全局初始化一次”描述所有阶段。标准允许阶段实例共享或分离等实现自由，可移植程序不能依赖编译期与运行期恰好共用同一个可变对象。项目须把选择写进实现策略并覆盖测试。

## 8. 基础库的数据与过程

本章导入 `(rnrs base (6))`。下列名称均是明确清单；同组共享参数规则，精确可选参数/重载形式可查声明索引。

### 8.1 等价、过程与布尔

`(eq? a b)` 通常判断对象身份；过程及数值等特殊类别受标准允许自由度限制。`(eqv? a b)` 对数值、字符等按标准值等价规则比较，精确与非精确不能混为一谈。`(equal? a b)` 递归比较列表、向量、字符串、字节向量等结构，须正确处理标准要求的循环结构情形。

`(procedure? x)` 判断过程。`(boolean? x)` 判断是否布尔；`(not x)` 仅当 x 是 #f 时返回 #t。`(boolean=? bool1 bool2 bool3 ...)` 是 R6RS 基础标准过程，至少接受两个布尔，全部相同返回 #t，非布尔实参违反参数契约。

### 8.2 数值完整基础 API

双参数 `(atan y x)` 按纵坐标、横坐标的顺序求主辐角。横坐标为精确的 `0` 时，`(atan +0.0 0)` 和 `(atan -0.0 0)` 分别返回约 +π/2 和 −π/2。横坐标换成 `+0.0` 时结果分别为 `+0.0` 和 `-0.0`，换成 `-0.0` 时分别为 +π 和 −π。`(angle (make-rectangular x y))` 遵循同一约定。[主报告 §11.7.3.2](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-14.html#node_sec_11.7.3.2)

- 分类：`number? complex? real? rational? integer? real-valued? rational-valued? integer-valued? exact? inexact?`，均接受对象/数值按各自契约判断。valued 形式还能识别相关数学值，如虚部为零的适当复数。
- 转换：`(exact z)`、`(inexact z)`。不要把显示成小数就当作精确值。
- 比较：`= < > <= >=`；链式至少按标准所需参数数目调用，大小比较要求实数，不对一般复数排序。
- 性质：`zero? positive? negative? odd? even? finite? infinite? nan?`；`max min`。
- 运算：`+ * - / abs`。`(+)=0`、`(*)=1`，一参 `-` 取负，一参 `/` 求倒数。
- 整数除法的两个过程族分别为 `div-and-mod div mod` 和 `div0-and-mod0 div0 mod0`。对于有限实数和非零除数，前者满足 `0 ≤ mod < |除数|`，后者满足 `−|除数|/2 ≤ mod0 < |除数|/2`。双结果过程依次返回商和余数。

两个参数都精确时，零除数引发 `&assertion`，例如 `(div 3 0)`。
按 R6RS §11.7.4 勘误，本实现在有非精确参数且除数为零，或任一参数为 NaN 或无穷时，选取 NaN 作为结果。
例如 `(nan? (div 3 -0.0))` 返回 `#t`，`(div-and-mod 3.0 0)` 返回两个 NaN。
普通 `+` 从第一个实参累加，`(+ -0.0 -0.0)` 保留负零；一元 `-` 对实／复数
各分量变号，`(- 0.0)` 为 `-0.0`，`(- -0.0)` 为 `0.0`。

本 VM 对有限复数的非精确乘法采用以下精度策略。如果中间乘积达到 binary64 的范围边界，实部和虚部分别按精确的 `ac − bd` 和 `ad + bc` 算完，再舍入到最近的 binary64 值，中点取偶数。例如令 `h = 2^800`，将 `h+hi` 转为非精确数后平方，实部为 `0.0`，虚部为 `+inf.0`。两个 `2^-1075` 的交叉项相加时，虚部保留最小正次正规数 `2^-1074`。R6RS 允许不同实现对非精确运算选用不同的近似精度。

`min/max` 至少接受一个实数对象，所有实参都必须满足类型要求；遇到 NaN 也不能
忽略后续非法参数。`(min +nan.0 #f)`、`(max 1 +nan.0 'bad)` 均报告断言违规。
检查在实参表达式正常求值之后发生，不撤销副作用，详见[检查合同](../testkit/r6rs/base-numeric-contract.json)。

- 整数与有理数：`gcd lcm numerator denominator`。
- 舍入：`floor ceiling truncate round`；round 的正中间情形采用偶数舍入。
- 逼近：`(rationalize x tolerance)`。

对于 `inexact`、`exact`、`min` 和 `max`，若无法产生规范要求的数值表示，标准列出的实现限制条件是 `&implementation-restriction`。本 VM 对无穷、NaN 或含有这些分量的复数执行 `exact` 时引发该条件。传入符号等非数值实参时引发 `&assertion`。

数值比较按相邻实参检查整条序列。`=`、`<`、`<=`、`>`、`>=` 分别要求全相等、严格递增、非递减、严格递减和非递增。浮点比较使用 `fl=?`、`fl<?`、`fl<=?`、`fl>?`、`fl>=?`。`(< -inf.0 0 +inf.0)` 和 `(> +inf.0 0 -inf.0)` 都返回 `#t`。

一元 `-` 取相反数，一元 `/` 取倒数。两个或更多实参时从左至右累计，例如 `(- 10 2 3 1)` 得到 `4`，`(/ 120 2 3 4)` 得到 `5`。`rationalize` 返回允许区间中最简单的有理数，例如 `(rationalize 3/10 1/10)` 得到 `1/3`。[运行示例](../testkit/r6rs/errata-numeric-encoding.json)
- 超越函数：`exp log sin cos tan asin acos atan sqrt expt`；log 可带底数，atan 可采用单参或 y/x 双参形式。
- 精确开方：`(exact-integer-sqrt k)` 返回整数根及余数两个值。
- 复数：`make-rectangular make-polar real-part imag-part magnitude angle`。
- 读写：`number->string`支持可选基数；第三个精度参数只用于非精确数、基数10，必须为精确正整数。有限分量带能保持值且不低于请求精度的最小`|p`后缀。`string->number`支持可选默认基数，显式前缀可覆盖默认值；合法基数下，解析失败、分母为零或数值超过 VM 表示范围时返回 `#f`。例如 `(string->number "#e1e30000")` 返回 `#f`。用 `read` 或 `get-datum` 读取语法合法、超出实现表示范围的精确十进制时，会产生 `&implementation-restriction`。例如 `#e1e-2147483648` 超出范围，而 `#e0e-2147483648` 仍是精确的零。参数类型或基数非法时产生 `&assertion`。[R6RS 官方勘误](https://www.r6rs.org/r6rs-errata.html)

十进制非精确表示在可保持值时必须含小数点，并使用最少有效数字，指数、尾零及
`|p`不计。显式精度允许较宽的二进制舍入区间，所以输出不一定是原值的精确十进制
例如，`(number->string 128.0 10 1)` 可输出 `"100.0|1"`，读回值仍为 128.0。

通过字节向量读取 IEEE 754 数据时，NaN 可能带有额外的有效载荷位。本 VM 的
`eqv?` 区分这些位。两种标准拼写 `+nan.0` 和 `-nan.0` 分别保留规范静默
NaN 的正负号。对其它载荷调用 `number->string` 会产生
`&implementation-restriction`，复数的实部或虚部也遵循此规则。需要保留原始
位模式时，可用字节向量接口存取。[R6RS 主报告 §11.7](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-14.html#node_idx_578)
本实现普通输出1e23为`"1.0E23"`、最小正binary64为`"5.0E-324"`，不依赖
JDK自身的双精度格式化版本。规则、可运行示例和证据见[最短十进制](../testkit/r6rs/programs/decimal-exponent-roundtrip.ss)。

```scheme
(/ 1 3)                         ; 精确 1/3
(+ 1/3 1/6)                     ; 1/2
(call-with-values
  (lambda () (exact-integer-sqrt 17)) list) ; (4 1)
(make-rectangular 2 3)           ; 2+3i
```

精确整数超出 fixnum 不应自动溢出回绕。NaN 比较、负零、复数分支切口和实现限制必须遵循数值条款，不能只用 Java double 的所有默认行为替代。

对数用`(log z)`求自然对数，`(log z base)`求以base为底的对数，即
`(log z)/(log base)`；负数按主复数对数处理。精确零和非精确零的检查责任不同：

```scheme
(import (rnrs))                ; 含条件与异常处理过程
(log 0.0)                     ; -inf.0
(guard (c ((assertion-violation? c) 'zero)) (log 0)) ; zero
(guard (c ((assertion-violation? c) 'zero)) (log 2 0)) ; zero
```

幂运算形式为`(expt base exponent)`。非零base按`exp(exponent*log(base))`的主值
定义。零底数有专门规则：零指数给1，指数实部为正给0，包括一般复数指数；其它
零底数情况允许抛出`&implementation-restriction`或返回未指定的数，程序不要依赖
某个具体返回值。精确实数base与精确整数exponent的有效结果必须精确，其它情况
允许非精确结果。

```scheme
(expt 5 -3)                   ; 精确 1/125
(let ((n (expt 2 32768)))
  (= (expt 1+i 65537) (make-rectangular n n))) ; #t
(expt 0 0)                    ; 精确 1
(expt 0.0 0.0)                ; 1.0
(expt 0 5+.0000312i)           ; 0.0
```

精确的 `1`、`-1`、`+i` 和 `-i` 的整数次幂每四次重复。当前开发版可直接求这些底数的任意可表示精确整数次幂。例如 `(expt +i (- (+ (expt 2 1100) 1)))` 得到精确的 `-i`。使用 `1.0+0.0i` 作底数时，实部保持 `1.0`，负整数指数会翻转虚部零的符号。

精确复数的整数次幂也支持负指数。上例中 `(expt 1+i -65537)` 的实部为 `1/(2n)`，虚部为 `-1/(2n)`。VM 对约分后的实部和虚部分别检查精确数表示范围。超出范围会产生 `&implementation-restriction`，例如 `(expt 1+i 131072)` 的实部需要 65,537 位。

本项目的零底数实现对未定义情形统一抛出标准允许的实现限制条件；其signed zero
结果和精确性选择见[零底数幂运算合同](../testkit/r6rs/zero-base-exponentiation.json)。不要把这项
专项实现当成所有非零底数幂运算的范围、舍入和异常均已完成。

本项目的非零精确底数路径还会保持巨大/微小输入的通用幂范围。精确实轴/虚轴的
周期相位先用有理数约简，接近坐标轴的小分量独立缩放；例如：

```scheme
(imag-part (expt +i (/ (expt 10 400) 3))) ; 约sqrt(3)/2
(real-part
  (let ((n (expt 10 400)))
    (expt (- (* n n)) (+ 1/2 (/ 1 n)))))   ; 约-pi，另一分量为+inf.0
```

这里只说明已实现的范围保持策略，不要求程序比较近似结果的打印文本完全相同。
一般巨大复相位、全部特殊值、正确舍入及统一预算仍需验收，详见
[精确坐标轴幂运算](../testkit/r6rs/exact-axis-phase.json)与
[非零精确底数范围](../testkit/r6rs/nonzero-expt-range.json)。

### 8.3 Pair、列表与符号

基础过程：`pair? cons car cdr null? list? list length append reverse list-tail list-ref map for-each`。所有组合访问器 `caar cadr cdar cddr` 以及三、四层 `c[ad]{3}r`、`c[ad]{4}r` 均属标准；例如 cadr 为 car∘cdr，cadddr 为 car∘cdr∘cdr∘cdr。

```scheme
(cons 1 '(2 3))                 ; (1 2 3)
(append '(1 2) '(3))            ; (1 2 3)
(map (lambda (x) (* x x)) '(1 2 3)) ; (1 4 9)
(for-each display '(1 2 3))      ; 顺序执行副作用
```

append 除最后参数外须为正规列表，最后参数可作为任意尾部。map 不保证按从左到右调用回调，for-each 按顺序执行；多列表参数须符合长度及参数契约，不能静默截到最短列表。

符号：`symbol? symbol->string string->symbol symbol=?`。符号按名称驻留，字符串是字符序列；不能把符号身份当字符串对象身份。

### 8.4 字符、字符串与向量

基础字符接口：`char? char->integer integer->char char=? char<? char>? char<=? char>=?`，按 Unicode 标量排序。

字符串：`string? make-string string string-length string-ref string=? string<? string>? string<=? string>=? substring string-append string->list list->string string-copy string-for-each`。substring 使用起点含、终点不含的区间，索引按字符而非 UTF-16 码元。构造器的可选填充值形式见索引。

向量：`vector? make-vector vector vector-length vector-ref vector-set! vector->list list->vector vector-fill! vector-map vector-for-each`。向量异质、固定长度、按 0 起始索引。vector-map 返回新向量；vector-for-each 用于按序副作用。字面向量常量不应修改。

把正规表展开为参数或复制到 Java 列表时，单次最多收集 1,048,576 个元素。超过这个容量的正规表触发 `&implementation-restriction`。例如，`list->vector` 和 `u8-list->bytevector` 可以通过 `guard` 处理该条件。`length` 和 `list?` 直接遍历链表，可处理更长的输入。

### 8.5 错误与控制过程

`(error who message irritant ...)` 构造错误，`(assertion-violation who message irritant ...)` 报参数/断言违规；who 通常为符号、字符串或 #f。`assert` 是语法。

```scheme
(apply + '(1 2 3))              ; 6
(apply + 1 2 '(3 4))            ; 10
(call-with-values (lambda () (values 1 2)) list) ; (1 2)
(call-with-current-continuation
  (lambda (escape) (+ 1 (escape 99))))           ; 99
```

完整控制名称：`apply values call-with-values call-with-current-continuation call/cc dynamic-wind`。apply 的最后一个参数是参数列表；`call/cc` 与长名表示同一控制能力。续体可多次调用，恢复值数须符合捕获点。

`(dynamic-wind before thunk after)` 在进入时调用 before、运行 thunk、退出时调用 after；续体跳入跳出还会触发相应过程，不能用单次 try/finally 等同。

## 9. Unicode、字节向量、列表和排序

### 9.1 `(rnrs unicode (6))`

字符：`char-upcase char-downcase char-titlecase char-foldcase`；不区分大小写比较 `char-ci=? char-ci<? char-ci>? char-ci<=? char-ci>=?`；分类 `char-alphabetic? char-numeric? char-whitespace? char-upper-case? char-lower-case? char-title-case? char-general-category`。

字符串：`string-upcase string-downcase string-titlecase string-foldcase`，`string-ci=? string-ci<? string-ci>? string-ci<=? string-ci>=?`，正规化 `string-normalize-nfd string-normalize-nfkd string-normalize-nfc string-normalize-nfkc`。

字符串大小写转换可能改变长度；字符转换只能返回一个字符，两者不能互相替代。Unicode 基线与版本兼容按标准及实现政策说明，具体 Unicode 数据版本由 ICU4J 依赖固定。

`char-foldcase` 采用 Unicode 15.1 的默认简单折叠，`char-ci<?` 等过程按折叠后的字符码点比较。R6RS 库报告 1.1 也用先执行 `char-upcase`、再执行 `char-downcase` 描述字符折叠，并单列了两个土耳其语字符。对报告引用的 Unicode 5.0.0，按原始数据核对全部 1,112,064 个标量，计入两个特例后两种描述完全一致。按 Unicode 15.1 数据计算，有 175 个标量使两种描述给出不同结果。例如切罗基小写字母 U+AB70 经 `char-foldcase` 得到 U+13A0，先大写再小写则得到 U+AB70。`(char-ci<? #\xAB70 #\x3000)` 的结果为 `#t`。[R6RS 字符过程](https://www.r6rs.org/final/html/r6rs-lib/r6rs-lib-Z-H-2.html#node_sec_1.1) · [Unicode 15.1 折叠数据](https://www.unicode.org/Public/15.1.0/ucd/CaseFolding.txt)

当前固定Unicode15.1，标题转换使用语言独立的UAX29默认词边界，选择每个词中
首个具有Cased属性的字符。`(string-titlecase "a:A")`得到`"A:a"`，
`(string-titlecase "a::A")`得到`"A::A"`。U+0345组合字符本身也有Cased属性，
不能按是否为字母或是否为组合标记跳过。完整转换、官方正规化及词边界验证和
环境边界见[Unicode字符串](../testkit/r6rs/unicode-contract.json)及[默认词边界](../testkit/r6rs/unicode-word-boundaries.json)。

### 9.2 `(rnrs bytevectors (6))`

通用：`bytevector? make-bytevector bytevector-length bytevector=? bytevector-fill! bytevector-copy! bytevector-copy`。

```scheme
(define b (make-bytevector 4 0))
(bytevector-u16-set! b 0 258 (endianness big))
(bytevector->u8-list b)          ; (1 2 0 0)
```

端序：`(endianness big)`、`(endianness little)` 是语法，`native-endianness` 返回本机端序符号。

全部访问家族：

- 单字节：`bytevector-u8-ref bytevector-s8-ref bytevector-u8-set! bytevector-s8-set!`。
- 任意字节宽整数：`bytevector-uint-ref bytevector-sint-ref bytevector-uint-set! bytevector-sint-set!`，参数含端序和字节数。
- 例如，`(bytevector-sint-set! b 1 -257 (endianness big) 8193)` 在偏移 1 写入 8,193 个字节。用相同偏移、端序和宽度调用 `bytevector-sint-ref` 可读回 `-257`。字段须落在已有字节向量内。VM 按去掉冗余符号扩展后的宽度检查精确整数的表示范围。
- 固定整数：对 `u16 s16 u32 s32 u64 s64` 中每个 W，均有 `bytevector-W-ref`、`bytevector-W-set!`、`bytevector-W-native-ref`、`bytevector-W-native-set!`。
- IEEE 浮点：对 `ieee-single ieee-double`，均有 `bytevector-W-ref`、`bytevector-W-set!`、`bytevector-W-native-ref`、`bytevector-W-native-set!`。
- 列表：`bytevector->u8-list u8-list->bytevector bytevector->uint-list bytevector->sint-list uint-list->bytevector sint-list->bytevector`。
- 文本编码：`string->utf8 utf8->string string->utf16 utf16->string string->utf32 utf32->string`，UTF-16/32 参数含端序及处理 BOM 的相关形式。

`(utf16->string bytevector endianness #t)` 强制使用给定端序，起始字节不再作为
BOM 消耗或切换端序；例如 `#vu8(254 255)` 按 little 解码为 U+FFFE，按 big 解码
为 U+FEFF。这些非字符仍是合法 Unicode 标量。省略第三参数或给 `#f` 时识别 BOM。
第三参数也接受所有其他 Scheme 真值，如 `'mandatory`、`0`、`'()`、空字符串、
向量和过程；不能把这个参数限制为布尔类型。UTF-32 使用相同真值规则。
本实现对未配对代理项和末尾单字节使用 U+FFFD，并保留其后有效字符。

可选参数的规范名称为 `endianness-mandatory?`。省略或传 `#f` 时先检查 BOM；有 BOM 就以其选择端序并消耗标记，无 BOM 就使用指定端序。传真值时，指定端序始终生效，按该端序读出的起始 U+FEFF 会进入结果字符串。这解释了无 BOM 时回退到小端和强制小端两种行为。[UTF-16 与 UTF-32 双端序示例](../testkit/r6rs/errata-numeric-encoding.json)
完整调用规则、可运行示例、实现上限及证据见[字节向量](../testkit/r6rs/bytevector-contract.json)。

引用的 k 是字节偏移，不是第几个整数；native 固定宽度访问有对齐要求，显式端序形式的约束另查标准。copy! 必须正确处理重叠，范围越界或不适配数值不能截断成任意字节。

### 9.3 `(rnrs lists (6))`

完整过程：`find for-all exists filter partition fold-left fold-right remp remove remv remq memp member memv memq assp assoc assv assq cons*`。

- find 返回第一个满足谓词的元素或 #f；filter 保留所有满足项；partition 返回满足/不满足的两个列表。
- for-all/exists 短路，返回相应真值而非强制布尔；空列表分别返回 #t/#f。
- fold-left 将累加器作为回调第一个参数从左累积；fold-right 将累加值作为最后参数从右折叠。
- remp 用谓词删除，remove/remv/remq 分别按 equal?/eqv?/eq?；memp/member/memv/memq 返回从匹配位置开始的列表尾部或 #f。
- `memq`、`memv`、`member` 在第一次匹配处返回原列表的尾链。`assq`、`assv`、`assoc` 返回原关联项。例如 `(assq 'b '((a . 1) (b . 2)))` 返回 `(b . 2)`。六个过程都支持跨过一百万个数对查找，仍受运行实例的工作量与内存配额约束。
- assp/assoc/assv/assq 查关联表，返回匹配 Pair 或 #f；cons* 的最后参数作为最终尾部。

`find/memp/assp` 只检查命中所需前缀，`for-all/exists` 同样不预扫描未访问的尾部。
例如 `(for-all even? '(3 1 4 . bad))` 返回 `#f`，`(find even? '(1 4 . bad))`
返回 `4`；如果未命中并实际访问到非法尾部，则抛 `&assertion`。最后的谓词调用
保持尾位置。具体检查责任与标准建议见[前缀遍历](../testkit/r6rs/eval-condition-contract.json)。

```scheme
(fold-left (lambda (acc x) (+ acc x)) 0 '(1 2 3)) ; 6
(assoc 'name '((name . "小明") (age . 18)))       ; (name . "小明")
```

### 9.4 `(rnrs sorting (6))`

`(list-sort less? list)`、`(vector-sort less? vector)` 返回排序结果且不修改输入，允许标准规定的结构共享；它们要求稳定排序。`(vector-sort! less? vector)` 原地排序，允许不稳定，返回未指定值。比较过程应满足相应顺序约束且无副作用，不能在比较时修改输入结构。

## 10. 记录

判断两个引用是否指向同一条记录，可以用 `eq?` 或 `eqv?`。记录若有可变字段（包括从父类型继承的字段），每次调用构造器都会产生独立的实例。保存同一实例的两个变量会看到彼此的修改。

```scheme
(define-record-type counter (fields (mutable n)))
(define a (make-counter 0))
(define alias a)
(define b (make-counter 0))
(counter-n-set! alias 5)
(list (eqv? a alias) (eqv? a b) (counter-n a) (counter-n b)) ; => (#t #f 5 0)
```

对不可变记录，不同类型的实例一定不等价。如果同一字段的两个值用 `eqv?` 比较为假，两条记录也一定不等价。如果两次构造使用同一不可变类型且对应字段都等价，标准允许比较返回真或假。对记录，`eq?` 与 `eqv?` 的结果一致。[R6RS 勘误，库报告 §6.1](https://www.r6rs.org/r6rs-errata.html)

### 10.1 `(rnrs records syntactic (6))`

```scheme
(define-record-type (person make-person person?)
  (fields (immutable name person-name)
          (mutable age person-age set-person-age!)))
(define p (make-person "小明" 18))
(set-person-age! p 19)
(person-age p)                   ; 19
```

`define-record-type` 的名称可简写为一个记录名，由标准规则生成构造器、谓词和字段访问器。全部子句：

- `(fields field-spec ...)`：字段可简写名字或写 `(immutable name accessor)` / `(mutable name accessor mutator)`，省略访问器/修改器名称时按规则生成。
- `(parent parent-name)`：继承已定义的记录类型。
- `(protocol protocol-expr)`：定制构造协议，特别用于父子构造组合。
- `(sealed #t/#f)`：是否禁止进一步派生。
- `(opaque #t/#f)`：是否限制通用检查；不透明性向子类型传播。
- `(nongenerative uid)` 或 `(nongenerative)`：非生成类型身份规则。
- `(parent-rtd parent-rtd-expr parent-rcd-expr)`：通过过程层描述符指定父级，不与 parent 混用。

辅助形式：`(record-type-descriptor record-name)`、`(record-constructor-descriptor record-name)`。生成性、相同 uid 和字段布局一致性必须按标准检查，不可当简单 Java 类名映射。

未指定时类型默认是生成的、未密封且透明的；简写字段默认不可变。每次生成记录类型都会建立相应新类型身份，nongenerative 按 uid 规则共享身份；parent/parent-rtd、protocol 和不透明继承存在组合约束，必须按标准拒绝非法组合。

隐式生成名称保留记录名的词法上下文，包括字段名来自另一宏上下文的情况。
语法层显式protocol表达式必须返回过程；过程层的protocol参数仍可用`#f`
选择默认协议。`(parent-rtd #f #f)` 定义基类型。若第一个表达式返回父类型描述符，第二个为 `#f`，系统按父类型的默认协议构造继承字段，子类型可以提供自己的协议。显式给出的父构造器描述符必须属于指定父类型。
可运行示例、UID/不透明继承和参考分歧见[记录类型专项](../testkit/r6rs/record-contract.json)。

### 10.2 `(rnrs records procedural (6))`

完整过程：`make-record-type-descriptor record-type-descriptor? make-record-constructor-descriptor record-constructor record-predicate record-accessor record-mutator`。

典型 RTD 构造形状：`(make-record-type-descriptor name parent uid sealed? opaque? fields)`；fields 为字段描述向量。RCD 构造形状：`(make-record-constructor-descriptor rtd parent-rcd protocol)`。随后通过 record-constructor 得到构造过程，通过 accessor/mutator 的 k 选择本类型字段。

当前实现的 UID 登记表最多保存 4,096 个由程序登记的非生成式记录类型。达到上限后，声明新的 UID 会引发 `&implementation-restriction`。此时仍可按已有 UID 取得兼容描述符，也可用 `#f` 创建具有独立身份的新类型。省略 `nongenerative` 的局部 `define-record-type` 同样可以继续使用。

### 10.3 `(rnrs records inspection (6))`

完整过程：`record? record-rtd record-type-name record-type-parent record-type-uid record-type-generative? record-type-sealed? record-type-opaque? record-type-field-names record-field-mutable?`。

不透明记录不能被通用检查接口当作普通透明记录随意访问，但其专用谓词/访问器仍可使用。记录身份和继承不是对字典字段名的偶然约定。

## 11. 异常与条件

### 11.1 `(rnrs exceptions (6))`

```scheme
(guard (c [(assertion-violation? c) 'bad-input]
          [else (raise c)])
  (assertion-violation 'demo "参数不合法" 0))

(with-exception-handler
  (lambda (c) (display "收到可继续异常") 42)
  (lambda () (raise-continuable 'notice))) ; 42
```

完整接口：`with-exception-handler guard raise raise-continuable`。guard 子句类似 cond，包含 else、`=>` 的规则；未匹配则按 guard 语义向外重新抛出。raise 不允许处理器普通返回后继续原点；raise-continuable 允许处理器返回值成为抛出点结果。异常值可以是任意对象，不能假设总是字符串或标准 condition。

### 11.2 `(rnrs conditions (6))`

基础接口：`&condition condition? condition simple-conditions define-condition-type condition-predicate condition-accessor`。condition 合并简单条件形成复合条件，访问器在复合条件中寻找相应类型组件。

```scheme
(define-condition-type &network &error
  make-network-condition network-condition?
  (code network-condition-code))
(define c
  (condition (make-network-condition 503)
             (make-message-condition "服务不可用")))
(condition-message c)            ; "服务不可用"
```

完整标准类型、构造器和谓词：

- `&message`：`make-message-condition message-condition? condition-message`。
- `&warning`：`make-warning warning?`。
- `&serious`：`make-serious-condition serious-condition?`。
- `&error`：`make-error error?`。
- `&violation`：`make-violation violation?`。
- `&assertion`：`make-assertion-violation assertion-violation?`。
- `&irritants`：`make-irritants-condition irritants-condition? condition-irritants`。
- `&who`：`make-who-condition who-condition? condition-who`。
- `&non-continuable`：`make-non-continuable-violation non-continuable-violation?`。
- `&implementation-restriction`：`make-implementation-restriction-violation implementation-restriction-violation?`。
- `&lexical`：`make-lexical-violation lexical-violation?`。
- `&syntax`：`make-syntax-violation syntax-violation? syntax-violation-form syntax-violation-subform`。
- `&undefined`：`make-undefined-violation undefined-violation?`。

类型继承图、字段数和构造器参数按标准定义，不能只凭 & 前缀创建互不相关的错误标签。I/O 条件和浮点限制条件分别见后文。

## 12. 端口、文件、输入输出与进程

### 12.1 `(rnrs io simple (6))`：常用文本 I/O

完整接口：`eof-object eof-object? call-with-input-file call-with-output-file input-port? output-port? current-input-port current-output-port current-error-port with-input-from-file with-output-to-file open-input-file open-output-file close-input-port close-output-port read-char peek-char read write-char newline display write`。

```scheme
(call-with-output-file "demo.txt"
  (lambda (p) (display "你好" p) (newline p)))
(call-with-input-file "demo.txt"
  (lambda (p) (read-char p)))
```

display 面向人显示字符串/字符，write 面向 datum 外部表示。read 读取一个 datum，不执行它。可选端口省略时用相应 current 端口。read-char 消耗字符，peek-char 不消耗；EOF 是独立对象，用 eof-object? 检查。

with-input/from-output 动态端口和文件包装的关闭规则要按标准及控制流约束处理；不要推测续体再次进入已关闭文件会自动重开。平台权限拒绝通过宿主环境/条件表达，不以静默返回空文件代替。

### 12.2 `(rnrs io ports (6))`：完整端口模型

端口有输入/输出方向，以及二进制/文本类别。二进制处理八位字节，文本处理字符和 transcoder，不能随意交叉调用。

**文件选项、缓存和转码器：**

- 用 `(file-options)` 打开输出或读写端口时，文件不存在就新建，文件已存在就引发 `&i/o-file-already-exists`，原内容保留。
- `(file-options no-create)` 要求文件已存在。打开成功时文件立即截断为零字节，即使随后没有执行写入。文件不存在会引发 `&i/o-file-does-not-exist`。
- `(file-options no-fail)` 在文件不存在时新建，在已存在时截断。若同时指定 `no-create`，文件仍须已存在。
- 要改写现有文件的开头并保留后续字节，用 `(file-options no-create no-truncate)`。要在文件缺失时也允许新建，用 `(file-options no-fail no-truncate)`。两者的初始位置都是零。单独使用 `no-truncate` 打开已有文件仍会引发 `&i/o-file-already-exists`。
- `open-file-input-port` 只读打开时忽略这三个选项，已有文件内容保持完整，缺失文件会引发 `&i/o-file-does-not-exist`。
- `(buffer-mode none/line/block)`、`buffer-mode?`、`output-port-buffer-mode`。
- `latin-1-codec utf-8-codec utf-16-codec`。
- `(eol-style none/lf/cr/crlf/nel/crnel/ls)`、`native-eol-style`。
- `(error-handling-mode ignore/raise/replace)`。
- `make-transcoder`、`native-transcoder`、`transcoder-codec`、`transcoder-eol-style`、`transcoder-error-handling-mode`。
- `bytevector->string string->bytevector`：按 transcoder 编解码。

枚举形式中的 `none/lf/...` 表示选一个关键字，不输入斜线串。

开发版的 `(make-transcoder (utf-8-codec))` 跟随 JVM 的原生换行设置。
写出同一个 Scheme 换行字符时，LF 宿主产生一个字节 10，CRLF 宿主产生两个
字节 13、10。`(make-transcoder (utf-8-codec) (eol-style lf))` 始终写出 10。

UTF-16转码输入只消费编码头的一个BOM；紧接着的U+FEFF是正文，不能再次
丢弃。UTF-8也只消费一次起始BOM，Latin-1不处理BOM。非none输入识别全部
六种换行序列，输出只改写LF。构造器选项、错误条件、正文BOM和完整例程见
[转码器](../testkit/r6rs/transcoder-contract.json)。

**端口通用过程：** `eof-object eof-object? port? port-transcoder textual-port? binary-port? input-port? output-port? port-has-port-position? port-position port-has-set-port-position!? set-port-position! close-port call-with-port transcoded-port`。

文本端口位置可能是实现相关的可恢复位置值，不保证是字符下标；是否支持查询/设置须先检查。transcoded-port 建立转码端口，原二进制端口的后续使用按标准失效/归属规则处理。

本实现的自定义文本端口位置封装回调 cookie 和预读缓存，仅用于原端口的
`set-port-position!`；打印为 `#<custom-port-position>`，不泄露 cookie。自定义
写回调的第三参数是字符数量 `count`，因此正确截取方式是
`(substring buffer start (+ start count))`，不能把 `count` 当作结束下标。

**创建输入端口：** `open-file-input-port open-bytevector-input-port open-string-input-port standard-input-port current-input-port make-custom-binary-input-port make-custom-textual-input-port port-eof?`。

**二进制输入：** `get-u8 lookahead-u8 get-bytevector-n get-bytevector-n! get-bytevector-some get-bytevector-all`。

**文本输入：** `get-char lookahead-char get-string-n get-string-n! get-string-all get-line get-datum`。

读取函数按类别返回字节/字符、容器、数量或 EOF，`-n!` 写入调用者提供的区域；get-line 不包含行结束符。不要将“读到空字符串”当唯一 EOF 判断。

`get-bytevector-n` 和 `get-string-n` 的第二个参数是最多要读的字节数或字符数。正数请求遇到 EOF 时返回已经读到的数据，起始位置就是 EOF 时返回 EOF 对象。请求零个单位时返回空容器。文本按 Unicode 标量计数。

```scheme
(define p (open-string-input-port "好😀"))
(get-string-n p 1048577)               ; => "好😀"
(eof-object? (get-string-n p 1048577)) ; => #t
```

开发构建支持上述大计数读取。单次返回值的容量为 1,048,576 个字节或字符。实际数据更多且请求也更大时会触发 `&implementation-restriction`，端口已经读过首批 1,048,576 个单位，后继单位仍可读取。处理大文件时可以反复按块读取，直到收到 EOF 对象。[可运行示例](examples/port-read/counts.sps)

**创建输出端口：** `open-file-output-port open-bytevector-output-port call-with-bytevector-output-port open-string-output-port call-with-string-output-port standard-output-port standard-error-port current-output-port current-error-port make-custom-binary-output-port make-custom-textual-output-port`。

`open-bytevector-output-port`、`open-string-output-port` 返回端口和提取结果过程两个值：

```scheme
(let-values ([(p extract) (open-string-output-port)])
  (put-string p "hello")
  (put-char p #\!)
  (extract))                    ; "hello!"
```

**输出：** `flush-output-port put-u8 put-bytevector put-char put-string put-datum`，范围可选参数形状见索引。

开发版中，`write`、`display` 和 `put-datum` 生成的单个对象表示最多包含 1,048,576 个 UTF-16 码元。超出打印长度或遍历预算时，`guard` 可通过 `implementation-restriction-violation?` 捕获该实现限制。触及打印器自身的这两项上限时，本次对象还没有写入目标端口。RC8 将这两种打印上限报告为断言违反。

**双向端口：** `open-file-input/output-port make-custom-binary-input/output-port make-custom-textual-input/output-port`。

自定义文本输入或双向端口可以预读字符。底层回调报告的位置可能已经越过用户读到的字符；在支持定位的端口上，保存 `port-position` 的结果并把它交还给同一个端口，无须把位置转换成整数。文本双向端口即使提供两个定位回调，从读切换到写时也可能无法确定精确的底层偏移。

自定义二进制双向端口需要同时提供取位置和设位置回调，才能在预读后精确衔接写入。输出回调以字符数或字节数作为写入长度。零长度调用无需向接收端发送 EOF；最终释放资源由关闭回调处理。[自定义端口运行示例](../testkit/r6rs/errata-conversions-and-ports.json)

custom 构造器接收标识及读/写回调、位置读写回调和关闭回调，回调计数、EOF、异常、方向和关闭约定须精确遵循标准，不是简单包装任意 Java Stream。

### 12.3 I/O 条件完整清单

库报告 §8.1 定义的以下 10 种条件由 `(rnrs io ports (6))`、`(rnrs io simple (6))`、`(rnrs files (6))` 共同导出。同一绑定可以从任一库导入。

- `&i/o`：`make-i/o-error i/o-error?`。
- `&i/o-read`：`make-i/o-read-error i/o-read-error?`。
- `&i/o-write`：`make-i/o-write-error i/o-write-error?`。
- `&i/o-invalid-position`：`make-i/o-invalid-position-error i/o-invalid-position-error? i/o-error-position`。
- `&i/o-filename`：`make-i/o-filename-error i/o-filename-error? i/o-error-filename`。
- `&i/o-file-protection`：`make-i/o-file-protection-error i/o-file-protection-error?`。
- `&i/o-file-is-read-only`：`make-i/o-file-is-read-only-error i/o-file-is-read-only-error?`。
- `&i/o-file-already-exists`：`make-i/o-file-already-exists-error i/o-file-already-exists-error?`。
- `&i/o-file-does-not-exist`：`make-i/o-file-does-not-exist-error i/o-file-does-not-exist-error?`。
- `&i/o-port`：`make-i/o-port-error i/o-port-error? i/o-error-port`。

库报告 §8.2 的两种转码条件由 `(rnrs io ports (6))` 导出。

- `&i/o-decoding`：`make-i/o-decoding-error i/o-decoding-error?`。
- `&i/o-encoding`：`make-i/o-encoding-error i/o-encoding-error? i/o-encoding-error-char`。

以下示例从文件库构造条件，再从简单 I/O 库取出文件名。

```scheme
(import (only (rnrs files (6)) make-i/o-filename-error)
        (only (rnrs io simple (6)) i/o-error-filename display))
(display (i/o-error-filename (make-i/o-filename-error "settings.scm")))
```

### 12.4 `(rnrs files (6))` 与 `(rnrs programs (6))`

文件：`(file-exists? filename)`、`(delete-file filename)`。目录遍历和任意路径加载不是这里的标准 API。

`(command-line)` 返回非空字符串列表，首项表示程序名或启动标识。`(exit)` 和 `(exit obj)` 终止当前程序。R6RS 规定省略实参表示正常退出，`#f` 表示异常退出。此 JVM 将 `#f` 映射为 1，精确整数按低 32 位解释为有符号 Java `int`，其余值和省略实参映射为 0。Java 调用方从 `exitStatus` 读取该值，可在同一个 VM 上运行下一个程序。CLI 将该值交给操作系统，Linux shell 可读取低 8 位。例如 `(exit (+ (expt 2 80) 7))` 的状态为 7。

```scheme
(import (rnrs (6)))
(for-each (lambda (s) (display s) (newline)) (command-line))
```

## 13. fixnum、flonum 和位运算

### 13.1 `(rnrs arithmetic fixnums (6))`

fixnum 宽度由实现报告，不可假定一定是 Java int。`fixnum-width`、`least-fixnum`、`greatest-fixnum` 返回宽度及范围信息；`fixnum?` 判断类型。fixnum 至少满足标准最小宽度要求；溢出通常报告实现限制，不能把所有操作定义成回绕。

完整接口家族：

- 比较：`fx=? fx<? fx>? fx<=? fx>=?`。
- 性质与极值：`fxzero? fxpositive? fxnegative? fxodd? fxeven? fxmax fxmin`。
- 运算：`fx+ fx* fx-`，`fxdiv-and-mod fxdiv fxmod fxdiv0-and-mod0 fxdiv0 fxmod0`。
- 带进位：`fx+/carry fx-/carry fx*/carry`，按标准返回低位与进位两个值，不是普通溢出运算。
- 按位：`fxnot fxand fxior fxxor fxif`。
- 计数与字段：`fxbit-count fxlength fxfirst-bit-set fxbit-set? fxcopy-bit fxbit-field fxcopy-bit-field`。
- 移位：`fxarithmetic-shift fxarithmetic-shift-left fxarithmetic-shift-right`。
- 旋转/反转：`fxrotate-bit-field fxreverse-bit-field`。

`fxbit-set?` 可以读取任意非负 fixnum 位号。读到符号位及更高位时，负数返回 `#t`，其余返回 `#f`。`fxcopy-bit` 只能写低于符号位的位置。旋转次数可以等于字段宽度，空字段也可以旋转零次，两种情况都返回原数。[R6RS 官方勘误 §11.2](https://www.r6rs.org/r6rs-errata.html)

位号从 0 开始，字段终点不含；负数使用标准规定的二进制补码模型。移位范围、位号和带进位规则须查对应签名及语义，不能用宿主机器自动掩码移位数。

`fx+`、`fx-`（包括一元）、`fx*` 的结果越出 fixnum 范围抛出
`&implementation-restriction`；实参不是 fixnum 则为 `&assertion`。

`(fxcopy-bit-field target start end from)` 从 `from` 的第 0 位起取 `end - start` 位，覆盖 `target` 的半开区间 `[start, end)`。例如 `(fxcopy-bit-field 0 3 6 9)` 得到 `8`。`fxrotate-bit-field` 只旋转所选区间，其余位保持原值。`fxbit-count` 的形参是 fixnum，负数的计数等于按位取反后数出的 1 的个数再按位取反，例如 `(fxbit-count -16)` 得到 `-5`。

### 13.2 `(rnrs arithmetic flonums (6))`

分类/转换：`flonum? real->flonum fixnum->flonum`。

完整数值家族：`fl=? fl<? fl>? fl<=? fl>=? flinteger? flzero? flpositive? flnegative? flodd? fleven? flfinite? flinfinite? flnan? flmax flmin fl+ fl* fl- fl/ flabs fldiv-and-mod fldiv flmod fldiv0-and-mod0 fldiv0 flmod0 flnumerator fldenominator flfloor flceiling fltruncate flround flexp fllog flsin flcos fltan flasin flacos flatan flsqrt flexpt`。

条件：`&no-infinities make-no-infinities-violation no-infinities-violation?`，`&no-nans make-no-nans-violation no-nans-violation?`。不支持相关结果表示时按标准产生相应条件，而非随便截断。

### 13.3 `(rnrs arithmetic bitwise (6))`

`(bitwise-copy-bit n i bit)` 将 `i` 处写为实参 `bit`，其值须为 0 或 1。`bitwise-copy-bit-field` 也从来源的低位开始复制，返回精确整数，可以超出 fixnum 范围。[任意精度及负数示例](../testkit/r6rs/errata-numeric-encoding.json)

作用于任意精确整数，完整接口：`bitwise-not bitwise-and bitwise-ior bitwise-xor bitwise-if bitwise-bit-count bitwise-length bitwise-first-bit-set bitwise-bit-set? bitwise-copy-bit bitwise-bit-field bitwise-copy-bit-field bitwise-arithmetic-shift bitwise-arithmetic-shift-left bitwise-arithmetic-shift-right bitwise-rotate-bit-field bitwise-reverse-bit-field`。

```scheme
(bitwise-and #b1100 #b1010)      ; 8
(bitwise-arithmetic-shift 1 10)  ; 1024
```

任意精确整数按无限补码语义理解，与有限 fixnum 的边界规则不同。项目可设置资源预算，但不能悄悄变成 32 位运算。

## 14. 哈希表、枚举和 eval

### 14.1 `(rnrs hashtables (6))`

构造：`make-eq-hashtable make-eqv-hashtable make-hashtable`，最后一项形如 `(make-hashtable hash-proc equivalence-proc [capacity])`。相等键必须产生一致 hash；作为键时不要修改影响 hash/等价关系的内容。

本实现的 `make-vector`、`make-string`、`make-bytevector` 最多接受 1,048,575 个元素。合法长度超过此值会抛出 `&implementation-restriction`。哈希表容量提示接受非负精确整数。已有对象的访问下标越界时抛出 `&assertion`。
`number->string` 的第三个参数接受正精确整数。例如 `(number->string 1.5 10 1048576)` 得到 `"1.5|1048576"`，该文本可读回原值。有限复数的实部和虚部分别带精度后缀。读取精确字面量 `#e1.25|2147483648` 得到 `5/4`。非精确数、错误类型、负数或零用作精度时抛出 `&assertion`。
示例和验证见[实现限制与参数域](../testkit/r6rs/intrinsic-limits.json)。

完整操作：`hashtable? hashtable-size hashtable-ref hashtable-set! hashtable-delete! hashtable-contains? hashtable-update! hashtable-copy hashtable-clear! hashtable-keys hashtable-entries hashtable-equivalence-function hashtable-hash-function hashtable-mutable?`。

完整 hash 函数：`equal-hash string-hash string-ci-hash symbol-hash`。

`(make-hashtable equal-hash equal?)` 可用向量、字节向量和循环结构作键。内容相等的两个独立副本可以查回同一项。键留在表中期间应保持其内容稳定。实现从宽集合中选取有限数量的元素计算哈希，查找时仍用 `equal?` 区分发生哈希碰撞的键。具体哈希整数可能随版本改变。

```scheme
(define h (make-hashtable string-hash string=?))
(hashtable-set! h "name" "小明")
(hashtable-ref h "name" #f)       ; "小明"
(hashtable-update! h "visits" (lambda (n) (+ n 1)) 0)
```

hashtable-ref 的默认值是参数，不是缺省时偷偷调用的 thunk；update! 接受 updater 和 default。keys 返回向量，entries 返回对应键/值两个向量。遍历顺序无保证，copy 默认/可选可变性按标准，不可拿 hash 随机顺序作为业务协议顺序。

### 14.2 `(rnrs enums (6))`

```scheme
(define-enumeration color (red green blue) color-set)
(define selected (color-set red blue))
(enum-set-member? 'red selected) ; #t
```

define-enumeration 同时定义元素校验语法和集合构造语法。过程接口完整清单：`make-enumeration enum-set-universe enum-set-indexer enum-set-constructor enum-set->list enum-set-member? enum-set-subset? enum-set=? enum-set-union enum-set-intersection enum-set-difference enum-set-complement enum-set-projection`。

枚举索引器接受一个符号。全集内的符号返回从零开始的下标，全集外的符号返回 `#f`。传入字符串、数字等其他类型会引发 `&assertion`。例如，若 `i` 是上例中 `selected` 的索引器，`(i 'green)` 得到 `1`，`(i 'white)` 得到 `#f`，`(i "green")` 引发异常。从空子集取得的索引器和构造器也使用完整全集。[官方枚举勘误](https://www.r6rs.org/r6rs-errata.html)

枚举构造器接受全集内的符号列表，允许重复，结果按全集首次出现的顺序排列。`enum-set-subset?` 同时检查全集和成员的包含关系。`enum-set=?` 检查两者各自相等。并集、交集和差集要求两个参数属于同一枚举类型。投影取源成员与目标全集的交集，结果使用目标类型及其顺序。[枚举与排序专项](../testkit/r6rs/enum-sort-contract.json)

### 14.3 `(rnrs eval (6))`

```scheme
(import (rnrs (6)) (rnrs eval (6)))
(eval '(+ 1 2) (environment '(rnrs base (6)))) ; 3
```

接口只有 `eval`、`environment`。environment 接受用数据表示的导入集合，eval 在显式环境求值表达式，不获取调用处局部变量。eval 的库绑定不可任意赋值；不能把字符串直接当源码执行，字符串读取/编译需要单独边界。

非法表达式、直接定义或含定义的拼接 `begin` 引发 `&syntax`。按 R6RS 库报告第 16 章勘误，
对环境中的导入变量赋值也引发 `&syntax`，包括未调用的闭包和未执行的分支。
`eval` 内新建的局部变量可以赋值，导入对象的可变内容仍按对象规则修改。[可运行示例](../testkit/r6rs/eval-condition-contract.json)

本库不由 `(rnrs (6))` 自动导出。可供求值的绑定由环境参数决定。

## 15. 可变性与 R5RS 兼容

### 15.1 `(rnrs mutable-pairs (6))`

`set-car!`、`set-cdr!` 修改非恒定 Pair。组合库 `(rnrs (6))` 不包含本库，须显式导入。

```scheme
(import (rnrs (6)) (rnrs mutable-pairs (6)))
(define p (cons 1 2))
(set-cdr! p '(3 4))
p                               ; (1 3 4)
```

不要修改 `'(1 2)` 这样的字面常量。可变 Pair 可以形成循环；length 等要求正规列表的过程不能因此无限运行。

### 15.2 `(rnrs mutable-strings (6))`

完整接口：`string-set!`、`string-fill!`，同样不由组合库导出。修改用 make-string/string-copy 等得到的可变对象；不要修改字符串字面常量。
`symbol->string` 返回的名字也不可变。需要编辑时先调用 `string-copy`。

### 15.3 `(rnrs r5rs (6))`

完整兼容接口：`exact->inexact inexact->exact quotient remainder modulo delay force null-environment scheme-report-environment`。不由组合库自动导出。

```scheme
(import (rnrs (6)) (rnrs r5rs (6)))
(define p (delay (+ 1 2)))
(force p)                       ; 3，后续复用已计算的值
(modulo -13 4)                  ; 3
(remainder -13 4)               ; -1
```

exact->inexact/inexact->exact 对应 inexact/exact。quotient 向零截断，remainder 与被除数同号，modulo 与除数同号；不能直接用 div/mod 替换所有负数情形。

delay/force 是惰性记忆求值，不是 Future/await；多值等标准未指定部分不能另造确定结论。R6RS 此库没有标准 delay-force 或 promise?。null-environment 与 scheme-report-environment 的版本参数必须是精确整数 5，且后者不提供 load、interaction-environment、transcript-on/off、char-ready? 等旧接口。
这些环境使用R6RS本报告对应的过程和关键字，不要求另实现旧R5RS宏系统。
本VM对混合精确性整数除法结果超出有限double范围抛`&implementation-restriction`；
这是实现政策。完整示例及逐条验收见[R5RS与可变对象](../testkit/r6rs/r5rs-mutable-contract.json)。

## 16. 完整标准库清单

以下 24 个组件库构成本文核对范围，必须分别导出并验证，不能仅提供一个大环境：

1. `(rnrs base (6))`：基础语法、数值和数据操作。
2. `(rnrs unicode (6))`：Unicode 分类、大小写、正规化。
3. `(rnrs bytevectors (6))`：字节、端序、数值/文本转换。
4. `(rnrs lists (6))`：列表搜索、过滤、折叠和关联表。
5. `(rnrs sorting (6))`：稳定排序。
6. `(rnrs control (6))`：when、unless、do、case-lambda。
7. `(rnrs records syntactic (6))`：记录声明语法。
8. `(rnrs records procedural (6))`：记录描述符与构造访问。
9. `(rnrs records inspection (6))`：记录检查。
10. `(rnrs exceptions (6))`：异常处理。
11. `(rnrs conditions (6))`：条件类型和组合。
12. `(rnrs io ports (6))`：完整二进制/文本端口。
13. `(rnrs io simple (6))`：简易文本 I/O。
14. `(rnrs files (6))`：文件存在与删除。
15. `(rnrs programs (6))`：命令行和退出。
16. `(rnrs arithmetic fixnums (6))`：有限精确整数。
17. `(rnrs arithmetic flonums (6))`：非精确实数运算。
18. `(rnrs arithmetic bitwise (6))`：任意精确整数位运算。
19. `(rnrs syntax-case (6))`：过程式卫生宏。
20. `(rnrs hashtables (6))`：哈希表。
21. `(rnrs enums (6))`：枚举集。
22. `(rnrs eval (6))`：显式环境求值。
23. `(rnrs mutable-pairs (6))`：Pair 修改。
24. `(rnrs mutable-strings (6))`：字符串修改。

另有 `(rnrs r5rs (6))` 兼容库和 `(rnrs (6))` 组合库，**连同它们共 26 个库身份**。组合库导出主要组件的接口，但排除 eval、mutable-pairs、mutable-strings 和 r5rs 四个库；组合库的导出层级包含 run 和 expand。标准声明索引按报告页面核对全部参数形式。

## 17. 组合示例与常见错误

### 17.1 处理记录列表

```scheme
#!r6rs
(import (rnrs (6)))
(define-record-type person (fields name age))
(define people
  (list (make-person "小王" 20) (make-person "小李" 17)))
(define adults
  (filter (lambda (p) (>= (person-age p) 18)) people))
(for-each (lambda (p) (display (person-name p)) (newline)) adults)
```

### 17.2 多值与错误边界

```scheme
#!r6rs
(import (rnrs (6)))
(define (safe-div n d)
  (guard (c [(assertion-violation? c) (values #f #f)]
            [else (raise c)])
    (assert (not (= d 0)))
    (div-and-mod n d)))
(let-values ([(q r) (safe-div 17 5)])
  (when q (write (list q r)) (newline)))
```

### 17.3 不要混淆的规则

- `(if 0 'yes 'no)` 返回 yes；Scheme 没有 JS 的 0 假值规则。
- `'name` 是符号，`"name"` 是字符串，`name` 是变量读取。
- `(1 2 3)` 是错误调用，`'(1 2 3)` 才是数据。
- R6RS if 省略 else 后，测试为假时结果未指定，不要把它当成 #f 或空表。
- 调用参数顺序不可移植地依赖；需要顺序用 let* 或 begin。
- 多值用 let-values/call-with-values 接收，不自动变数组或列表。
- `(rnrs)` 不包含可变 Pair、可变字符串、eval 或 R5RS delay；按需额外导入。
- 宏不是普通运行时函数；syntax 对象不能丢掉词法上下文后再假装卫生。
- R6RS 标准没有内建 JSON 对象、null、异常堆栈字符串。
- 错误处理不会撤销已经发送的消息或点击，call/cc 也不会恢复数据库事务。

## 18. 实现检查清单与迁移政策

本手册的“完整”指覆盖主报告语言构造、语义主题和全部标准库接口域；所有官方声明形式还须与自动提取索引一起核对。它不代替标准对每个数值边界、Unicode 分类和实现检查责任的逐条规范。

### 18.1 按使用动作核对全部语法类别

- 写数据：常量、quote、quasiquote/unquote/unquote-splicing、字符/字符串/向量/#vu8 datum。
- 调用和过程：变量引用、过程调用、lambda、case-lambda、apply。
- 控制和顺序：if、cond/else/=>、case、and、or、when、unless、begin、do、具名 let。
- 创建绑定：define、let、let*、letrec、letrec*、let-values、let*-values；set! 修改已有绑定。
- 值和续体：values、call-with-values、call/cc、call-with-current-continuation、dynamic-wind，都是过程而非另一套专用调用语法。
- 声明宏：define-syntax、let-syntax、letrec-syntax、syntax-rules、identifier-syntax。
- 过程式宏：syntax-case、syntax/quasisyntax/unsyntax/unsyntax-splicing、with-syntax、make-variable-transformer 和语法对象过程。
- 结构和阶段：library、export/rename、import/only/except/prefix/rename/for、run/expand/meta、库版本引用。
- 记录：define-record-type、fields/mutable/immutable、parent/parent-rtd、protocol、sealed、opaque、nongenerative、record-type-descriptor、record-constructor-descriptor。
- 条件与断言：define-condition-type、guard、assert；with-exception-handler/raise 等是过程。
- 枚举：define-enumeration，及其生成的元素/集合构造语法。
- 字节和端口选项：endianness、file-options、buffer-mode、eol-style、error-handling-mode。
- R5RS 兼容：delay 是语法，force 是过程。

### 18.2 可读的结构语法骨架

以下是阅读和编写程序时使用的结构骨架；标识符分类、数值完整词法产生式、宏模式匹配和标准检测责任仍按官方对应章节。

```text
程序       := (import 导入规格 ...) 定义或表达式 ...
库         := (library 库名 (export 导出规格 ...) (import 导入规格 ...)
               定义或表达式 ...)
库名       := (标识符 标识符 ... [版本])
版本       := (非负整数 ...)
库引用     := (标识符 标识符 ... [版本引用])
导出规格   := 标识符 | (rename (内部标识符 外部标识符) ...)
导入规格   := 导入集合 | (for 导入集合 导入层级 ...)
导入集合   := 库引用
           | (library 库引用)
           | (only 导入集合 标识符 ...)
           | (except 导入集合 标识符 ...)
           | (prefix 导入集合 标识符)
           | (rename 导入集合 (原标识符 新标识符) ...)
导入层级   := run | expand | (meta 整数)
主体       := 定义 ... 表达式 表达式 ...
参数形状   := (标识符 ...) | 标识符 | (标识符 标识符 ... . 标识符)
绑定       := (标识符 表达式)
多值绑定   := (参数形状 表达式)
定义       := (define 标识符 表达式)
           | (define 标识符)
           | (define (标识符 . 参数形状) 主体)
           | (define-syntax 标识符 变换器表达式)
           | (begin 定义 ...)
           | 宏展开后形成的合法定义
表达式     := 变量 | 自求值常量 | (表达式 表达式 ...)
           | (quote datum)
           | (lambda 参数形状 主体)
           | (if 表达式 表达式 [表达式])
           | (set! 变量 表达式)
           | 各种条件/绑定/循环/宏扩展形式
```

`(library 库引用)` 是用于解除导入集合名称歧义的显式库引用形式，不是定义库；例如某个库真的以 only 命名时仍能精确引用。`for` 是导入规格，不能随意作为所有嵌套导入集合的一种。

版本引用完整递归类别：子版本引用可以是非负整数、`(>= n)`、`(<= n)`、`(and 子版本引用 ...)`、`(or 子版本引用 ...)`、`(not 子版本引用)`；版本引用可以是子版本引用序列构成的列表，也可由 `(and 版本引用 ...)`、`(or 版本引用 ...)`、`(not 版本引用)` 组合。实现库解析政策必须验证这些结构，不执行其中的 and/or 为运行时程序。

标准实现必须逐项记录：规范章节、语法/过程/辅助关键字、参数形状、结果/值数、作用域/阶段、可变性、异常与检测责任、尾位置、资源限制、可移植自由度、正反例、实现状态及证据。

当前 VM 已有类型化值、多值、续体/动态上下文、syntax-rules、identifier-syntax、
syntax-case/语法对象与一般过程宏、库阶段机制、文本源码身份与展开来源、记录/
条件、枚举、delay/force、复数、fixnum/flonum、Unicode、哈希表、内存/文件/双向/
标准流端口、六种自定义回调端口、默认端口与转码、显式环境 eval、R5RS 环境及
程序参数。全部卫生与阶段上下文、调用参数域、数值边界、检查责任及控制组合
已关联同候选规范审计和原始测试；关联数量本身不是完整符合性的证明。
运行用例及其预期输出见[公开 R6RS 用例](../testkit/r6rs)。

编写可移植的顶层程序时显式导入所需库。用 `#!r6rs` 标记程序并核对库名和版本约束。
