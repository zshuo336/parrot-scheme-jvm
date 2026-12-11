package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

final class Primitives {
    interface Body { Value apply(List<Value> args, Source.Span span); }
    static final class Native extends Value.Procedure {
        final int min, max; final Body body;
        Native(int min, int max, Body body) { this.min = min; this.max = max; this.body = body; }
        Value call(List<Value> args, Source.Span span) {
            if (args.size() < min || args.size() > max) throw new Source.Error("arity", "Primitive argument count mismatch", span);
            return body.apply(args, span);
        }
    }
    interface MultipleBody { List<Value> apply(List<Value> args, Source.Span span); }
    static final class Multiple extends Value.Procedure {
        final int min, max; final MultipleBody body;
        Multiple(int count, MultipleBody body) { this(count,count,body); }
        Multiple(int min,int max,MultipleBody body) { this.min=min; this.max=max; this.body=body; }
        List<Value> call(List<Value> args, Source.Span span) {
            if(args.size()<min||args.size()>max)throw new Source.Error("arity","Primitive argument count mismatch",span);
            return body.apply(args, span);
        }
    }
    private final Map<String, Value.Procedure> bindings = new HashMap<>();
    private void def(String name, int min, int max, Body body) { bindings.put(name, new Native(min, max, body)); }
    private void fixed(String name, int count, Body body) { def(name, count, count, body); }
    private void predicate(String name, Predicate<Value> test) { fixed(name, 1, (a,s) -> Value.bool(test.test(a.get(0)))); }
    private static final Map<String, Value.Procedure> SHARED = Map.copyOf(new Primitives().bindings);

    /**
     * Procedures whose behavior depends only on their arguments. One immutable
     * table is shared by every evaluation, which keeps idle Scheme actors small.
     */
    static Map<String, Value.Procedure> shared() { return SHARED; }

    /** Per-Fiber stateful procedures (session ports and nongenerative record UIDs). */
    static Map<String, Value.Procedure> createSessionBindings(Ports.Session io) {
        Map<String, Value.Procedure> result = new HashMap<>(32);
        Ports.installSession(result, io);
        Records.installPerFiber(result);
        return result;
    }

