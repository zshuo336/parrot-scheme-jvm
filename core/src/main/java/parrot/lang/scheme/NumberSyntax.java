package parrot.lang.scheme;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Locale;

final class NumberSyntax {
    private NumberSyntax() {}
    static Value parse(String raw,int defaultRadix,Source.Span span) {
        RuntimeChecks.work(1L + raw.length());
        ResourceBudget.allocate(64L + 6L * raw.length());
        if (raw.equals("...")) return null;
        String token = raw.toLowerCase(Locale.ROOT); int radix = defaultRadix; Boolean exact = null; boolean radixSeen = false;
        while (token.startsWith("#") && token.length()>=2) {
            char prefix = token.charAt(1);
            if (prefix=='e' || prefix=='i') {
                if (exact!=null) throw error("Duplicate exactness prefix",span); exact = prefix=='e';
            } else if ("bodx".indexOf(prefix)>=0) {
                if (radixSeen) throw error("Duplicate radix prefix",span); radixSeen = true;
                radix = prefix=='b' ? 2 : prefix=='o' ? 8 : prefix=='x' ? 16 : 10;
            } else break;
            token = token.substring(2);
        }
        boolean candidate = radixSeen || exact!=null || defaultRadix!=10 || token.equals("+i") || token.equals("-i")
            || !token.isEmpty() && (token.charAt(0)>='0' && token.charAt(0)<='9' || token.matches("[+.-][0-9.].*") || token.matches("[+-](inf|nan)\\.0.*"));
        if (!candidate) return null;
        if (raw.length() > Reader.MAX_NUMERIC_TOKEN) throw new Source.Error("restriction","Numeric token length limit exceeded",span);
        try {
            Value result; int polar = token.indexOf('@');
            if (polar>=0) {
                if (token.indexOf('@',polar+1)>=0) throw new NumberFormatException();
                Value radius = real(token.substring(0,polar),radix,exact,span);
                Value angle = real(token.substring(polar+1),radix,exact,span);
                result = Boolean.TRUE.equals(exact) && ComplexNumbers.zero(radius) ? radius : ComplexNumbers.polar(radius,angle,span);
                if (Boolean.TRUE.equals(exact) && !ComplexNumbers.exact(result))
                    throw error("Exact polar number is not representable",span);
            } else if (token.endsWith("i")) {
                String body = token.substring(0,token.length()-1); int split = -1;
                for (int i=1;i<body.length();i++) {
                    RuntimeChecks.check();
                    char ch = body.charAt(i), previous = body.charAt(i-1);
                    if ((ch=='+' || ch=='-') && (radix!=10 || "esfdl".indexOf(previous)<0)) split = i;
                }
                Value re = new Value.Int(0); String im = body;
                if (split>=0) { re = real(body.substring(0,split),radix,exact,span); im = body.substring(split); }
                else if (!body.startsWith("+") && !body.startsWith("-")) throw new NumberFormatException();
                if (im.equals("+") || im.equals("-")) im += "1";
                result = Value.rectangular(re,real(im,radix,exact,span));
            } else result = real(token,radix,exact,span);
            return Primitives.bounded(result,span);
        } catch (NumberFormatException | ArithmeticException failure) { throw error("Invalid number: "+raw,span); }
    }
    private static Value real(String token,int radix,Boolean exact,Source.Span span) {
        Value result;
        if (token.matches("[+-](inf|nan)\\.0")) {
            if (Boolean.TRUE.equals(exact)) throw error("Infinity and NaN cannot be exact",span);
            double magnitude = token.contains("nan") ? Double.NaN : Double.POSITIVE_INFINITY;
            return new Value.Real(Math.copySign(magnitude, token.charAt(0) == '-' ? -1.0 : 1.0));
        }
        int slash = token.indexOf('/');
        if (slash>=0) {
            String numerator = token.substring(0,slash), denominator = token.substring(slash+1);
            if (denominator.startsWith("+") || denominator.startsWith("-")) throw new NumberFormatException();
            result = Value.rational(integer(numerator,radix),integer(denominator,radix));
        } else if (radix==10 && token.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[esfdl][+-]?[0-9]+)?(?:\\|[0-9]+)?")) {
            int precision = token.indexOf('|');
            boolean decimal = token.contains(".") || token.matches(".*[esfdl].*") || precision>=0;
            if (!decimal) result = new Value.Int(integer(token,10));
            else {
                String normalized = (precision<0 ? token : token.substring(0,precision)).replaceAll("[sfdl]","e");
                BigInteger width = null;
                if (precision>=0) {
                    RuntimeCosts.integerBits(4L * (token.length() - precision - 1));
                    width = new BigInteger(token.substring(precision+1));
                }
                result = decimal(normalized,width,Boolean.TRUE.equals(exact),span);
            }
        } else result = new Value.Int(integer(token,radix));
        result = Primitives.bounded(result,span);
        return Boolean.FALSE.equals(exact) && !(result instanceof Value.Real)
            ? new Value.Real(Primitives.numerator(result).signum()==0 && token.startsWith("-") ? -0.0 : Primitives.real(result)) : result;
    }
    private static Value decimal(String text,BigInteger width,boolean exact,Source.Span span) {
        double nearest = Double.parseDouble(text);
        if (width != null && width.signum() == 0)
            return exact ? new Value.Int(0) : new Value.Real(Math.copySign(0.0,nearest));
        if (!exact && (width == null || width.compareTo(BigInteger.valueOf(53)) >= 0 || !Double.isFinite(nearest) || nearest==0.0))
            return new Value.Real(nearest);
        if (exact && nearest == 0.0) {
            // A zero significand is exact even if its exponent exceeds BigDecimal's scale.
            boolean zero = true;
            for (int i = 0; i < text.length() && text.charAt(i) != 'e'; i++) {
                if (text.charAt(i) >= '1' && text.charAt(i) <= '9') { zero = false; break; }
            }
            if (zero) return new Value.Int(0);
        }
        RuntimeCosts.integerBits(4L * text.length());
        BigDecimal number;
        try {
            number = new BigDecimal(text);
        } catch (NumberFormatException outOfRange) {
            // The caller has checked the decimal grammar. BigDecimal limits the exponent
            // and scale to int even when the Scheme input has a valid wider exponent.
            throw new Source.Error("restriction", "Decimal exponent exceeds representable range", span);
        }
        int scale = number.scale();
        // 10^n > 2^(3n). Reject far-out magnitudes before allocating a power of ten.
        // Account for all coefficient digits so equivalent decimal spellings share the same range.
        long decimalOrder = (long) number.precision() - 1 - scale;
        if (exact && Math.abs(decimalOrder) > Primitives.exactBitLimit() / 3 + 2)
            throw new Source.Error("restriction", "Decimal magnitude exceeds exact number limit", span);
        RuntimeCosts.integerBits(4L * (text.length() + Math.abs((long)scale)));
        Value rational = scale>=0 ? Value.rational(number.unscaledValue(),BigInteger.TEN.pow(scale))
            : new Value.Int(number.unscaledValue().multiply(BigInteger.TEN.pow(-scale)));
        if (width != null) rational = roundSignificand(rational,width,span);
        return exact ? rational : new Value.Real(Math.copySign(Primitives.real(rational),nearest));
    }
    private static Value roundSignificand(Value value,BigInteger requested,Source.Span span) {
        BigInteger signed = Primitives.numerator(value), n = signed.abs(), d = Primitives.denominator(value);
        if (n.signum()==0) return value;
        if (d.bitCount() == 1 && requested.compareTo(BigInteger.valueOf(n.bitLength() - n.getLowestSetBit())) >= 0)
            return value;
        // Every distinct fraction with a B-bit denominator is at least 1/(d * 2^B)
        // away from n/d. Beyond this width, rounding cannot reach a representable fraction.
        long separationBits = (long)n.bitLength() + Primitives.exactBitLimit() + 1;
        if (requested.compareTo(BigInteger.valueOf(Math.min(separationBits, Integer.MAX_VALUE))) > 0)
            throw new Source.Error("restriction", "Exact result exceeds the supported rational size", span);
        int width = requested.intValueExact();
        RuntimeCosts.integerBits((long)Math.max(n.bitLength(), d.bitLength()) + width + 1);
        int exponent = n.bitLength()-d.bitLength();
        if ((exponent>=0 ? n.compareTo(d.shiftLeft(exponent)) : n.shiftLeft(-exponent).compareTo(d))<0) exponent--;
        long distance = (long) exponent - width + 1;
        if (Math.abs(distance) > Integer.MAX_VALUE)
            throw new Source.Error("restriction", "Exact significand shift exceeds representable range", span);
        int shift = (int) distance;
        if (shift<0) n = n.shiftLeft(-shift); else d = d.shiftLeft(shift);
        // Round the exact decimal ratio once, retaining the even significand at a midpoint.
        BigInteger[] qr = n.divideAndRemainder(d);
        int comparison = qr[1].shiftLeft(1).compareTo(d);
        if (comparison>0 || comparison==0 && qr[0].testBit(0)) qr[0] = qr[0].add(BigInteger.ONE);
        BigInteger rounded = signed.signum()<0 ? qr[0].negate() : qr[0];
        return shift>=0 ? new Value.Int(rounded.shiftLeft(shift)) : Value.rational(rounded,BigInteger.ONE.shiftLeft(-shift));
    }
    private static BigInteger integer(String token,int radix) {
        String digits = token.startsWith("+") || token.startsWith("-") ? token.substring(1) : token;
        if (digits.isEmpty()) throw new NumberFormatException();
        for (int i=0;i<digits.length();i++) {
            RuntimeChecks.check();
            int ch = digits.charAt(i), n = ch>='0' && ch<='9' ? ch-'0' : ch>='a' && ch<='f' ? ch-'a'+10 : -1;
            if (n<0 || n>=radix) throw new NumberFormatException();
        }
        RuntimeCosts.integerBits((long)digits.length() * (32 - Integer.numberOfLeadingZeros(radix - 1)));
        return new BigInteger(token,radix);
    }
    static String format(Value value,int radix) {
        if (radix != 10 && value instanceof Value.Cpx) {
            Value.Cpx z = (Value.Cpx) value;
            // The pure-imaginary spelling leaves the real zero implicit and exact.
            if (Primitives.exact(z.real) && z.imaginary instanceof Value.Real)
                return Double.compare(Primitives.real(z.imaginary), 0.0) < 0 ? "#i-0i" : "#i+0i";
        }
        return (radix!=10 && !ComplexNumbers.exact(value) ? "#i" : "") + formatBody(value,radix,null);
    }
    static String format(Value value,int radix,int precision) {
        return format(value,radix,BigInteger.valueOf(precision));
    }
    static String format(Value value,int radix,BigInteger precision) {
        return formatBody(value,radix,precision);
    }
    static String formatReal(double number) { return formatReal(number,null); }
    private static String formatReal(double number,BigInteger precision) {
        if (Double.isNaN(number)) return Double.doubleToRawLongBits(number) < 0 ? "-nan.0" : "+nan.0";
        if (number==Double.POSITIVE_INFINITY) return "+inf.0";
        if (number==Double.NEGATIVE_INFINITY) return "-inf.0";
        long bits = Double.doubleToRawLongBits(number);
        long significand = bits & ((1L<<52)-1);
        boolean subnormal = (bits & (2047L<<52))==0 && significand!=0;
        int width = 53;
        BigInteger printedWidth = precision;
        if (precision!=null) {
            if ((bits & (2047L<<52))!=0) significand |= 1L<<52;
            int minimum = significand == 0 ? 1 :
                64-Long.numberOfLeadingZeros(significand)-Long.numberOfTrailingZeros(significand);
            printedWidth = precision.max(BigInteger.valueOf(minimum));
            width = printedWidth.min(BigInteger.valueOf(53)).intValue();
        } else if (subnormal) {
            // Lost leading bits reduce the precision of the fixed binary64 subnormal grid.
            width = 64-Long.numberOfLeadingZeros(significand);
            printedWidth = BigInteger.valueOf(width);
        }
        String body = number==0.0 ? "0.0" : decimalText(shortestDecimal(Math.abs(number),width));
        if (printedWidth != null) RuntimeCosts.integers(printedWidth);
        return (bits<0 ? "-" : "")+body+(printedWidth == null ? "" : "|"+printedWidth);
    }
    private static BigDecimal shortestDecimal(double number,int width) {
        BigDecimal exact = new BigDecimal(number);
        // The two neighbours on each decimal grid bracket every possible shorter result.
        // Binary64 always has a round-tripping representation with at most 17 digits.
        for (int digits=1;digits<=17;digits++) {
            RuntimeChecks.work(128);
            ResourceBudget.allocate(2048);
            BigDecimal lower = exact.round(new MathContext(digits,RoundingMode.DOWN));
            BigDecimal upper = exact.round(new MathContext(digits,RoundingMode.UP));
            boolean low = decimalMatches(lower,number,width), high = decimalMatches(upper,number,width);
            if (low || high) {
                if (!low) return upper.stripTrailingZeros();
                if (!high) return lower.stripTrailingZeros();
                int distance = exact.subtract(lower).compareTo(upper.subtract(exact));
                return (distance<0 || distance==0 && !lower.unscaledValue().testBit(0) ? lower : upper).stripTrailingZeros();
            }
        }
        throw new IllegalStateException("No round-tripping binary64 decimal");
    }
    private static boolean decimalMatches(BigDecimal candidate,double number,int width) {
        String text = candidate.toString();
        double parsed = width>=53 ? Double.parseDouble(text) : ((Value.Real)decimal(text,BigInteger.valueOf(width),false,null)).value;
        return Double.doubleToRawLongBits(parsed)==Double.doubleToRawLongBits(number);
    }
    private static String decimalText(BigDecimal number) {
        String digits = number.unscaledValue().toString();
        int exponent = digits.length()-number.scale()-1;
        if (exponent>=-3 && exponent<7) {
            String text = number.toPlainString();
            return text.indexOf('.')>=0 ? text : text+".0";
        }
        return digits.charAt(0)+"."+(digits.length()==1 ? "0" : digits.substring(1))+"E"+exponent;
    }
    private static String formatBody(Value value,int radix,BigInteger precision) {
        if (value instanceof Value.Int) {
            RuntimeCosts.integers(((Value.Int)value).value);
            return ((Value.Int)value).value.toString(radix);
        }
        if (value instanceof Value.Rat) {
            RuntimeCosts.integers(Primitives.numerator(value), Primitives.denominator(value));
            return Primitives.numerator(value).toString(radix)+"/"+Primitives.denominator(value).toString(radix);
        }
        if (value instanceof Value.Real) {
            double real = ((Value.Real)value).value;
            if (radix!=10 && Double.isFinite(real)) {
                if (Double.doubleToRawLongBits(real)==Long.MIN_VALUE) return "-0";
                return formatBody(Primitives.exactReal(real),radix,null);
            }
            return formatReal(real,precision);
        }
        Value.Cpx complex = (Value.Cpx)value; String imaginary = formatBody(complex.imaginary,radix,precision);
        return formatBody(complex.real,radix,precision)+(imaginary.startsWith("+") || imaginary.startsWith("-") ? "" : "+")+imaginary+"i";
    }
    private static Source.Error error(String message,Source.Span span) { return new Source.Error("reader",message,span); }
}
