import java.util.List;
import java.util.Set;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.EngineSecurityPolicy;
import parrot.lang.scheme.Reader;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/**
 * 语言级示例：演示 L0 纯数据解析、L1 远程程序受限执行（字节码与库双白名单）及自定义原语白名单。
 */
public final class RestrictedEvalExample {

    public static void main(String[] args) {
        // 1. L0 DATA_ONLY：零求值读取 S-Expr 静态配置（支持注释、有理数、字节向量）
        String sexpConfig = ""
                + ";; 静态策略配置\n"
                + "((service . \"pricing\")\n"
                + " (discount . 1/10)\n"
                + " (signature . #vu8(1 2 3 4)))\n";
        Value datum = Reader.readDatum("policy.sexp", sexpConfig, EngineSecurityPolicy.dataOnly().resourceLimits());
        System.out.println("[L0 Datum] " + Engine.write(datum));

        // 2. L1 RESTRICTED_PURE：安全执行远程传输的 Scheme 纯计算程序
        EngineSecurityPolicy l1 = EngineSecurityPolicy.restrictedPure();
        String remoteProgram = ""
                + "(import (rnrs base) (rnrs lists))\n"
                + "(let ((total (fold-left + 0 '(100 250 150))))\n"
                + "  `((total . ,total) (after-discount . ,(* total 9/10))))\n";
        Engine.Result safe = Engine.evaluateRestricted("remote-pricing.ss", remoteProgram, l1);
        System.out.println("[L1 Safe]  " + Engine.write(safe.value) + " (instructions=" + safe.instructions + ")");

        // 3. L1 拦截危险库导入与死循环
        try {
            Engine.evaluateRestricted("attack.ss", "(import (rnrs files)) (file-exists? \"/etc/passwd\")", l1);
        } catch (Source.Error blocked) {
            System.out.println("[L1 Block] " + blocked.code + " -> " + blocked.getMessage());
        }

        // 4. 自定义超严格原语白名单：仅允许 + 和 *
        EngineSecurityPolicy calcOnly = EngineSecurityPolicy.restrictedExpr().toBuilder()
                .allowedBindings(List.of("rnrs", "base"), Set.of("+", "*"))
                .build();
        Engine.Result calc = Engine.evaluateRestricted("expr.ss", "(import (rnrs base)) (+ (* 6 7) 8)", calcOnly);
        System.out.println("[Custom]   " + Engine.write(calc.value));
    }
}