    /** Combined view for direct unit tests that inspect all primitive procedures. */
    static Map<String, Value.Procedure> create(Ports.Session io) {
        Map<String, Value.Procedure> result = new HashMap<>(SHARED);
        result.putAll(createSessionBindings(io));
        return result;
    }
    static void arity(List<?> args, int count, Source.Span span) {
        if (args.size() != count) throw new Source.Error("arity", "Expected " + count + " arguments", span);
    }
    static Value.Procedure procedure(Value value, Source.Span span) {
        if (!(value instanceof Value.Procedure)) throw type("Expected procedure", span);
        return (Value.Procedure) value;
    }
    private static Source.Error type(String text, Source.Span span) { return new Source.Error("type", text, span); }
    static BigInteger integer(Value value, Source.Span span) {
        if (!(value instanceof Value.Int)) throw type("Expected exact integer", span);
        return ((Value.Int) value).value;
    }
    private static BigInteger integerValued(Value value, Source.Span span) {
        if (value instanceof Value.Real) value = exactReal(((Value.Real) value).value);
        return integer(value, span);
    }
    static int index(Value value, Source.Span span) {
        BigInteger i = integer(value, span);
        if (i.signum() < 0 || i.bitLength() >= Integer.SIZE)
            throw new Source.Error("range", "Index outside JVM collection range", span);
        return i.intValue();
    }
    static int boundedLength(Value value, Source.Span span) {
        BigInteger length = integer(value, span);
        if (length.signum() < 0) throw new Source.Error("range", "Expected nonnegative length", span);
        if (length.bitLength() > 20) throw new Source.Error("unsupported", "Length exceeds implementation limit 1048575", span);
        return length.intValue();
    }
    private static Value.Pair pair(Value value, Source.Span span) {
        if (!(value instanceof Value.Pair)) throw type("Expected pair", span);
        return (Value.Pair) value;
    }
    /** Returns -1 for a dotted or cyclic chain. Each cdr read checks the VM's work budget. */
    private static long properListLength(Value value) {
        Value fast = value, slow = value;
        long length = 0;
        while (fast instanceof Value.Pair) {
            fast = ((Value.Pair) fast).cdr();
            length++;
            if (!(fast instanceof Value.Pair)) break;
            fast = ((Value.Pair) fast).cdr();
            length++;
            slow = ((Value.Pair) slow).cdr();
            if (fast == slow) return -1;
        }
        return fast == Value.NIL ? length : -1;
    }
    private static Value listTail(Value cursor, Value index, Source.Span span) {
        BigInteger count = integer(index, span);
        if (count.signum() < 0) throw new Source.Error("range", "Expected nonnegative list index", span);
        // A JVM chain must end or repeat before it can contain Long.MAX_VALUE distinct pairs.
        boolean fitsLong = count.bitLength() < Long.SIZE;
        long limit = fitsLong ? count.longValue() : Long.MAX_VALUE;
        long steps = 0;
        long anchorAt = 0;
        Value anchor = cursor;
        while (steps < limit) {
            cursor = pair(cursor, span).cdr();
            steps++;
            if (cursor == anchor) {
                // A complete period leads back to this same pair. Only the remainder matters.
                long period = steps - anchorAt;
                long rest;
                if (fitsLong) {
                    rest = (limit - steps) % period;
                } else {
                    RuntimeCosts.integers(count);
                    rest = count.subtract(BigInteger.valueOf(steps)).mod(BigInteger.valueOf(period)).longValue();
                }
                for (long i = 0; i < rest; i++) cursor = pair(cursor, span).cdr();
                return cursor;
            }
            // Moving the anchor at powers of two eventually brackets any cycle.
            if (Long.bitCount(steps) == 1) {
                anchor = cursor;
                anchorAt = steps;
            }
        }
        return cursor;
    }
    private static Value.Str string(Value value, Source.Span span) {
        if (!(value instanceof Value.Str)) throw type("Expected string", span);
        return (Value.Str) value;
    }
    private static int character(Value value, Source.Span span) {
        if (!(value instanceof Value.Chr)) throw type("Expected character", span);
        return ((Value.Chr) value).scalar;
    }
    private static Value.Vec vector(Value value, Source.Span span) {
        if (!(value instanceof Value.Vec)) throw type("Expected vector", span);
        return (Value.Vec) value;
    }
    private static Value.Bytes bytes(Value value, Source.Span span) {
        if (!(value instanceof Value.Bytes)) throw type("Expected bytevector", span);
        return (Value.Bytes) value;
    }
    private static List<Value> list(Value value, Source.Span span) {
        try { return Value.properList(value, span); }
        catch (IllegalArgumentException ex) { throw type(ex.getMessage(), span); }
    }
    static boolean number(Value value) { return value instanceof Value.Int || value instanceof Value.Rat || value instanceof Value.Real; }
    static boolean exact(Value value) { return value instanceof Value.Int || value instanceof Value.Rat; }
    private static Value number(Value value, Source.Span span) {
        if (!number(value)) throw type("Expected real number", span);
        return value;
    }
    static BigInteger numerator(Value value) {
        return value instanceof Value.Int ? ((Value.Int) value).value : ((Value.Rat) value).numerator;
    }
    static BigInteger denominator(Value value) {
        return value instanceof Value.Int ? BigInteger.ONE : ((Value.Rat) value).denominator;
    }
    static double real(Value value) {
        if (value instanceof Value.Real) return ((Value.Real)value).value;
        return roundedExact(value, 52, Double.MIN_EXPONENT, Double.MAX_EXPONENT);
    }

    static float single(Value value) {
        if (value instanceof Value.Real) return (float) ((Value.Real) value).value;
        return (float) roundedExact(value, 23, Float.MIN_EXPONENT, Float.MAX_EXPONENT);
    }

    // Round the exact quotient to the destination significand, including its subnormal range.
    private static double roundedExact(Value value, int fractionBits, int minExponent, int maxExponent) {
        BigInteger signed = numerator(value), n = signed.abs(), d = denominator(value);
        if (n.signum()==0) return 0.0;
        int exponent = n.bitLength()-d.bitLength();
        if ((exponent>=0 ? n.compareTo(d.shiftLeft(exponent)) : n.shiftLeft(-exponent).compareTo(d))<0) exponent--;
        if (exponent > maxExponent) return signed.signum() < 0 ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        if (exponent < minExponent - fractionBits - 1) return signed.signum() < 0 ? -0.0 : 0.0;
        int shift = Math.max(minExponent, exponent) - fractionBits;
        if (shift<0) n = n.shiftLeft(-shift); else d = d.shiftLeft(shift);
        BigInteger[] qr = n.divideAndRemainder(d);
        int comparison = qr[1].shiftLeft(1).compareTo(d);
        if (comparison>0 || comparison==0 && qr[0].testBit(0)) qr[0] = qr[0].add(BigInteger.ONE);
        double result = Math.scalb(qr[0].doubleValue(),shift);
        return signed.signum()<0 ? -result : result;
    }
    static Value exactReal(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite number has no exact representation");
        long bits = Double.doubleToRawLongBits(value);
        int encodedExponent = (int) ((bits >>> 52) & 2047);
        long mantissa = bits & ((1L << 52) - 1);
        if (encodedExponent != 0) mantissa |= 1L << 52;
        int shift = (encodedExponent == 0 ? -1022 : encodedExponent - 1023) - 52;
        BigInteger n = BigInteger.valueOf(mantissa);
        if (bits < 0) n = n.negate();
        return shift >= 0 ? new Value.Int(n.shiftLeft(shift)) : Value.rational(n, BigInteger.ONE.shiftLeft(-shift));
    }
    static int exactBitLimit() {
        ResourceBudget budget = ResourceBudget.current();
        // Internal readers without an owner ledger retain their original bounded footprint.
        if (budget == null) return 65_536;
        // A single magnitude must fit both the host allocation and BigInteger's int bit index.
        long bytes = Math.min(budget.limits.allocationBytes, Integer.MAX_VALUE / 8L);
        return (int) (bytes * 8);
    }

