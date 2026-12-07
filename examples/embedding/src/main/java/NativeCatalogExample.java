import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import parrot.lang.scheme.Engine;
import parrot.lang.scheme.NativeLibrary;
import parrot.lang.scheme.Source;
import parrot.lang.scheme.Value;

/** Scheme 通过版本化宿主库查询 Java 商品目录，按最小货币单位计算订单金额。 */
public final class NativeCatalogExample {
    public static void main(String[] args) {
        Map<String, Integer> prices = Map.of("tea", 125, "cup", 80);
        NativeLibrary.Function price = new NativeLibrary.Function(1, 1, (arguments, source) -> {
            Value key = arguments.get(0);
            if (!(key instanceof Value.Str)) {
                throw new Source.Error("assertion", "商品编号应为字符串", source);
            }
            Integer amount = prices.get(((Value.Str) key).text());
            return amount == null ? List.of(Value.FALSE) : List.of(new Value.Int(amount));
        });
        NativeLibrary catalog = new NativeLibrary("shop catalog", List.of(BigInteger.ONE),
                Map.of("unit-price", price));
        String program = "(import (rnrs) (shop catalog (1)))\n"
                + "(define (quote-line sku quantity)\n"
                + "  (let ((price (unit-price sku)))\n"
                + "    (if price (* price quantity) 'unknown)))\n"
                + "(list (quote-line \"tea\" 2) (quote-line \"cup\" 3) (quote-line \"box\" 1)\n"
                + "      (guard (c ((assertion-violation? c) 'invalid-sku)) (unit-price 42)))";
        try (Engine engine = new Engine(System.out::print, Map.of(), List.of(catalog))) {
            String quote = Engine.write(engine.evaluate("quote.ss", program).value);
            if (!quote.equals("(250 240 unknown invalid-sku)")) {
                throw new AssertionError("报价结果有误 " + quote);
            }
            System.out.println(quote);
        }
    }
}
