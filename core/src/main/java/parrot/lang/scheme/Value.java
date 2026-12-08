package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

/** Java 11 value boundary. Foreign objects are never admitted implicitly. */
public abstract class Value {
    Value() { ResourceBudget.allocate(32); }
    public static final Value NIL = new Marker("()");
    public static final Value UNSPECIFIED = new Marker("#<unspecified>");
    public static final Value EOF = new Marker("#<eof>");
    public static final Bool TRUE = new Bool(true), FALSE = new Bool(false);
    public static Bool bool(boolean value) { return value ? TRUE : FALSE; }
    private static void checkScalar(int scalar) {
        if(!Character.isValidCodePoint(scalar)||scalar>=0xD800&&scalar<=0xDFFF)
            throw new IllegalArgumentException("Expected Unicode scalar");
    }
    public Object toJava() { return this; }
    @Override public final String toString() { return Printer.render(this, false); }

    private static final class Marker extends Value {
        final String text;
        Marker(String text) { this.text = text; }
    }
    static String marker(Value value) { return ((Marker) value).text; }
    public static final class Bool extends Value {
        public final boolean value;
        private Bool(boolean value) { this.value = value; }
        @Override public Object toJava() { return value; }
    }
    public static final class Int extends Value {
        public final BigInteger value;
        public Int(BigInteger value) {
            this.value = Objects.requireNonNull(value); ResourceBudget.allocate(16L+((long)value.bitLength()+7)/8);
        }
        public Int(long value) { this(BigInteger.valueOf(value)); }
        /** 提取有符号 32 位整数，超出范围时抛出 ArithmeticException。 */
        public int intValueExact() { return intValueExact(value); }
        static int intValueExact(BigInteger value) {
            if (value.bitLength() > 31) throw new ArithmeticException("BigInteger out of int range");
            return value.intValue();
        }
        @Override public Object toJava() { return value; }
    }
    public static final class Rat extends Value {
        public final BigInteger numerator, denominator;
        private Rat(BigInteger n, BigInteger d) {
            ResourceBudget.allocate(32L+((long)n.bitLength()+7)/8+((long)d.bitLength()+7)/8); numerator = n; denominator = d;
        }
    }
    public static Value rational(BigInteger n, BigInteger d) {
        if (d.signum() == 0) throw new ArithmeticException("Zero denominator");
        RuntimeCosts.integers(n, d);
        if (d.signum() < 0) { n = n.negate(); d = d.negate(); }
        BigInteger gcd = n.gcd(d); n = n.divide(gcd); d = d.divide(gcd);
        return d.equals(BigInteger.ONE) ? new Int(n) : new Rat(n, d);
    }
    public static final class Real extends Value {
        public final double value;
        public Real(double value) { this.value = value; }
        @Override public Object toJava() { return value; }
    }
    public static final class Cpx extends Value {
        public final Value real, imaginary;
        private Cpx(Value real,Value imaginary) { this.real = real; this.imaginary = imaginary; }
    }
    public static Value rectangular(Value real,Value imaginary) {
        if (!Primitives.number(real) || !Primitives.number(imaginary)) throw new IllegalArgumentException("Expected real components");
        if (imaginary instanceof Int && ((Int)imaginary).value.signum()==0) return real;
        // At the origin an exact real zero selects the imaginary axis (R6RS 11.7.3.2).
        if (real instanceof Int && ((Int) real).value.signum() == 0
                && imaginary instanceof Real && ((Real) imaginary).value == 0.0)
            return new Cpx(real, imaginary);
        if (!Primitives.exact(real) || !Primitives.exact(imaginary)) {
            real = new Real(Primitives.real(real)); imaginary = new Real(Primitives.real(imaginary));
        }
        return new Cpx(real,imaginary);
    }
    public static final class Chr extends Value {
        public final int scalar;
        public Chr(int scalar) {
            checkScalar(scalar);
            this.scalar = scalar;
        }
    }
    public static final class Str extends Value {
        private final int[] scalars;
        public final boolean mutable;
        public Str(String value, boolean mutable) {
            int count=value.codePointCount(0,value.length());
            scalars=new int[ResourceBudget.array(count,4)]; this.mutable = mutable;
            for(int offset=0,index=0;offset<value.length();index++) {
                RuntimeChecks.check(); int cp=value.codePointAt(offset); checkScalar(cp); scalars[index]=cp; offset+=Character.charCount(cp);
            }
        }
        public int length() { return scalars.length; }
        int[] copyScalars() {
            ResourceBudget.array(scalars.length, 4);
            return scalars.clone();
        }
        public int ref(int index) { RuntimeChecks.check(); return scalars[index]; }
        public void set(int index, int cp) {
            RuntimeChecks.check();
            if (!mutable) throw new IllegalArgumentException("Cannot mutate literal string");
            checkScalar(cp); scalars[index] = cp;
        }
        public String text() { ResourceBudget.array(scalars.length,4); return new String(scalars, 0, scalars.length); }
        @Override public Object toJava() { return text(); }
    }
    public static final class Sym extends Value {
        public final String name;
        public Sym(String name) {
            this.name = Objects.requireNonNull(name);
            ResourceBudget.allocate(16L+2L*name.length());
            for (int i = 0; i < name.length();) {
                RuntimeChecks.check();
                int cp = name.codePointAt(i);
                checkScalar(cp);
                i += Character.charCount(cp);
            }
        }
    }
    public static final class Pair extends Value {
        private Value car, cdr;
        public final boolean mutable;
        public Pair(Value car, Value cdr, boolean mutable) {
            this.car = Objects.requireNonNull(car); this.cdr = Objects.requireNonNull(cdr); this.mutable = mutable;
        }
        public Value car() { RuntimeChecks.check(); return car; }
        public Value cdr() { RuntimeChecks.check(); return cdr; }
        public void setCar(Value value) { checkMutable(); car = Objects.requireNonNull(value); }
        public void setCdr(Value value) { checkMutable(); cdr = Objects.requireNonNull(value); }
        private void checkMutable() {
            if (!mutable) throw new IllegalArgumentException("Cannot mutate literal pair");
        }
    }
    public static final class Vec extends Value {
        private final Value[] elements;
        public final boolean mutable;
        public Vec(List<Value> values, boolean mutable) {
            ResourceBudget.array(values.size(),8);
            elements = values.toArray(new Value[0]); this.mutable = mutable;
            for (Value v : elements) { RuntimeChecks.check(); Objects.requireNonNull(v); }
        }
        public int length() { return elements.length; }
        public Value ref(int i) { RuntimeChecks.check(); return elements[i]; }
        public void set(int i, Value value) {
            RuntimeChecks.check();
            if (!mutable) throw new IllegalArgumentException("Cannot mutate literal vector");
            elements[i] = Objects.requireNonNull(value);
        }
    }
    public static final class Bytes extends Value {
        private final byte[] elements;
        public final boolean mutable;
        public Bytes(byte[] elements, boolean mutable) {
            ResourceBudget.array(elements.length,1); this.elements = elements.clone(); this.mutable = mutable;
        }
        public int length() { return elements.length; }
        public int ref(int i) { RuntimeChecks.check(); return Byte.toUnsignedInt(elements[i]); }
        void setIntegerField(int offset, int width, boolean little, byte[] encoded) {
            if (!mutable) throw new IllegalArgumentException("Cannot mutate literal bytevector");
            // Charge the entire write before changing the first octet.
            RuntimeChecks.work(width);
            int used = Math.min(width, encoded.length);
            byte padding = (byte) (encoded[0] < 0 ? -1 : 0);
            if (little) {
                for (int i = 0; i < used; i++) elements[offset + i] = encoded[encoded.length - 1 - i];
                Arrays.fill(elements, offset + used, offset + width, padding);
            } else {
                Arrays.fill(elements, offset, offset + width - used, padding);
                System.arraycopy(encoded, encoded.length - used, elements, offset + width - used, used);
            }
        }
        public void set(int i, int value) {
            RuntimeChecks.check();
            if (!mutable) throw new IllegalArgumentException("Cannot mutate literal bytevector");
            if (value < 0 || value > 255) throw new IllegalArgumentException("Expected octet");
            elements[i] = (byte) value;
        }
    }
    public abstract static class Procedure extends Value {}