    static Value bounded(Value value, Source.Span span) {
        return bounded(value, span, exactBitLimit());
    }
    static Value bounded(Value value, Source.Span span, long bits) {
        if (value instanceof Value.Cpx) {
            bounded(((Value.Cpx)value).real,span,bits); bounded(((Value.Cpx)value).imaginary,span,bits); return value;
        }
        if (exact(value) && (numerator(value).bitLength() > bits || denominator(value).bitLength() > bits))
            throw new Source.Error("restriction", "Exact number size limit exceeded", span);
        return value;
    }
    static Value calculate(Value x, Value y, char op, Source.Span span) {
        RuntimeChecks.check();
        if (x instanceof Value.Cpx || y instanceof Value.Cpx) return ComplexNumbers.calculate(x,y,op,span);
        number(x, span); number(y, span);
        if (!exact(x) || !exact(y)) {
            double a = real(x), b = real(y);
            if (x instanceof Value.Real && y instanceof Value.Real)
                return new Value.Real(binary(a,b,op));
            Value precise=exact(x)?x:y;
            if (precise instanceof Value.Int && numerator(precise).bitLength()<=53)
                return new Value.Real(binary(a,b,op));
            double floating=exact(x)?b:a;
            if (!Double.isFinite(floating) || op=='/' && zeroReal(y)) {
                double proxy=numerator(precise).signum();
                return new Value.Real(exact(x)?binary(proxy,b,op):binary(a,proxy,op));
            }
            Value result=exactCalculation(exact(x)?x:exactReal(a),exact(y)?y:exactReal(b),op);
            if (numerator(result).signum()==0) {
                if ((op=='+' || op=='-') && numerator(precise).signum()!=0) return new Value.Real(0.0);
                double proxy=numerator(precise).signum();
                return new Value.Real(exact(x)?binary(proxy,b,op):binary(a,proxy,op));
            }
            return new Value.Real(real(result));
        }
        return bounded(exactCalculation(x,y,op),span);
    }
    private static boolean zeroReal(Value v) { return exact(v)?numerator(v).signum()==0:real(v)==0; }
    private static double binary(double a,double b,char op) {
        return op=='+'?a+b:op=='-'?a-b:op=='*'?a*b:a/b;
    }
    static Value exactCalculation(Value x,Value y,char op) {
        RuntimeChecks.check();
        BigInteger a = numerator(x), b = denominator(x), c = numerator(y), d = denominator(y);
        RuntimeCosts.integers(a, b, c, d);
        return op == '+' ? Value.rational(a.multiply(d).add(c.multiply(b)), b.multiply(d))
            : op == '-' ? Value.rational(a.multiply(d).subtract(c.multiply(b)), b.multiply(d))
            : op == '*' ? Value.rational(a.multiply(c), b.multiply(d)) : Value.rational(a.multiply(d), b.multiply(c));
    }
    private static Value negate(Value value, Source.Span span) {
        ComplexNumbers.require(value,span);
        if (value instanceof Value.Cpx)
            return Value.rectangular(negate(ComplexNumbers.realPart(value),span),negate(ComplexNumbers.imaginaryPart(value),span));
        if (value instanceof Value.Real) return new Value.Real(-real(value));
        return bounded(Value.rational(numerator(value).negate(),denominator(value)),span);
    }
    static int compare(Value a, Value b) {
        RuntimeChecks.check();
        if (a instanceof Value.Real) {
            double value = ((Value.Real) a).value;
            if (!Double.isFinite(value)) return b instanceof Value.Real ? Double.compare(value, ((Value.Real) b).value) : value > 0 ? 1 : -1;
            a = exactReal(value);
        }
        if (b instanceof Value.Real) {
            double value = ((Value.Real) b).value;
            if (!Double.isFinite(value)) return value > 0 ? -1 : 1;
            b = exactReal(value);
        }
        RuntimeCosts.integers(numerator(a), denominator(a), numerator(b), denominator(b));
        return numerator(a).multiply(denominator(b)).compareTo(numerator(b).multiply(denominator(a)));
    }
    static boolean eqv(Value a, Value b) {
        if (a == b) return true;
        if (a instanceof Value.Sym && b instanceof Value.Sym) return ((Value.Sym) a).name.equals(((Value.Sym) b).name);
        if (a instanceof Value.Chr && b instanceof Value.Chr) return ((Value.Chr) a).scalar == ((Value.Chr) b).scalar;
        if (a instanceof Value.Cpx && b instanceof Value.Cpx)
            return eqv(((Value.Cpx)a).real,((Value.Cpx)b).real) && eqv(((Value.Cpx)a).imaginary,((Value.Cpx)b).imaginary);
        if (exact(a) && exact(b)) return compare(a,b) == 0;
        if (a instanceof Value.Real && b instanceof Value.Real)
            return Double.doubleToRawLongBits(real(a)) == Double.doubleToRawLongBits(real(b));
        return false;
    }
    private static final class EqualityClass {
        EqualityClass parent = this;
        int rank;

