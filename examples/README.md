# Scheme 示例

从源码运行时，先在项目根目录执行 `mvn package`。使用二进制 SDK 时，解压后即可运行，将下文的 `bin/parrot-scheme` 换为 `java -jar cli.jar`。命令均从源码或 SDK 的根目录执行，展开期读取文件的示例另行指定工作目录。

## 小型语法示例

- `bin/parrot-scheme examples/small/closure.ss` 创建两个独立计数器，演示 `lambda` 捕获局部变量和 `set!`。输出 `(12 5 13)`。
- `bin/parrot-scheme examples/small/multiple-values.ss` 用 `values` 返回上下界，再用 `let-values` 接收。输出 `(3 9 6)`。
- `bin/parrot-scheme examples/small/hygienic-macro.ss` 用 `syntax-rules` 定义交换宏。调用方和宏内部都用了 `temp`，展开后仍能交换调用方的两个变量。输出 `(new original)`。

## 中型用法示例

- `bin/parrot-scheme examples/medium/word-count.ss` 对不同大小写和 Unicode 拼写做词频统计。程序用散列表累加，以次数和单词排序，输出 `(("scheme" . 2) ("strasse" . 2) ("λ" . 1))`。
- `bin/parrot-scheme examples/medium/expression.ss` 解释一门四则运算子语言中的加法、乘法和单变量绑定。内层变量可遮蔽外层变量，未绑定变量通过条件处理。输出 `(51 unbound)`。
- `bin/parrot-scheme examples/medium/identifier-syntax.ss` 运行 R6RS 勘误给出的标识符宏定义。示例通过宏读取点对的首元素，以普通调用和 `apply` 两种方式调用过程，再通过 `set!` 将点对改成 `(15 . 5)`。

## 大型综合示例

在六库工程中，`(party)` 从栈库选择导入三个过程，给气球库的绑定加前缀，再以新名称导出。`(let-div)` 展开的代码能够调用定义库中的私有过程。`mvlet` 借助只在展开期导入的 `find-dup` 检查接收多个值的标识符。栈库已按官方勘误导入 `(rnrs mutable-pairs)`。[主报告 §7.3](https://www.r6rs.org/final/html/r6rs/r6rs-Z-H-10.html#node_sec_7.3) · [官方勘误](https://www.r6rs.org/r6rs-errata.html)

```sh
dir=examples/large/library-phases
bin/parrot-scheme --library "$dir/stack.sls" --library "$dir/balloons.sls" \
  --library "$dir/party.sls" --library "$dir/my-helpers/id-stuff.sls" \
  --library "$dir/my-helpers/values-stuff.sls" --library "$dir/let-div.sls" "$dir/main.ss"
```

前两行输出 `Boom! 108` 和 `Boom! 24`。第三行 `((2 4) (-2 -4) outer outer)` 给出两次整数除法的商与余数，以及宏调用结束后同名外层变量的值。

四阶 Runge–Kutta 示例使用 R6RS 附录 D 的阻尼振荡器、初始条件和步长，通过向量计算导数，以惰性流产生连续系统状态。运行下列命令可打印初始状态和随后三步的电压、电流。驱动程序在最后一次换行后显式关闭当前输出端口。

```sh
bin/parrot-scheme --library examples/large/runge-kutta/runge-kutta.sls examples/large/runge-kutta/main.ss
```

账本程序由入口 `main.ss`、记录解析库 `(demo entry)` 和对账库 `(demo ledger)` 组成。每笔输入是 `(交易号 账户 金额)`，金额为最小货币单位的非零精确整数。程序按交易号去重，保留有效交易，返回各账户余额以及被拒绝的记录序号和原因。错误记录不会占用交易号，后续修正记录仍能入账。

```sh
bin/parrot-scheme \
  --library examples/large/ledger/demo/entry.sls \
  --library examples/large/ledger/demo/ledger.sls \
  examples/large/ledger/main.ss examples/large/ledger/entries.dat
```

随附七条记录，四条入账。输出为 `((accepted 4) (balances ((cash 950) (reserve 50))) (rejected ((4 duplicate) (5 amount) (7 shape))))`。可以替换最后一个参数，将自己的文件传给程序。在 `examples/large/ledger` 内运行时，省略输入参数会读取当前目录的 `entries.dat`。

在 `examples/medium/include` 目录运行 `../../../bin/parrot-scheme main.ss`，SDK 用户运行 `java -jar ../../../cli.jar main.ss`。两者均输出 `50`。这个库报告 12.6 的示例在宏展开时读入两个文件的定义，使 `f` 在同一局部作用域中调用 `g`。

运行 `python3 examples/check.py` 可核对尾调用求和、上述分级程序、默认文件入口和空账本。Java 嵌入示例位于源码的 `examples/embedding` 和二进制 SDK 的 `examples/*.java`。

## Akka 双向集成示例

`examples/akka` 是一个独立 Maven 工程。它依赖 `parrot-scheme-jvm-akka-runtime`，创建 `orders` Scheme actor，连续发送两条 `order.add.v1`，再读取 `order.total.v1`，输出 `total=42`。

```sh
cd examples/akka
mvn package
mvn dependency:build-classpath -Dmdep.outputFile=target/cp.txt
java -cp "target/classes:$(cat target/cp.txt)" AkkaSchemeExample
```

脚本在 `src/main/resources/orders.ss`。`handle-message` 返回消息时回复 ASK，返回 `#t` 表示继续，返回 `#f` 表示未处理。Scheme actor 的中文完整用法见 `docs/JAVA-SDK.md` 的 Akka 小节。
