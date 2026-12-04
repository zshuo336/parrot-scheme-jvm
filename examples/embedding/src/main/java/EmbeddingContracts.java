import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.Source;

/** 业务端以独立来源加载规则库，并在一次求值失败后继续使用引擎。 */
public final class EmbeddingContracts {
    public static void main(String[] args) {
        String library = "(library (invoice) (export total) (import (rnrs)) "
                + "(define (total prices) (apply + prices)))";
        StringBuilder output = new StringBuilder();
        try (Engine engine = new Engine(output::append, Map.of("invoice.sls", library))) {
            Engine.Result result = engine.evaluate("invoice.ss", "(import (rnrs) (invoice)) "
                    + "(display \"invoice\") (values (total '(19 23)) 'accepted)");
            if (!output.toString().equals("invoice") || result.values.size() != 2
                    || !Engine.write(result.values.get(0)).equals("42")
                    || !Engine.write(result.values.get(1)).equals("accepted")) {
                throw new AssertionError("输出或多值结果不符");
            }
            try {
                engine.evaluate("invalid.ss", "(import (rnrs)) (assert #f)");
                throw new AssertionError("应产生 Scheme 错误");
            } catch (Source.Error error) {
                if (error.raised.isEmpty() || !error.span.name.equals("invalid.ss")) {
                    throw new AssertionError("条件或来源不符", error);
                }
            }
            Engine.Result recovered = engine.evaluate("next.ss", "(import (rnrs) (invoice)) (total '(35 7))");
            if (!Engine.write(recovered.value).equals("42")) {
                throw new AssertionError("后续求值失败");
            }
        }
        System.out.println("嵌入验证通过");
    }
}
