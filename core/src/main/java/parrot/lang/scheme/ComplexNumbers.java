package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import org.apache.commons.numbers.complex.Complex;

final class ComplexNumbers {
    private static final Value ZERO = new Value.Int(0);
    private ComplexNumbers() {}
    static boolean number(Value v) { return Primitives.number(v) || v instanceof Value.Cpx; }
    static Value require(Value v,Source.Span s) {
        if (!number(v)) throw new Source.Error("assertion","Expected number",s); return v;
    }
    static Value realPart(Value v) { return v instanceof Value.Cpx ? ((Value.Cpx)v).real : v; }
    static Value imaginaryPart(Value v) { return v instanceof Value.Cpx ? ((Value.Cpx)v).imaginary : ZERO; }
    static boolean zero(Value v) { return Primitives.exact(v) ? Primitives.numerator(v).signum()==0 : Primitives.real(v)==0; }
    static boolean realValued(Value v) { return number(v) && zero(imaginaryPart(v)); }
    static boolean exact(Value v) { return Primitives.exact(realPart(v)) && Primitives.exact(imaginaryPart(v)); }
    static boolean equal(Value x,Value y) {
        return scalarEqual(realPart(x),realPart(y)) && scalarEqual(imaginaryPart(x),imaginaryPart(y));
    }
    private static boolean scalarEqual(Value x,Value y) {
        if (x instanceof Value.Real && Double.isNaN(Primitives.real(x)) || y instanceof Value.Real && Double.isNaN(Primitives.real(y))) return false;
        return Primitives.compare(x,y)==0;
    }
    static Value convert(Value v,boolean exact,Source.Span span) {
        if (exact == exact(v)) return v;
        if (v instanceof Value.Cpx)
            return Value.rectangular(convert(realPart(v),exact,span),convert(imaginaryPart(v),exact,span));
        if (!exact) return new Value.Real(Primitives.real(v));
        if (Primitives.exact(v)) return v;
        double number = Primitives.real(v);
        if (!Double.isFinite(number))
            throw new Source.Error("restriction","Non-finite number has no exact representation",span);
        return Primitives.exactReal(number);
    }
    private static Complex approximate(Value v) { return Complex.ofCartesian(Primitives.real(realPart(v)),Primitives.real(imaginaryPart(v))); }
    private static Complex logarithm(Value v) {
        if (Primitives.exact(v) && !zero(v)) {
            BigInteger n = Primitives.numerator(v);
            return Complex.ofCartesian(NumericLibrary.logPositive(Value.rational(n.abs(),Primitives.denominator(v))),
                n.signum()<0 ? Math.PI : 0.0);
        }
        if (v instanceof Value.Cpx && exact(v))
            return Complex.ofCartesian(NumericLibrary.logPositive(squaredMagnitude(v)) / 2,
                NumericLibrary.atan2(imaginaryPart(v),realPart(v)));
        return approximate(v).log();
    }
    private static Value squaredMagnitude(Value v) {
        return squaredMagnitude(realPart(v),imaginaryPart(v));
    }
    private static boolean nearLogOrigin(Complex log) {
        // At this scale even the quadratic term in log(1+w) can underflow.
        return Math.max(Math.abs(log.getReal()), Math.abs(log.getImaginary())) <= Math.sqrt(Double.MIN_NORMAL);
    }
    private static Value logarithmForDivision(Value input, Complex rounded) {
        Value x = exactFinite(realPart(input)), y = exactFinite(imaginaryPart(input));
        Value one = new Value.Int(1);
        if (nearLogOrigin(rounded)) {
            // Preserve both components of w - w²/2 + w³/3 until after division.
            // For |w| of order 2^-511 the relative remainder is of order 2^-1533.
            Value offset = Value.rectangular(Primitives.exactCalculation(x, one, '-'), y);
            Value square = exactCartesian(offset, offset, '*');
            Value cube = exactCartesian(offset, square, '*');
            return Value.rectangular(logSeriesComponent(realPart(offset), realPart(square), realPart(cube)),
                logSeriesComponent(imaginaryPart(offset), imaginaryPart(square), imaginaryPart(cube)));
        }
        Value radial = NumericLibrary.unroundedLogProduct(squaredMagnitude(x, y), NumericLibrary.scaleExact(one, -1));
        // The sign of a zero imaginary input selects the side of the negative real axis.
        Value angle = zero(y) ? Primitives.exactReal(rounded.getImaginary()) : NumericLibrary.unroundedAtan2Product(y, x, one);
        return Value.rectangular(radial, angle);
    }
    private static Value logSeriesComponent(Value first, Value square, Value cube) {
        Value secondOrder = Primitives.exactCalculation(first, NumericLibrary.scaleExact(square, -1), '-');
        return Primitives.exactCalculation(secondOrder, Primitives.exactCalculation(cube, new Value.Int(3), '/'), '+');
    }
    private static Value changeLogBase(Value input, Value base, Complex top) {
        Complex bottom = logarithm(base);
        Complex quotient = top.divide(bottom);
        if (!top.isFinite() || !bottom.isFinite() || !(nearLogOrigin(top) || nearLogOrigin(bottom)))
            return value(quotient);
        Value denominator = logarithmForDivision(base, bottom);
        if (zero(realPart(denominator)) && zero(imaginaryPart(denominator))) return value(quotient);
        Value ratio = exactCartesian(logarithmForDivision(input, top), denominator, '/');
        return Value.rectangular(roundComponent(realPart(ratio), zeroSign(quotient.getReal())),
            roundComponent(imaginaryPart(ratio), zeroSign(quotient.getImaginary())));
    }
    private static double zeroSign(double approximation) {
        return Double.isNaN(approximation) ? 0.0 : Math.copySign(0.0, approximation);
    }
    private static Value squaredMagnitude(Value re,Value im) {
        BigInteger a=Primitives.numerator(re),b=Primitives.denominator(re);
        BigInteger c=Primitives.numerator(im),d=Primitives.denominator(im);
        BigInteger common=b.gcd(d),left=d.divide(common),right=b.divide(common);
        BigInteger x=a.multiply(left),y=c.multiply(right),denominator=b.multiply(left);
        // Internal exact intermediates may be wider than the public exact result limit.
        return Value.rational(x.multiply(x).add(y.multiply(y)),denominator.multiply(denominator));
    }
    private static Value exactArcTangent(Value z) {
        Value x = realPart(z), y = imaginaryPart(z);
        int sign = Primitives.numerator(y).signum();
        Value one = new Value.Int(1);
        Value absY = Value.rational(Primitives.numerator(y).abs(), Primitives.denominator(y));
        Value offset = Primitives.exactCalculation(absY, one, '-');
        Value near = squaredMagnitude(x, offset);
        if (zero(near)) return value(approximate(z).atan());

        // Re atan(z) = atan2(2x, 1-|z|^2)/2. On the imaginary axis the
        // principal logs of exact negative reals both use argument +pi.
        double real;
        if (zero(x)) {
            real = Primitives.numerator(offset).signum() > 0 ? sign * (Math.PI / 2) : 0.0;
        } else {
            Value denominator = Primitives.exactCalculation(one, squaredMagnitude(z), '-');
            real = NumericLibrary.atan2Product(NumericLibrary.scaleExact(x, 1), denominator,
                Value.rational(BigInteger.ONE, BigInteger.TWO));
        }
        // The far/near squared-distance ratio is 1 + 4|y|/near. Form it
        // before taking a logarithm, including when 1 +/- y rounds to zero.
        Value excess = Primitives.exactCalculation(NumericLibrary.scaleExact(absY, 2), near, '/');
        Value ratio = Primitives.exactCalculation(one, excess, '+');
        double imaginary = NumericLibrary.logProduct(ratio, NumericLibrary.scaleExact(one, -2));
        return value(Complex.ofCartesian(real, Math.copySign(imaginary, sign)));
    }
    // Inputs have nonzero imaginary part. Keep the exponent of each approximate
    // root component until the caller has used it, even outside binary64 range.
    private static final class RootMagnitudes {
        final Value real, imaginary;