    /** A trusted host owns each type token; Scheme cannot construct or inspect its payload. */
    public static final class HostType<T> {
        public final String name;
        private final Class<T> payloadClass;
        public HostType(String name, Class<T> payloadClass) {
            if (name == null || !name.matches("[a-z][a-z0-9.-]{0,63}"))
                throw new IllegalArgumentException("Invalid host reference type name");
            this.name = name;
            this.payloadClass = Objects.requireNonNull(payloadClass);
        }
        public HostReference wrap(T payload) {
            return new HostReference(this, payloadClass.cast(Objects.requireNonNull(payload)));
        }
        public boolean accepts(Value value) {
            return value instanceof HostReference && ((HostReference) value).type == this;
        }
        public T unwrap(Value value) {
            if (!accepts(value)) throw new IllegalArgumentException("Expected host reference: " + name);
            return payloadClass.cast(((HostReference) value).payload);
        }
    }

    public static final class HostReference extends Value {
        private final HostType<?> type;
        private final Object payload;
        private HostReference(HostType<?> type, Object payload) { this.type = type; this.payload = payload; }
        public String typeName() { return type.name; }
    }

    public static final class Condition extends Value {
        final List<Records.Instance> components;
        Condition(List<Records.Instance> components) { ResourceBudget.array(components.size(),8); this.components = List.copyOf(components); }
    }

    public static Value list(List<? extends Value> values, boolean mutable) {
        Value result = NIL;
        for (int i = values.size() - 1; i >= 0; i--) { RuntimeChecks.check(); result = new Pair(values.get(i), result, mutable); }
        return result;
    }
    public static List<Value> properList(Value value) {
        return properList(value, null);
    }
    static List<Value> properList(Value value, Source.Span span) {
        List<Value> result = new ArrayList<>();
        IdentityHashMap<Value, Boolean> seen = new IdentityHashMap<>();
        while (value instanceof Pair) {
            RuntimeChecks.check();
            if (seen.put(value, true) != null) throw new IllegalArgumentException("Cyclic list");
            if (result.size() >= 1_048_576) {
                String message = "List exceeds resource limit";
                if (span != null) throw new Source.Error("restriction", message, span);
                throw new IllegalArgumentException(message);
            }
            ResourceBudget.allocate(48);
            Pair p = (Pair) value; result.add(p.car()); value = p.cdr();
        }
        if (value != NIL) throw new IllegalArgumentException("Expected proper list");
        return result;
    }
    public static Value fromJava(Object object) {
        if (object instanceof Value) return (Value) object;
        if (object instanceof Boolean) return bool((Boolean) object);
        if (object instanceof BigInteger) return new Int((BigInteger) object);
        if (object instanceof String) return new Str((String) object, false);
        throw new IllegalArgumentException("Unsupported host value (including null)");
    }
}
