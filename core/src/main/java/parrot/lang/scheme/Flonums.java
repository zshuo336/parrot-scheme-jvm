package parrot.lang.scheme;

import java.util.List;
import java.util.Map;
import java.util.function.DoubleUnaryOperator;

final class Flonums {
    private Flonums() {}
    private static double argument(Value value,Source.Span span) {
        if (!(value instanceof Value.Real)) throw new Source.Error("assertion","Expected flonum",span);
        return ((Value.Real)value).value;
    }
    static void install(Map<String,Value.Procedure> b) {
        put(b,"flonum?",1,(a,s) -> Value.bool(a.get(0) instanceof Value.Real));
        put(b,"real->flonum",1,(a,s) -> {
            if (!Primitives.number(a.get(0))) throw new Source.Error("assertion","Expected real number",s);
            return new Value.Real(Primitives.real(a.get(0)));
        });
        put(b,"fixnum->flonum",1,(a,s) -> new Value.Real(Fixnums.argument(a.get(0),s).doubleValue()));
        for (String op : List.of("=?","<?",">?","<=?",">=?")) b.put("fl"+op,new Primitives.Native(2,Integer.MAX_VALUE,(a,s) -> {
            boolean ok = true; double previous = argument(a.get(0),s);
            for (int i=1;i<a.size();i++) {
                double next = argument(a.get(i),s);
                ok &= op.equals("=?") ? previous==next : op.equals("<?") ? previous<next : op.equals(">?") ? previous>next : op.equals("<=?") ? previous<=next : previous>=next;
                previous = next;
            }
            return Value.bool(ok);
        }));
        for (String op : List.of("integer?","zero?","positive?","negative?","odd?","even?","finite?","infinite?","nan?")) put(b,"fl"+op,1,(a,s) -> {
            double n = argument(a.get(0),s); boolean integer = Double.isFinite(n) && n==Math.rint(n);
            if ((op.equals("odd?") || op.equals("even?")) && !integer) throw new Source.Error("assertion","Expected integer-valued flonum",s);
            return Value.bool(op.equals("integer?") ? integer : op.equals("zero?") ? n==0 : op.equals("positive?") ? n>0
                : op.equals("negative?") ? n<0 : op.equals("odd?") ? n%2!=0 : op.equals("even?") ? n%2==0
                : op.equals("finite?") ? Double.isFinite(n) : op.equals("infinite?") ? Double.isInfinite(n) : Double.isNaN(n));
        });
        for (String op : List.of("min","max")) b.put("fl"+op,new Primitives.Native(1,Integer.MAX_VALUE,(a,s) -> {
            double result = argument(a.get(0),s);
            for (int i=1;i<a.size();i++) result = op.equals("min") ? Math.min(result,argument(a.get(i),s)) : Math.max(result,argument(a.get(i),s));
            return new Value.Real(result);
        }));
        for (String op : List.of("+","*","-","/")) b.put("fl"+op,new Primitives.Native(op.equals("-") || op.equals("/") ? 1 : 0,Integer.MAX_VALUE,(a,s) -> {
            double n = a.isEmpty() ? op.equals("*") ? 1.0 : 0.0 : argument(a.get(0),s);
            if (a.size()==1 && (op.equals("-") || op.equals("/"))) n = op.equals("-") ? -n : 1.0/n;
            for (int i=1;i<a.size();i++) {
                double next = argument(a.get(i),s); n = op.equals("+") ? n+next : op.equals("*") ? n*next : op.equals("-") ? n-next : n/next;
            }
            return new Value.Real(n);
        }));
        for (String op : List.of("div","mod","div0","mod0")) put(b,"fl"+op,2,(a,s) -> division(a,s,op.endsWith("0")).get(op.startsWith("div") ? 0 : 1));
        for (String op : List.of("div-and-mod","div0-and-mod0"))
            b.put("fl"+op,new Primitives.Multiple(2,(a,s) -> division(a,s,op.startsWith("div0"))));
        for (String op : List.of("numerator","denominator")) put(b,"fl"+op,1,(a,s) -> {
            double n = argument(a.get(0),s);
            if (!Double.isFinite(n)) return new Value.Real(op.equals("numerator") || Double.isNaN(n) ? n : 1.0);
            if (n==0) return new Value.Real(op.equals("numerator") ? n : 1.0);
            Value exact = Primitives.exactReal(n);
            return new Value.Real(op.equals("numerator") ? Primitives.numerator(exact).doubleValue() : Primitives.denominator(exact).doubleValue());
        });
        unary(b,"abs",Math::abs); unary(b,"floor",Math::floor); unary(b,"ceiling",Math::ceil);
        unary(b,"truncate",n -> n<0 ? Math.ceil(n) : Math.floor(n)); unary(b,"round",Math::rint);
        unary(b,"exp",StrictMath::exp); unary(b,"sin",StrictMath::sin); unary(b,"cos",StrictMath::cos);
        unary(b,"tan",StrictMath::tan); unary(b,"asin",StrictMath::asin); unary(b,"acos",StrictMath::acos); unary(b,"sqrt",StrictMath::sqrt);
        for (String op : List.of("log","atan")) b.put("fl"+op,new Primitives.Native(1,2,(a,s) -> {
            double x = argument(a.get(0),s);
            if (a.size()==1) return new Value.Real(op.equals("log") ? StrictMath.log(x) : StrictMath.atan(x));
            double y = argument(a.get(1),s);
            return new Value.Real(op.equals("log") ? StrictMath.log(x)/StrictMath.log(y) : StrictMath.atan2(x,y));
        }));
        put(b,"flexpt",2,(a,s) -> new Value.Real(StrictMath.pow(argument(a.get(0),s),argument(a.get(1),s))));
    }
    private static List<Value> division(List<Value> args,Source.Span span,boolean balanced) {
        double x = argument(args.get(0),span), y = argument(args.get(1),span);
        if (!Double.isFinite(x) || !Double.isFinite(y) || y==0) return List.of(new Value.Real(Double.NaN),new Value.Real(Double.NaN));
        return NumericLibrary.division(args.get(0),args.get(1),balanced,span);
    }
    private static void unary(Map<String,Value.Procedure> b,String name,DoubleUnaryOperator operation) {
        put(b,"fl"+name,1,(a,s) -> new Value.Real(operation.applyAsDouble(argument(a.get(0),s))));
    }
    private static void put(Map<String,Value.Procedure> b,String name,int count,Primitives.Body body) { b.put(name,new Primitives.Native(count,count,body)); }
}