        RootMagnitudes(Value x, Value absY) {
            int shift = Math.max(NumericLibrary.scaleExponent(x), NumericLibrary.scaleExponent(absY)) & ~1;
            Complex scaled = Complex.ofCartesian(Primitives.real(NumericLibrary.scaleExact(x, -shift)),
                Primitives.real(NumericLibrary.scaleExact(absY, -shift))).sqrt();
            boolean right = Primitives.numerator(x).signum() >= 0;
            double main = right ? scaled.getReal() : scaled.getImaginary();
            Value large = NumericLibrary.scaleExact(Primitives.exactReal(main), shift / 2);
            Value small = Primitives.exactCalculation(absY, NumericLibrary.scaleExact(large, 1), '/');
            real = right ? large : small;
            imaginary = right ? small : large;
        }
    }

    private static Value squareRoot(Value v) {
        Value y = imaginaryPart(v);
        Value absY = Value.rational(Primitives.numerator(y).abs(), Primitives.denominator(y));
        RootMagnitudes root = new RootMagnitudes(realPart(v), absY);
        return value(Complex.ofCartesian(Primitives.real(root.real),
            Math.copySign(Primitives.real(root.imaginary), Primitives.numerator(y).signum())));
    }

    private static Value exactInverseCircular(Value.Cpx z, boolean cosine) {
        Value one = new Value.Int(1);
        int sign = Primitives.numerator(z.imaginary).signum();
        Value absY = Value.rational(Primitives.numerator(z.imaginary).abs(), Primitives.denominator(z.imaginary));
        RootMagnitudes p = new RootMagnitudes(Primitives.exactCalculation(one, z.real, '+'), absY);
        RootMagnitudes q = new RootMagnitudes(Primitives.exactCalculation(one, z.real, '-'), absY);
        // For asin(x+i|y|) = a+ib, Re(sqrt(1+z)*sqrt(1-z)) = cos(a)cosh(b).
        // Im(sqrt(1+z)*conj(sqrt(1-z))) = sinh(b). Both sums have positive terms.
        Value horizontal = Primitives.exactCalculation(NumericLibrary.multiplyExact(p.real, q.real),
            NumericLibrary.multiplyExact(p.imaginary, q.imaginary), '+');
        Value sinh = Primitives.exactCalculation(NumericLibrary.multiplyExact(p.real, q.imaginary),
            NumericLibrary.multiplyExact(p.imaginary, q.real), '+');
        double angle = cosine ? NumericLibrary.atan2Product(horizontal, z.real, one)
                              : NumericLibrary.atan2Product(z.real, horizontal, one);
        double t = Primitives.real(sinh);
        double height = t >= 0x1p28 ? NumericLibrary.logPositive(sinh) + StrictMath.log(2)
            : StrictMath.log1p(t + t * t / (1 + StrictMath.hypot(1, t)));
        return value(Complex.ofCartesian(angle, Math.copySign(height, cosine ? -sign : sign)));
    }
    private static Value value(Complex v) { return Value.rectangular(new Value.Real(v.getReal()),new Value.Real(v.getImaginary())); }
    private static Value exactFinite(Value v) { return Primitives.exact(v) ? v : Primitives.exactReal(Primitives.real(v)); }
    private static Value piMultiple(Value v) {
        BigInteger d=Primitives.denominator(v);
        return Value.rational(Primitives.numerator(v).mod(d.shiftLeft(1)),d);
    }
    private static double phaseComponent(double logMagnitude,double factor,double logFactor) {
        double magnitude=StrictMath.exp(logMagnitude);
        if (Double.isFinite(magnitude) && magnitude>=Double.MIN_NORMAL && Math.abs(factor)>=Double.MIN_NORMAL)
            return magnitude*factor;
        return Math.copySign(StrictMath.exp(logMagnitude+logFactor),factor);
    }
    private static Value piPhasePower(double logMagnitude, Value exponent) {
        Value turn=piMultiple(exponent);
        BigInteger n=Primitives.numerator(turn),d=Primitives.denominator(turn);
        int quadrant=n.shiftLeft(2).add(d).divide(d.shiftLeft(1)).intValue();
        Value residual=Value.rational(n.shiftLeft(1).subtract(d.multiply(BigInteger.valueOf(quadrant))),d.shiftLeft(1));
        if (zero(residual)) {
            double magnitude=StrictMath.exp(logMagnitude);
            switch (quadrant&3) {
                case 0: return new Value.Real(magnitude);
                case 1: return Value.rectangular(new Value.Real(0),new Value.Real(magnitude));
                case 2: return new Value.Real(-magnitude);
                default: return Value.rectangular(new Value.Real(0),new Value.Real(-magnitude));
            }
        }
        // Keep the exact distance from an axis until each output component has been scaled.
        Value distance=Value.rational(Primitives.numerator(residual).abs(),Primitives.denominator(residual));
        double angle=Math.PI*Primitives.real(distance),sin=StrictMath.sin(angle),cos=StrictMath.cos(angle);
        double logSin=NumericLibrary.logPositive(distance)+StrictMath.log(Math.PI)
            +(angle==0 ? 0 : StrictMath.log(sin/angle));
        double cosine=phaseComponent(logMagnitude,cos,StrictMath.log(cos));
        double sine=Math.copySign(phaseComponent(logMagnitude,sin,logSin),Primitives.numerator(residual).signum());
        switch (quadrant&3) {
            case 0: return Value.rectangular(new Value.Real(cosine),new Value.Real(sine));
            case 1: return Value.rectangular(new Value.Real(-sine),new Value.Real(cosine));
            case 2: return Value.rectangular(new Value.Real(-cosine),new Value.Real(-sine));
            default: return Value.rectangular(new Value.Real(sine),new Value.Real(-cosine));
        }
    }
    private static Value exactAxisPower(Value magnitude,Value phase,Value p,Value q) {
        double real=NumericLibrary.logProduct(magnitude,p)
            -NumericLibrary.multiplyApproximation(Math.PI,NumericLibrary.multiplyExact(phase,q));
        Value turn=NumericLibrary.multiplyExact(phase,p);
        if (zero(q) || Primitives.compare(magnitude,new Value.Int(1))==0) return piPhasePower(real,turn);
        Value rotation=NumericLibrary.unroundedLogProduct(magnitude,q);
        double radians=Primitives.real(rotation);
        if (Math.abs(radians)<=Math.PI) {
            // Combine a bounded rotation before reducing the quadrant. A component can survive
            // magnitude scaling even when the rotation by itself underflows binary64.
            Value fraction=Primitives.exactCalculation(rotation,Primitives.exactReal(Math.PI),'/');
            return piPhasePower(real,Primitives.exactCalculation(turn,fraction,'+'));
        }
        double imaginary=radians+Math.PI*Primitives.real(piMultiple(turn));
        return value(Complex.ofCartesian(real,imaginary).exp());
    }
    private static Value exactBasePower(Value base, Value exponent, Source.Span span) {
        Value p=exactFinite(realPart(exponent)),q=exactFinite(imaginaryPart(exponent));
        if (Primitives.exact(base)) {
            BigInteger n=Primitives.numerator(base);
            Value absolute=Value.rational(n.abs(),Primitives.denominator(base));
            return exactAxisPower(absolute,n.signum()<0 ? new Value.Int(1) : ZERO,p,q);
        }
        if (zero(realPart(base))) {
            Value imaginary=imaginaryPart(base);
            BigInteger n=Primitives.numerator(imaginary);
            Value absolute=Value.rational(n.abs(),Primitives.denominator(imaginary));
            return exactAxisPower(absolute,Value.rational(BigInteger.valueOf(n.signum()),BigInteger.TWO),p,q);
        }
        Value norm=squaredMagnitude(base),halfP=NumericLibrary.scaleExact(p,-1),halfQ=NumericLibrary.scaleExact(q,-1);
        Value x = realPart(base), y = imaginaryPart(base);
        Value growth = Primitives.exactCalculation(NumericLibrary.unroundedLogProduct(norm, halfP),
            NumericLibrary.unroundedAtan2Product(y, x, q), '-');
        Value phase = Primitives.exactCalculation(NumericLibrary.unroundedLogProduct(norm, halfQ),
            NumericLibrary.unroundedAtan2Product(y, x, p), '+');
        double radiusLog = Primitives.real(growth), angle = Primitives.real(phase);
        if (Math.abs(angle) <= 2 * Math.PI && !zero(phase)) {
            // 在相邻象限中保留有理相位的低位，向实部、虚部分别施加幅值再舍入。
            return ExactComplexTrig.exponential(growth, ReducedAngle.of(phase, span));
        }
        return value(Complex.ofCartesian(radiusLog, angle).exp());
    }
    static Value calculate(Value x,Value y,char op,Source.Span s) {
        require(x,s); require(y,s);
        if (op=='*' && (!exact(x) || !exact(y))) return inexactProduct(x,y,s);
        if (op=='/' && (!exact(x) || !exact(y))) return inexactQuotient(x,y,s);
        Value a = realPart(x), b = imaginaryPart(x), c = realPart(y), d = imaginaryPart(y);
        if (op=='+' || op=='-') return Value.rectangular(Primitives.calculate(a,c,op,s),Primitives.calculate(b,d,op,s));
        return Primitives.bounded(exactCartesian(x,y,op),s);
    }
    private static Value inexactProduct(Value x, Value y, Source.Span span) {
        Complex left = approximate(x), right = approximate(y);
        double a = left.getReal(), b = left.getImaginary(), c = right.getReal(), d = right.getImaginary();
        boolean atBoundary = productAtRangeLimit(a,c) || productAtRangeLimit(b,d)
                          || productAtRangeLimit(a,d) || productAtRangeLimit(b,c);
        boolean mixed = exact(x) != exact(y);
        if ((atBoundary || mixed) && finiteComponents(x) && finiteComponents(y)
                && (atBoundary || losesExactComponent(exact(x) ? x : y))) {
            Value result = exactCartesian(convert(x,true,span), convert(y,true,span), '*');
            // Exact cancellation gives +0. Two signed zero terms can also give -0.
            double realZero = productZero(a,c) - productZero(b,d);
            double imagZero = productZero(a,d) + productZero(b,c);
            return Value.rectangular(roundComponent(realPart(result), realZero),
                                     roundComponent(imaginaryPart(result), imagZero));
        }
        return value(left.multiply(right));
    }
    private static boolean productAtRangeLimit(double x, double y) {
        if (x == 0.0 || y == 0.0) return false;
        double magnitude = Math.abs(x * y);
        return magnitude <= Double.MIN_NORMAL || magnitude >= Double.MAX_VALUE;
    }
    private static Value inexactQuotient(Value x, Value y, Source.Span span) {
        Complex left = approximate(x), right = approximate(y);
        double a = left.getReal(), b = left.getImaginary(), c = right.getReal(), d = right.getImaginary();
        boolean wide = wideDivisionComponent(a) || wideDivisionComponent(b)
                    || wideDivisionComponent(c) || wideDivisionComponent(d);
        if ((wide || exact(x) != exact(y)) && finiteComponents(x) && finiteComponents(y)
                && !(zero(realPart(y)) && zero(imaginaryPart(y)))
                && (wide || losesExactComponent(exact(x) ? x : y))) {
            Value result = exactCartesian(convert(x,true,span), convert(y,true,span), '/');
            return Value.rectangular(roundComponent(realPart(result), productZero(a,c) + productZero(b,d)),
                                     roundComponent(imaginaryPart(result), productZero(b,c) - productZero(a,d)));
        }
        return value(left.divide(right));
    }
    private static boolean wideDivisionComponent(double component) {
        // The floating path rescales the two divisor components together. Outside
        // this central range a dot-product term can underflow before the final scale.
        // Reserving a quarter of the exponent range per factor also covers squares.
        return component != 0 && Math.abs(Math.getExponent(component)) > Double.MAX_EXPONENT / 4;
    }
    private static double productZero(double x, double y) {
        return Math.copySign(0.0, x) * Math.copySign(1.0, y);
    }
    private static Value roundComponent(Value exact, double signedZero) {
        return new Value.Real(zero(exact) ? signedZero : Primitives.real(exact));
    }
    private static boolean finiteComponents(Value v) {
        for(Value part:List.of(realPart(v),imaginaryPart(v)))
            if(!Primitives.exact(part) && !Double.isFinite(Primitives.real(part)))return false;
        return true;
    }
    private static boolean losesExactComponent(Value v) {
        for(Value part:List.of(realPart(v),imaginaryPart(v))) {
            double approximation=Primitives.real(part);
            if(!Double.isFinite(approximation) || Primitives.compare(part,Primitives.exactReal(approximation))!=0)return true;
        }
        return false;
    }
    static Value exactCartesian(Value x,Value y,char op) {
        if (!(x instanceof Value.Cpx || y instanceof Value.Cpx)) return Primitives.exactCalculation(x,y,op);
        // Intermediate products are not public results and can exceed the public exact-size limit.
        Value a=realPart(x),b=imaginaryPart(x),c=realPart(y),d=imaginaryPart(y);
        Value ac=Primitives.exactCalculation(a,c,'*'),bd=Primitives.exactCalculation(b,d,'*');
        Value ad=Primitives.exactCalculation(a,d,'*'),bc=Primitives.exactCalculation(b,c,'*');
        if(op=='*')return Value.rectangular(Primitives.exactCalculation(ac,bd,'-'),Primitives.exactCalculation(ad,bc,'+'));
        Value denominator=Primitives.exactCalculation(Primitives.exactCalculation(c,c,'*'),Primitives.exactCalculation(d,d,'*'),'+');
        return Value.rectangular(Primitives.exactCalculation(Primitives.exactCalculation(ac,bd,'+'),denominator,'/'),
            Primitives.exactCalculation(Primitives.exactCalculation(bc,ad,'-'),denominator,'/'));
    }
    private static boolean hasUnrepresentableNaN(Value component) {
        if (!(component instanceof Value.Real)) return false;
        double value = ((Value.Real) component).value;
        // The two NaN literals preserve sign. eqv? also observes every payload bit.
        return Double.isNaN(value) && (Double.doubleToRawLongBits(value) & Long.MAX_VALUE)
                != Double.doubleToRawLongBits(Double.NaN);
    }
    static void install(Map<String,Value.Procedure> b) {
        put(b,"make-rectangular",2,(a,s) -> Value.rectangular(a.get(0),a.get(1)));
        put(b,"make-polar",2,(a,s) -> polar(a.get(0),a.get(1),s));
        put(b,"real-part",1,(a,s) -> realPart(require(a.get(0),s)));
        put(b,"imag-part",1,(a,s) -> imaginaryPart(require(a.get(0),s)));
        Primitives.Native sqrt = (Primitives.Native)b.get("sqrt");
        put(b,"magnitude",1,(a,s) -> {
            Value v = require(a.get(0),s);
            if (!exact(v)) return new Value.Real(approximate(v).abs());
            return Primitives.bounded(sqrt.call(List.of(squaredMagnitude(v)),s),s);
        });
        put(b,"angle",1,(a,s) -> {
            Value v=require(a.get(0),s);
            return new Value.Real(NumericLibrary.atan2(imaginaryPart(v),realPart(v)));
        });
        b.put("string->number",new Primitives.Native(1,2,(a,s) -> {
            if (!(a.get(0) instanceof Value.Str)) throw new Source.Error("assertion","Expected string",s);
            int radix = a.size()==2 ? radix(a.get(1),s) : 10;
            try {
                Value parsed = NumberSyntax.parse(((Value.Str)a.get(0)).text(),radix,s); return parsed==null ? Value.FALSE : parsed;
            } catch (Source.Error error) {
                if (error.code.equals("reader") || error.code.equals("restriction")) return Value.FALSE;
                throw error;
            }
        }));
        b.put("number->string",new Primitives.Native(1,3,(a,s) -> {
            Value number = require(a.get(0),s); int radix = a.size()>=2 ? radix(a.get(1),s) : 10;
            BigInteger precision = null;
            if (a.size()==3) {
                if (exact(number) || radix!=10) throw new Source.Error("assertion","Precision requires an inexact number and radix 10",s);
                precision = Primitives.integer(a.get(2),s);
                if (precision.signum() <= 0) throw new Source.Error("assertion","Precision must be positive",s);
            }
            if (hasUnrepresentableNaN(realPart(number)) || hasUnrepresentableNaN(imaginaryPart(number)))
                throw new Source.Error("restriction", "NaN payload has no external number representation", s);
            return new Value.Str(precision == null ? NumberSyntax.format(number,radix)
                                                   : NumberSyntax.format(number,radix,precision),true);
        }));
        Primitives.Native oldZero = (Primitives.Native)b.get("zero?");
        put(b,"zero?",1,(a,s) -> {
            Value n = require(a.get(0),s);
            return n instanceof Value.Cpx ? Value.bool(zero(realPart(n)) && zero(imaginaryPart(n))) : oldZero.call(a,s);
        });
        Primitives.Native oldExpt = (Primitives.Native)b.get("expt");
        put(b,"expt",2,(a,s) -> {
            Value base = require(a.get(0),s), exponent = require(a.get(1),s);
            if (zero(realPart(base)) && zero(imaginaryPart(base))) {
                if (zero(realPart(exponent)) && zero(imaginaryPart(exponent)))
                    return exact(base) && exact(exponent) ? new Value.Int(1) : new Value.Real(1);
                Value re=realPart(exponent);
                if (Primitives.exact(re) ? Primitives.numerator(re).signum()>0 : Primitives.real(re)>0)
                    return exact(base) && exact(exponent) ? ZERO : new Value.Real(0);
                throw new Source.Error("unsupported","Zero base requires a zero exponent or a positive real exponent component",s);
            }
            if (base instanceof Value.Cpx && exact(base) && exponent instanceof Value.Int)
                return NumericLibrary.exactIntegerPower(base, ((Value.Int) exponent).value, s);
            if (!exact(base) && exact(exponent) && finiteComponents(base)) {
                double re = Primitives.real(realPart(base)), im = Primitives.real(imaginaryPart(base));
                if (base instanceof Value.Cpx && re > 0 && im == 0.0 && exponent instanceof Value.Int) {
                    Value magnitude = oldExpt.call(List.of(realPart(base), exponent), s);
                    int sign = ((Value.Int) exponent).value.signum();
                    double imaginary = sign == 0 ? 0.0 : sign < 0 ? -im : im;
                    return Value.rectangular(magnitude, new Value.Real(imaginary));
                }
                // Preserve the exact multiple of pi, including the side of the negative real axis.
                if (re == 0.0) {
                    Value phase = Value.rational(BigInteger.valueOf(im < 0 ? -1 : 1), BigInteger.TWO);
                    return exactAxisPower(Primitives.exactReal(Math.abs(im)), phase,
                        realPart(exponent), imaginaryPart(exponent));
                }
                if (im == 0.0 && re < 0 && !(base instanceof Value.Real && exponent instanceof Value.Int)) {
                    Value phase = new Value.Int(Double.compare(im, -0.0) == 0 ? -1 : 1);
                    return exactAxisPower(Primitives.exactReal(-re), phase, realPart(exponent), imaginaryPart(exponent));
                }
                // 二进制浮点底数可以无损还原成有理数。先乘精确指数，再舍入幅值和相位。
                if ((im != 0.0 || !(exponent instanceof Value.Int))
                        && (exponent instanceof Value.Cpx || losesExactComponent(exponent)))
                    return exactBasePower(convert(base, true, s), exponent, s);
            }
            if (!exact(base) && exponent instanceof Value.Cpx && !exact(exponent)
                    && finiteComponents(base) && finiteComponents(exponent) && !zero(imaginaryPart(exponent))) {
                double x = Primitives.real(realPart(base)), y = Primitives.real(imaginaryPart(base));
                if (x != 0.0 && y != 0.0)
                    return exactBasePower(convert(base, true, s), exponent, s);
                // 在四个单位轴点上 log|z| 为零，虚部的零符号由实指数和辐角决定。
                double p = Primitives.real(realPart(exponent));
                if (p == 0.0 && Math.max(Math.abs(x), Math.abs(y)) == 1.0) {
                    double angle = StrictMath.atan2(y, x);
                    double growth = -angle * Primitives.real(imaginaryPart(exponent));
                    return value(Complex.ofCartesian(StrictMath.exp(growth), p * angle));
                }
            }
            if (exact(base) && !(exponent instanceof Value.Int)
                    && (Primitives.exact(realPart(exponent)) || Double.isFinite(Primitives.real(realPart(exponent))))
                    && (Primitives.exact(imaginaryPart(exponent)) || Double.isFinite(Primitives.real(imaginaryPart(exponent))))) {
                if (Primitives.exact(base) && exponent instanceof Value.Real) {
                    double rounded=Primitives.real(base);
                    if (Double.isFinite(rounded) && Primitives.compare(base,Primitives.exactReal(rounded))==0) {
                        try { return oldExpt.call(a,s); }
                        catch (Source.Error failure) { if (!failure.code.equals("unsupported")) throw failure; }
                    }
                }
                return exactBasePower(base,exponent,s);
            }
            if (!(base instanceof Value.Cpx) && !(exponent instanceof Value.Cpx)) {
                try { return oldExpt.call(a,s); } catch (Source.Error failure) { if (!failure.code.equals("unsupported")) throw failure; }
            }
            return value(approximate(base).pow(approximate(exponent)));
        });
        for (String op : List.of("exp","log","sin","cos","tan","asin","acos","atan","sqrt")) {
            Primitives.Native original = (Primitives.Native)b.get(op);
            b.put(op,new Primitives.Native(1,op.equals("atan") || op.equals("log") ? 2 : 1,(a,s) -> {
                Value input = require(a.get(0),s);
                if (op.equals("log")) for (Value argument : a) {
                    require(argument,s);
                    if (exact(argument) && zero(realPart(argument)) && zero(imaginaryPart(argument)))
                        throw new Source.Error("assertion","log is undefined for exact zero",s);
                }
                if (a.size()==2 && op.equals("atan")) return original.call(a,s);
                if (op.equals("atan") && input instanceof Value.Cpx && exact(input)) return exactArcTangent(input);
                if ((op.equals("asin") || op.equals("acos")) && input instanceof Value.Cpx
                        && exact(input) && losesExactComponent(input))
                    return exactInverseCircular((Value.Cpx) input, op.equals("acos"));
                if (input instanceof Value.Cpx && exact(input)
                        && (op.equals("exp") || op.equals("sin") || op.equals("cos") || op.equals("tan")))
                    return ExactComplexTrig.evaluate(op, (Value.Cpx) input, s);
                if (!(input instanceof Value.Cpx) && (a.size()==1 || !(require(a.get(1),s) instanceof Value.Cpx))) {
                    try {
                        if (op.equals("log") && a.size()==2) {
                            Value base=a.get(1);
                            boolean negative=Primitives.exact(base) ? Primitives.numerator(base).signum()<0 : Primitives.real(base)<0;
                            if (negative) throw new Source.Error("unsupported","Complex logarithm base",s);
                        }
                        return original.call(a,s);
                    } catch (Source.Error failure) { if (!failure.code.equals("unsupported")) throw failure; }
                }
                if (op.equals("sqrt") && exact(input)) {
                    Value re = realPart(input), im = imaginaryPart(input);
                    if (zero(im) && Primitives.numerator(re).signum()<0) {
                        Value positive = sqrt.call(List.of(Primitives.calculate(ZERO,re,'-',s)),s);
                        return Value.rectangular(ZERO,positive);
                    }
                    if(input instanceof Value.Cpx)return squareRoot(input);
                }
                Complex z = approximate(input);
                Complex result = op.equals("exp") ? z.exp() : op.equals("log") ? logarithm(input) : op.equals("sin") ? z.sin()
                    : op.equals("cos") ? z.cos() : op.equals("tan") ? z.tan() : op.equals("asin") ? z.asin()
                    : op.equals("acos") ? z.acos() : op.equals("atan") ? z.atan() : z.sqrt();
                if (a.size()==2) return changeLogBase(input, a.get(1), result);
                return value(result);
            }));
        }
    }
    static Value polar(Value radius,Value angle,Source.Span span) {
        if (!Primitives.number(radius) || !Primitives.number(angle)) throw new Source.Error("assertion","Expected real polar components",span);
        if (Primitives.exact(angle) && zero(angle)) return radius;
        double r = Primitives.real(radius);
        ReducedAngle reduced = ReducedAngle.of(angle, span);
        return Value.rectangular(new Value.Real(polarComponent(radius, r, reduced, true)),
                                 new Value.Real(polarComponent(radius, r, reduced, false)));
    }
    private static double polarComponent(Value radius, double roundedRadius, ReducedAngle angle, boolean cosine) {
        Value tiny = angle.tinySine(cosine);
        if (tiny != null && !zero(radius) && (Primitives.exact(radius) || Double.isFinite(roundedRadius)))
            return Primitives.real(NumericLibrary.multiplyExact(exactFinite(radius), tiny));
        return polarComponent(radius, roundedRadius, angle.component(cosine));
    }
    private static double polarComponent(Value radius,double roundedRadius,double direction) {
        if (Primitives.exact(radius) && Double.isInfinite(roundedRadius) && Double.isFinite(direction)) {
            if (direction == 0.0) return roundedRadius < 0 ? -direction : direction;
            return NumericLibrary.multiplyApproximation(direction,radius);
        }
        return roundedRadius*direction;
    }
    private static int radix(Value value,Source.Span span) {
        BigInteger n = Primitives.integer(value,span);
        if (!List.of(BigInteger.valueOf(2),BigInteger.valueOf(8),BigInteger.TEN,BigInteger.valueOf(16)).contains(n))
            throw new Source.Error("assertion","Expected radix 2, 8, 10, or 16",span);
        return n.intValue();
    }
    private static void put(Map<String,Value.Procedure> b,String name,int count,Primitives.Body body) { b.put(name,new Primitives.Native(count,count,body)); }
}