        static EqualityClass root(IdentityHashMap<Value, EqualityClass> classes, Value value) {
            EqualityClass node = classes.get(value);
            if (node == null) {
                ResourceBudget.allocate(64);
                node = new EqualityClass();
                classes.put(value, node);
            }
            while (node != node.parent) {
                node.parent = node.parent.parent;
                node = node.parent;
            }
            return node;
        }

        static boolean join(IdentityHashMap<Value, EqualityClass> classes, Value a, Value b) {
            EqualityClass x = root(classes, a);
            EqualityClass y = root(classes, b);
            if (x == y) return false;
            if (x.rank < y.rank) {
                x.parent = y;
            } else {
                y.parent = x;
                if (x.rank == y.rank) x.rank++;
            }
            return true;
        }
    }

    static boolean equal(Value a, Value b) {
        Deque<Value[]> work = new ArrayDeque<>(); work.push(new Value[]{a,b});
        IdentityHashMap<Value, EqualityClass> classes = new IdentityHashMap<>();
        while (!work.isEmpty()) {
            ResourceBudget.allocate(64);
            RuntimeChecks.check();
            Value[] edge = work.pop(); a = edge[0]; b = edge[1];
            if (eqv(a,b)) continue;
            if (a.getClass() != b.getClass()) return false;
            // Each join schedules all corresponding children. A transitive match needs no further work.
            if (!EqualityClass.join(classes, a, b)) continue;
            if (a instanceof Value.Pair && b instanceof Value.Pair) {
                work.push(new Value[]{((Value.Pair)a).cdr(), ((Value.Pair)b).cdr()});
                work.push(new Value[]{((Value.Pair)a).car(), ((Value.Pair)b).car()});
            } else if (a instanceof Value.Vec && b instanceof Value.Vec) {
                Value.Vec x = (Value.Vec)a, y = (Value.Vec)b;
                if (x.length() != y.length()) return false;
                for (int i = 0; i < x.length(); i++) { ResourceBudget.array(2,8); work.push(new Value[]{x.ref(i),y.ref(i)}); }
            } else if (a instanceof Value.Str && b instanceof Value.Str) {
                Value.Str x=(Value.Str)a,y=(Value.Str)b;
                if(x.length()!=y.length())return false;
                for(int i=0;i<x.length();i++)if(x.ref(i)!=y.ref(i))return false;
            } else if (a instanceof Value.Bytes && b instanceof Value.Bytes) {
                Value.Bytes x = (Value.Bytes)a, y = (Value.Bytes)b;
                if (x.length() != y.length()) return false;
                for (int i = 0; i < x.length(); i++) if (x.ref(i) != y.ref(i)) return false;
            } else return false;
        }
        return true;
    }
    private Primitives() {
        Conditions.install(bindings);
        SyntaxObjects.install(bindings);
        NumericLibrary.install(bindings);
        BytevectorLibrary.install(bindings);
        Records.installStateless(bindings);
        Enumerations.install(bindings);
        LazyPromises.install(bindings);
        Ports.installStateless(bindings);
        TextCodecs.install(bindings);
        def("exit", 0, 1, (a,s) -> {
            Value status = a.isEmpty() ? Value.TRUE : a.get(0);
            if (status instanceof Value.Int) {
                throw new Engine.Exit(((Value.Int)status).value.intValue());
            }
            throw new Engine.Exit(status == Value.FALSE ? 1 : 0);
        });
        for (char op : new char[]{'+','-','*','/'}) def(String.valueOf(op), op == '+' || op == '*' ? 0 : 1, Integer.MAX_VALUE, (a,s) -> {
            if (a.isEmpty()) return new Value.Int(op == '*' ? 1 : 0);
            if (a.size() == 1 && op == '-') return negate(a.get(0),s);
            if (a.size() == 1 && op == '/') return calculate(new Value.Int(1),a.get(0),op,s);
            Value n = ComplexNumbers.require(a.get(0),s);
            for (int i = 1; i < a.size(); i++) n = calculate(n, a.get(i), op, s);
            return n;
        });
        for (String op : List.of("=","<",">","<=",">=")) def(op,2,Integer.MAX_VALUE,(a,s) -> {
            for (Value v : a) { if (op.equals("=")) ComplexNumbers.require(v,s); else number(v,s); }
            boolean ok = true;
            for (int i = 1; i < a.size(); i++) {
                Value x = a.get(i-1), y = a.get(i);
                if (op.equals("=")) { ok &= ComplexNumbers.equal(x,y); continue; }
                if (x instanceof Value.Real && Double.isNaN(((Value.Real) x).value)
                        || y instanceof Value.Real && Double.isNaN(((Value.Real) y).value)) { ok = false; continue; }
                int c = compare(a.get(i-1),a.get(i));
                ok &= op.equals("=") ? c == 0 : op.equals("<") ? c < 0 : op.equals(">") ? c > 0 : op.equals("<=") ? c <= 0 : c >= 0;
            }
            return Value.bool(ok);
        });
        for (String name : List.of("number?","complex?")) predicate(name, ComplexNumbers::number);
        predicate("real?",Primitives::number);
        predicate("real-valued?",ComplexNumbers::realValued);
        predicate("rational?", v -> exact(v) || v instanceof Value.Real && Double.isFinite(real(v)));
        predicate("rational-valued?",v -> ComplexNumbers.realValued(v) && (exact(ComplexNumbers.realPart(v)) || Double.isFinite(real(ComplexNumbers.realPart(v)))));
        predicate("integer?", v -> v instanceof Value.Int || v instanceof Value.Real && Double.isFinite(real(v)) && Math.rint(real(v)) == real(v));
        predicate("integer-valued?",v -> ComplexNumbers.realValued(v) && (ComplexNumbers.realPart(v) instanceof Value.Int
            || ComplexNumbers.realPart(v) instanceof Value.Real && Double.isFinite(real(ComplexNumbers.realPart(v))) && Math.rint(real(ComplexNumbers.realPart(v)))==real(ComplexNumbers.realPart(v))));
        fixed("exact?",1,(a,s) -> Value.bool(ComplexNumbers.exact(ComplexNumbers.require(a.get(0),s))));
        fixed("inexact?",1,(a,s) -> Value.bool(!ComplexNumbers.exact(ComplexNumbers.require(a.get(0),s))));
        fixed("inexact",1,(a,s) -> ComplexNumbers.convert(ComplexNumbers.require(a.get(0),s),false,s));
        fixed("exact",1,(a,s) -> ComplexNumbers.convert(ComplexNumbers.require(a.get(0),s),true,s));
        for (String name : List.of("zero?","positive?","negative?","finite?","infinite?","nan?")) fixed(name,1,(a,s) -> {
            Value v = number(a.get(0),s); double x = real(v);
            return Value.bool(name.equals("zero?") ? compare(v,new Value.Int(0)) == 0 : name.equals("positive?") ? exact(v) ? numerator(v).signum() > 0 : x > 0
                : name.equals("negative?") ? exact(v) ? numerator(v).signum() < 0 : x < 0 : name.equals("finite?") ? exact(v) || Double.isFinite(x)
                : name.equals("infinite?") ? !exact(v) && Double.isInfinite(x) : !exact(v) && Double.isNaN(x));
        });
        fixed("abs",1,(a,s) -> {
            Value value = number(a.get(0),s);
            if (value instanceof Value.Real) return new Value.Real(Math.abs(((Value.Real)value).value));
            return numerator(value).signum() < 0 ? negate(value,s) : value;
        });
        for (String name : List.of("odd?","even?")) fixed(name,1,(a,s) -> {
            Value n = number(a.get(0), s);
            if (n instanceof Value.Real) n = exactReal(real(n));
            return Value.bool(integer(n, s).testBit(0) == name.equals("odd?"));
        });
        for (String name : List.of("numerator", "denominator")) fixed(name,1,(a,s) -> {
            Value n = number(a.get(0),s); boolean inexact = n instanceof Value.Real;
            if (inexact) n = exactReal(real(n));
            Value result = new Value.Int(name.equals("numerator") ? numerator(n) : denominator(n));
            return inexact ? new Value.Real(real(result)) : result;
        });
        for (String name : List.of("gcd","lcm")) def(name,0,Integer.MAX_VALUE,(a,s) -> {
            BigInteger n= name.equals("gcd") ? BigInteger.ZERO : BigInteger.ONE;
            boolean inexact = false;
            for(Value v:a) { BigInteger x=integerValued(v,s).abs(); inexact |= v instanceof Value.Real; n=name.equals("gcd") ? n.gcd(x) : n.signum()==0 || x.signum()==0 ? BigInteger.ZERO : n.divide(n.gcd(x)).multiply(x); }
            Value result=bounded(new Value.Int(n),s);return inexact?new Value.Real(real(result)):result;
        });
        for (String name : List.of("not","boolean?","pair?","null?","list?","symbol?","string?","char?","vector?","bytevector?","procedure?")) {
            predicate(name, v -> {
                switch(name) {
                    case "not": return v == Value.FALSE;
                    case "boolean?": return v instanceof Value.Bool;
                    case "pair?": return v instanceof Value.Pair;
                    case "null?": return v == Value.NIL;
                    case "list?": return properListLength(v) >= 0;
                    case "symbol?": return v instanceof Value.Sym;
                    case "string?": return v instanceof Value.Str;
                    case "char?": return v instanceof Value.Chr;
                    case "vector?": return v instanceof Value.Vec;
                    case "bytevector?": return v instanceof Value.Bytes;
                    default: return v instanceof Value.Procedure;
                }
            });
        }
        fixed("eq?",2,(a,s) -> Value.bool(identity(a.get(0),a.get(1))));
        def("boolean=?",2,Integer.MAX_VALUE,(a,s) -> {
            for(Value value:a)if(!(value instanceof Value.Bool))throw type("Expected boolean",s);
            boolean same=true;for(Value value:a)same &= value==a.get(0);return Value.bool(same);
        });
        fixed("eqv?",2,(a,s) -> Value.bool(eqv(a.get(0),a.get(1))));
        fixed("equal?",2,(a,s) -> Value.bool(equal(a.get(0),a.get(1))));
        def("list",0,Integer.MAX_VALUE,(a,s) -> Value.list(a,true));
        fixed("cons",2,(a,s) -> new Value.Pair(a.get(0),a.get(1),true));
        fixed("car",1,(a,s) -> pair(a.get(0),s).car());
        fixed("cdr",1,(a,s) -> pair(a.get(0),s).cdr());
        fixed("set-car!",2,(a,s) -> { pair(a.get(0),s).setCar(a.get(1)); return Value.UNSPECIFIED; });
        fixed("set-cdr!",2,(a,s) -> { pair(a.get(0),s).setCdr(a.get(1)); return Value.UNSPECIFIED; });
        for (int depth=2;depth<=4;depth++) for (int bits=0;bits<(1<<depth);bits++) {
            StringBuilder letters=new StringBuilder(); for(int i=0;i<depth;i++) letters.append((bits&(1<<i))==0?'a':'d');
            String path=letters.toString(); fixed("c"+path+"r",1,(a,s) -> {
                Value v=a.get(0); for(int i=path.length()-1;i>=0;i--) { Value.Pair p=pair(v,s); v=path.charAt(i)=='a'?p.car():p.cdr(); } return v;
            });
        }
        fixed("length",1,(a,s) -> {
            long length = properListLength(a.get(0));
            if (length < 0) throw type("Expected proper list",s);
            return new Value.Int(length);
        });
        fixed("reverse",1,(a,s) -> { List<Value> values=new ArrayList<>(list(a.get(0),s)); java.util.Collections.reverse(values);return Value.list(values,true); });
        def("append",0,Integer.MAX_VALUE,(a,s) -> {
            if(a.isEmpty()) return Value.NIL; Value tail=a.get(a.size()-1);
            for(int i=a.size()-2;i>=0;i--) { List<Value> xs=list(a.get(i),s); for(int j=xs.size()-1;j>=0;j--) tail=new Value.Pair(xs.get(j),tail,true); } return tail;
        });
        fixed("list-tail", 2, (a,s) -> listTail(a.get(0), a.get(1), s));
        fixed("list-ref", 2, (a,s) -> pair(listTail(a.get(0), a.get(1), s), s).car());
        for (String name : List.of("memq", "memv", "member", "assq", "assv", "assoc")) fixed(name, 2, (a,s) -> {
            boolean association = name.startsWith("ass");
            Value cursor = a.get(1);
            Value anchor = cursor;
            long traversed = 0;
            while (cursor instanceof Value.Pair) {
                Value.Pair node = (Value.Pair) cursor;
                Value element = node.car();
                Value candidate = association ? pair(element, s).car() : element;
                boolean matches = name.endsWith("q") ? identity(a.get(0), candidate)
                    : name.endsWith("v") ? eqv(a.get(0), candidate) : equal(a.get(0), candidate);
                if (matches) return association ? element : node;
                cursor = node.cdr();
                // Brent 的判环只保存已读过的数对，匹配时无需访问其尾部。
                if (cursor == anchor) throw type("Cyclic search list", s);
                traversed++;
                if (Long.bitCount(traversed) == 1) anchor = cursor;
            }
            if (cursor != Value.NIL) throw type("Expected proper search list", s);
            return Value.FALSE;
        });
        fixed("symbol->string",1,(a,s) -> {
            if(!(a.get(0) instanceof Value.Sym)) throw type("Expected symbol",s);
            return new Value.Str(((Value.Sym)a.get(0)).name,false);
        });
        fixed("string->symbol",1,(a,s) -> new Value.Sym(string(a.get(0),s).text()));
        fixed("char->integer",1,(a,s) -> new Value.Int(character(a.get(0),s)));
        fixed("integer->char",1,(a,s) -> new Value.Chr(Value.Int.intValueExact(integer(a.get(0),s))));
        def("string",0,Integer.MAX_VALUE,(a,s) -> { StringBuilder b=new StringBuilder(); for(Value v:a)b.appendCodePoint(character(v,s));return new Value.Str(b.toString(),true); });
        def("make-string",1,2,(a,s) -> {
            int n=boundedLength(a.get(0),s), cp=a.size()==2?character(a.get(1),s):0;
            return new Value.Str(new String(Character.toChars(cp)).repeat(n),true);
        });
        fixed("string-length",1,(a,s) -> new Value.Int(string(a.get(0),s).length()));
        fixed("string-ref",2,(a,s) -> new Value.Chr(string(a.get(0),s).ref(index(a.get(1),s))));
        fixed("string-set!",3,(a,s) -> { string(a.get(0),s).set(index(a.get(1),s),character(a.get(2),s));return Value.UNSPECIFIED; });
        fixed("string-fill!",2,(a,s) -> { Value.Str v=string(a.get(0),s);int cp=character(a.get(1),s); for(int i=0;i<v.length();i++)v.set(i,cp);return Value.UNSPECIFIED; });
        fixed("string-copy",1,(a,s) -> new Value.Str(string(a.get(0),s).text(),true));
        fixed("substring",3,(a,s) -> {
            Value.Str v=string(a.get(0),s);int lo=index(a.get(1),s),hi=index(a.get(2),s);
            if(lo>hi||hi>v.length())throw new IllegalArgumentException("Invalid substring range");
            StringBuilder b=new StringBuilder();for(int i=lo;i<hi;i++)b.appendCodePoint(v.ref(i));return new Value.Str(b.toString(),true);
        });
        def("string-append", 0, Integer.MAX_VALUE, (args, span) -> {
            StringBuilder result = new StringBuilder();
            int scalars = 0;
            for (Value arg : args) {
                Value.Str part = string(arg, span);
                if (part.length() > 1_048_576 - scalars)
                    throw new Source.Error("restriction", "String size limit", span);
                scalars += part.length();
                result.append(part.text());
            }
            return new Value.Str(result.toString(), true);
        });
        fixed("string->list",1,(a,s) -> { Value.Str v=string(a.get(0),s);List<Value> xs=new ArrayList<>();for(int i=0;i<v.length();i++)xs.add(new Value.Chr(v.ref(i)));return Value.list(xs,true); });
        fixed("list->string",1,(a,s) -> { StringBuilder b=new StringBuilder();for(Value v:list(a.get(0),s))b.appendCodePoint(character(v,s));return new Value.Str(b.toString(),true); });
        for(String prefix:List.of("string","char","symbol")) for(String op:List.of("=?","<?",">?","<=?",">=?")) {
            if(prefix.equals("symbol")&&!op.equals("=?"))continue;
            def(prefix+op,2,Integer.MAX_VALUE,(a,s) -> {
                List<String> xs=new ArrayList<>();for(Value v:a) {
                    if(prefix.equals("char")) xs.add(new String(Character.toChars(character(v,s))));
                    else if(prefix.equals("string"))xs.add(string(v,s).text());
                    else {if(!(v instanceof Value.Sym))throw type("Expected symbol",s);xs.add(((Value.Sym)v).name);}
                }
                boolean ok=true;for(int i=1;i<xs.size();i++){
                    int c=scalarCompare(xs.get(i-1),xs.get(i));
                    ok &= op.equals("=?")?c==0:op.equals("<?")?c<0:op.equals(">?")?c>0:op.equals("<=?")?c<=0:c>=0;
                } return Value.bool(ok);
            });
        }
        def("vector",0,Integer.MAX_VALUE,(a,s) -> new Value.Vec(a,true));
        def("make-vector",1,2,(a,s) -> new Value.Vec(java.util.Collections.nCopies(boundedLength(a.get(0),s),a.size()==2?a.get(1):Value.UNSPECIFIED),true));
        fixed("vector-length",1,(a,s) -> new Value.Int(vector(a.get(0),s).length()));
        fixed("vector-ref",2,(a,s) -> vector(a.get(0),s).ref(index(a.get(1),s)));
        fixed("vector-set!",3,(a,s) -> { vector(a.get(0),s).set(index(a.get(1),s),a.get(2));return Value.UNSPECIFIED; });
        fixed("vector-fill!",2,(a,s) -> { Value.Vec v=vector(a.get(0),s);for(int i=0;i<v.length();i++)v.set(i,a.get(1));return Value.UNSPECIFIED; });
        fixed("vector->list",1,(a,s) -> { Value.Vec v=vector(a.get(0),s);List<Value> xs=new ArrayList<>();for(int i=0;i<v.length();i++)xs.add(v.ref(i));return Value.list(xs,true); });
        fixed("list->vector",1,(a,s) -> new Value.Vec(list(a.get(0),s),true));
        def("make-bytevector",1,2,(a,s) -> {
            byte[] b=new byte[ResourceBudget.array(boundedLength(a.get(0),s),1)];int fill=a.size()==2?Value.Int.intValueExact(integer(a.get(1),s)):0;
            if(fill< -128||fill>255)throw new IllegalArgumentException("Invalid byte fill");java.util.Arrays.fill(b,(byte)fill);return new Value.Bytes(b,true);
        });
        fixed("bytevector-length",1,(a,s) -> new Value.Int(bytes(a.get(0),s).length()));
        fixed("bytevector-u8-ref",2,(a,s) -> new Value.Int(bytes(a.get(0),s).ref(index(a.get(1),s))));
        fixed("bytevector-u8-set!",3,(a,s) -> { bytes(a.get(0),s).set(index(a.get(1),s),Value.Int.intValueExact(integer(a.get(2),s)));return Value.UNSPECIFIED; });
        fixed("bytevector-copy",1,(a,s) -> { Value.Bytes v=bytes(a.get(0),s);byte[] b=new byte[ResourceBudget.array(v.length(),1)];for(int i=0;i<b.length;i++)b[i]=(byte)v.ref(i);return new Value.Bytes(b,true); });
        fixed("bytevector=?",2,(a,s) -> { bytes(a.get(0),s);bytes(a.get(1),s);return Value.bool(equal(a.get(0),a.get(1))); });
        bindings.put("exact->inexact",bindings.get("inexact"));
        bindings.put("inexact->exact",bindings.get("exact"));
        for (String mode : List.of("quotient","remainder","modulo")) fixed(mode,2,(a,s) -> {
            BigInteger x = integerValued(a.get(0),s), y = integerValued(a.get(1),s);
            BigInteger[] qr = x.divideAndRemainder(y); BigInteger result = mode.equals("quotient") ? qr[0] : qr[1];
            if (mode.equals("modulo") && result.signum() != 0 && result.signum() != y.signum()) result = result.add(y);
            Value exact = new Value.Int(result);
            if (a.get(0) instanceof Value.Real || a.get(1) instanceof Value.Real) {
                double approximate = real(exact);
                if (!Double.isFinite(approximate))
                    throw new Source.Error("unsupported",mode + " result exceeds the finite inexact integer range",s);
                return new Value.Real(approximate);
            }
            return exact;
        });
        Hashtables.install(bindings);
        UnicodeLibrary.install(bindings);
        Fixnums.install(bindings);
        Flonums.install(bindings);
        ComplexNumbers.install(bindings);
    }
    private static boolean identity(Value a, Value b) {
        return a==b || a instanceof Value.Sym && b instanceof Value.Sym && ((Value.Sym)a).name.equals(((Value.Sym)b).name)
            || a instanceof Value.Chr && b instanceof Value.Chr && ((Value.Chr)a).scalar==((Value.Chr)b).scalar;
    }
    static int scalarCompare(String a,String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            RuntimeChecks.check();
            int x = a.codePointAt(i), y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}
