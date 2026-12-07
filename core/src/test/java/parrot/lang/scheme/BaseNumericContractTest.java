package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BaseNumericContractTest {
    private static final Source.Span HERE = new Source.Span("base-numeric.ss",0,0,1,1);
    private static String evaluate(String source) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("base-numeric.ss","(import (rnrs)) "+source).value.toString();
        }
    }
    private static Map<String,Value.Procedure> bindings() {
        try (Ports.Session io = new Ports.Session(text -> {},null)) { return Primitives.create(io); }
    }
    private static List<Value> invoke(Map<String,Value.Procedure> b,String name,Value... args) {
        Value.Procedure p=b.get(name);assertNotNull(p,name);
        return p instanceof Primitives.Native ? List.of(((Primitives.Native)p).call(Arrays.asList(args),HERE))
            : ((Primitives.Multiple)p).call(Arrays.asList(args),HERE);
    }
    private static final class Fraction implements Comparable<Fraction> {
        final BigInteger n,d;
        Fraction(long n,long d) { this(BigInteger.valueOf(n),BigInteger.valueOf(d)); }
        Fraction(BigInteger a,BigInteger b) {
            if(b.signum()<0) { a=a.negate();b=b.negate(); }
            BigInteger g=a.gcd(b);n=a.divide(g);d=b.divide(g);
        }
        Fraction add(Fraction b) { return new Fraction(n.multiply(b.d).add(b.n.multiply(d)),d.multiply(b.d)); }
        Fraction subtract(Fraction b) { return add(b.negate()); }
        Fraction negate() { return new Fraction(n.negate(),d); }
        Fraction multiply(Fraction b) { return new Fraction(n.multiply(b.n),d.multiply(b.d)); }
        Fraction divide(Fraction b) { return new Fraction(n.multiply(b.d),d.multiply(b.n)); }
        BigInteger floor() {
            BigInteger[] qr=n.divideAndRemainder(d);
            return n.signum()<0 && qr[1].signum()!=0 ? qr[0].subtract(BigInteger.ONE) : qr[0];
        }
        BigInteger ceiling() { return negate().floor().negate(); }
        Value value() { return Value.rational(n,d); }
        public int compareTo(Fraction b) { return n.multiply(b.d).compareTo(b.n.multiply(d)); }
        public String toString() { return d.equals(BigInteger.ONE)?n.toString():n+"/"+d; }
    }
    private static Fraction fraction(Random random) { return new Fraction(random.nextInt(2001)-1000,random.nextInt(40)+1); }
    private static Fraction read(Value v) { return new Fraction(Primitives.numerator(v),Primitives.denominator(v)); }
    private static final class Call {
        final int min,max;final List<String> args;
        Call(int min,int max,String sample) { this.min=min;this.max=max;args=List.of(sample.split(" ")); }
    }
    private static void add(Map<String,Call> b,String names,int min,int max,String sample) {
        for(String name:names.split(" "))assertNull(b.put(name,new Call(min,max,sample)),name);
    }
    private static Map<String,Call> calls() {
        Map<String,Call> b=new LinkedHashMap<>();
        add(b,"number? complex? real? rational? integer? real-valued? rational-valued? integer-valued?",1,1,"3");
        add(b,"exact? inexact? exact inexact zero? positive? negative? finite? infinite? nan? abs",1,1,"3");
        add(b,"odd? even? numerator denominator",1,1,"3");
        add(b,"= < > <= >=",2,Integer.MAX_VALUE,"1 2 3");
        add(b,"min max",1,Integer.MAX_VALUE,"1 2 3");add(b,"+ * gcd lcm",0,Integer.MAX_VALUE,"1 2 3");
        add(b,"- /",1,Integer.MAX_VALUE,"1 2 3");
        add(b,"div mod div0 mod0 div-and-mod div0-and-mod0",2,2,"13/2 3/2");
        add(b,"floor ceiling truncate round",1,1,"3/2");add(b,"rationalize",2,2,"3/10 1/10");
        add(b,"exp sin cos tan asin acos sqrt",1,1,"1/2");add(b,"log atan",1,2,"2 3");
        add(b,"exact-integer-sqrt",1,1,"42");add(b,"expt",2,2,"2 3");
        add(b,"make-rectangular make-polar",2,2,"2 3");add(b,"real-part imag-part magnitude angle",1,1,"2+3i");
        add(b,"number->string",1,3,"1.5 10 20");add(b,"string->number",1,2,"\"12\" 10");return b;
    }
    private static void rejected(String expression) {
        assertEquals("#t",evaluate("(guard (c ((assertion-violation? c) #t) (else #f)) "+expression+" #f)"),expression);
    }
    @Test void everyBaseNumericCallShapeChecksArityAndEveryArgument() {
        for(Map.Entry<String,Call> row:calls().entrySet()) {
            String name=row.getKey();Call c=row.getValue();
            assertEquals("#t",evaluate("(call-with-values (lambda () ("+name+" "+String.join(" ",c.args)+")) (lambda results #t))"),name);
            if(c.min>0)rejected("("+name+" "+String.join(" ",c.args.subList(0,c.min-1))+")");
            if(c.max<Integer.MAX_VALUE)rejected("("+name+" "+String.join(" ",java.util.Collections.nCopies(c.max+1,"1"))+")");
            if(List.of("number?","complex?","real?","rational?","integer?","real-valued?","rational-valued?","integer-valued?").contains(name))continue;
            for(int i=0;i<c.args.size();i++) {
                List<String> args=new ArrayList<>(c.args);args.set(i,"#f");
                rejected("("+name+" "+String.join(" ",args)+")");
            }
        }
    }
    @Test void absoluteValueClearsTheBinary64SignAndPreservesExactNumbers() {
        assertEquals("(+inf.0 +inf.0 #t #t #t #t #t #t)",evaluate(
            "(define tiny (inexact (/ 1 (expt 2 1074)))) "
            +"(list (/ 1.0 (abs -0.0)) (/ 1.0 (abs 0.0)) (eqv? (abs (- tiny)) tiny) "
            +"(eqv? (abs -inf.0) +inf.0) (nan? (abs +nan.0)) (eqv? (abs -3/5) 3/5) "
            +"(eqv? (abs (- (expt 2 200))) (expt 2 200)) (eqv? (abs 0) 0))"));
    }
    @Test void numericTowerPredicatesDistinguishRealObjectsFromZeroImaginaryValues() {
        assertEquals("((#t #t #t #t #t #t #t #t #t #f) (#t #t #t #t #f #t #t #f #t #f) "
            +"(#t #t #t #t #t #t #t #t #f #t) (#t #t #t #f #f #t #f #f #f #t) "
            +"(#t #t #f #f #f #t #t #t #f #t) (#t #t #f #f #f #f #f #f #t #f) "
            +"(#f #f #f #f #f #f #f #f))",evaluate("(define (classify n) "
            +"(append (map (lambda (p) (p n)) (list number? complex? real? rational? integer? real-valued? rational-valued? integer-valued?)) "
            +"(if (number? n) (list (exact? n) (inexact? n)) '()))) "
            +"(map classify (list 3 1/2 3.0 +inf.0 3.0+0.0i 1+2i 'symbol))"));
    }
    @Test void comparisonsKeepExactOrderingNaNsAndValidateAfterAnEarlyFalse() {
        assertEquals("(#f #t #t #t #t #t #t #f #f #f #f #f)",evaluate("(define huge (expt 10 1000)) "
            +"(define tiny (/ 1 huge)) (list (= 9007199254740993 9007199254740992.0) "
            +"(> 9007199254740993 9007199254740992.0) (> huge 1e300) (> tiny 0.0) "
            +"(< (- tiny) -0.0) (= 1+2i 1.0+2.0i) (= 3 3.0+0.0i) "
            +"(= +nan.0 +nan.0) (< +nan.0 1) (> +nan.0 1) (<= 1 +nan.0) (>= 1 +nan.0))"));
        for(String name:List.of("=","<",">","<=",">="))rejected("("+name+" 3 2 #f)");
        rejected("(min +nan.0 #f)");rejected("(max +nan.0 #f)");
    }
    @Test void signsParityExtremaAndAbsoluteValuesKeepExactnessAndFiniteClassification() {
        assertEquals("(#t #f #t #t #f #t #f #t #f #t #t 1/3 4.0 3/2 +inf.0)",evaluate("(define h (expt 10 1000)) "
            +"(list (finite? h) (infinite? h) (positive? (/ 1 h)) (negative? (/ -1 h)) "
            +"(zero? (/ 1 h)) (zero? 0.0-0.0i) (positive? -0.0) (odd? -3.0) (even? -3) "
            +"(even? h) (odd? (+ h 1)) (min 1/3 1/2) (max 4 3.0) (abs -3/2) (abs -inf.0))"));
        assertEquals("(#t #t #t #t)",evaluate("(list (nan? (min 1 +nan.0)) (nan? (max 1 +nan.0)) "
            +"(= (max +inf.0 1) +inf.0) (= (min -inf.0 1) -inf.0))"));
    }
    @Test void exactArithmeticMatchesIndependentReducedFractionEquations() {
        Map<String,Value.Procedure> b=bindings();Random r=new Random(763825);
        for(int i=0;i<400;i++) {
            Fraction x=fraction(r),y=fraction(r);
            for(String op:List.of("+","-","*","/")) {
                if(op.equals("/")&&y.n.signum()==0)continue;
                Fraction expected=op.equals("+")?x.add(y):op.equals("-")?x.subtract(y):op.equals("*")?x.multiply(y):x.divide(y);
                assertEquals(expected.toString(),invoke(b,op,x.value(),y.value()).get(0).toString(),op);
            }
        }
        assertEquals("(0 1 -3 1/3 -4 1/6)",evaluate("(list (+) (*) (- 3) (/ 3) (- 1 2 3) (/ 1 2 3))"));
        rejected("(/ 1 0)");rejected("(/ 0)");
    }
    @Test void exactComplexArithmeticMatchesIndependentCartesianFractions() {
        Map<String,Value.Procedure> b=bindings();Random r=new Random(181953);
        for(int i=0;i<160;i++) {
            Fraction a=fraction(r),c=fraction(r),d=fraction(r),e=fraction(r);
            Value x=Value.rectangular(a.value(),c.value()),y=Value.rectangular(d.value(),e.value());
            for(String op:List.of("+","-","*","/")) {
                Fraction re,im;
                if(op.equals("+")) { re=a.add(d);im=c.add(e); }
                else if(op.equals("-")) { re=a.subtract(d);im=c.subtract(e); }
                else if(op.equals("*")) { re=a.multiply(d).subtract(c.multiply(e));im=a.multiply(e).add(c.multiply(d)); }
                else {
                    Fraction norm=d.multiply(d).add(e.multiply(e));if(norm.n.signum()==0)continue;
                    re=a.multiply(d).add(c.multiply(e)).divide(norm);im=c.multiply(d).subtract(a.multiply(e)).divide(norm);
                }
                Value actual=invoke(b,op,x,y).get(0);
                assertEquals(re.toString(),read(ComplexNumbers.realPart(actual)).toString(),op);
                assertEquals(im.toString(),read(ComplexNumbers.imaginaryPart(actual)).toString(),op);
                assertTrue(ComplexNumbers.exact(actual));
            }
        }
    }
    @Test void conversionsAndRationalPartsPreserveExactBinaryValuesAndComplexComponents() {
        assertEquals("(3602879701896397/36028797018963968 1/8 1/2+1/4i 0.5+0.25i 0 "
            +"3 2 3.0 4.0 0 1)",evaluate("(list (exact 0.1) (exact 0.125) (exact 0.5+0.25i) "
            +"(inexact 1/2+1/4i) (exact -0.0) (numerator 6/4) (denominator 6/4) "
            +"(numerator 0.75) (denominator 0.75) (numerator 0) (denominator 0))"));
        for(String expression:List.of("(numerator +inf.0)","(denominator +nan.0)","(exact 'bad)"))rejected(expression);
        for(String value:List.of("+inf.0","-inf.0","+nan.0","1.0+nan.0i","+inf.0+1.0i"))
            assertEquals("#t",evaluate("(guard (c ((implementation-restriction-violation? c) #t)) (exact "+value+") #f)"));
        assertEquals("(#t #t)",evaluate("(define tiny (inexact (/ 1 (expt 2 1074)))) "
            +"(list (= (exact tiny) (/ 1 (expt 2 1074))) (= (inexact (exact tiny)) tiny))"));
    }
    @Test void euclideanAndBalancedRationalDivisionMatchIndependentIntervalModels() {
        Map<String,Value.Procedure> b=bindings();Random random=new Random(486133);
        for(int i=0;i<500;i++) {
            Fraction x=fraction(random),y=fraction(random);if(y.n.signum()==0)continue;
            Fraction magnitude=y.n.signum()<0?y.negate():y;
            for(boolean balanced:List.of(false,true)) {
                BigInteger q=x.divide(magnitude).floor();
                Fraction remainder=x.subtract(magnitude.multiply(new Fraction(q,BigInteger.ONE)));
                if(balanced&&remainder.multiply(new Fraction(2,1)).compareTo(magnitude)>=0) { q=q.add(BigInteger.ONE);remainder=remainder.subtract(magnitude); }
                if(y.n.signum()<0)q=q.negate();
                String suffix=balanced?"0":"";
                assertEquals(q.toString(),invoke(b,"div"+suffix,x.value(),y.value()).get(0).toString());
                assertEquals(remainder.toString(),invoke(b,"mod"+suffix,x.value(),y.value()).get(0).toString());
                List<Value> both=invoke(b,balanced?"div0-and-mod0":"div-and-mod",x.value(),y.value());
                assertEquals(2,both.size());assertEquals(q.toString(),both.get(0).toString());assertEquals(remainder.toString(),both.get(1).toString());
            }
        }
        assertEquals("((4 1/2) (-4 1/2) (2 -1) (4.0 0.5))",evaluate("(list "
            +"(call-with-values (lambda () (div-and-mod 13/2 3/2)) list) "
            +"(call-with-values (lambda () (div-and-mod 13/2 -3/2)) list) "
            +"(call-with-values (lambda () (div0-and-mod0 3 2)) list) "
            +"(call-with-values (lambda () (div-and-mod 6.5 1.5)) list))"));
    }
    @Test void divisionAndIntegerOnlyProceduresRaiseTheRequiredAssertionConditions() {
        for(String op:List.of("div","mod","div0","mod0","div-and-mod","div0-and-mod0")) {
            rejected("("+op+" 3 0)");
            rejected("("+op+" 3+0.0i 2)");
        }
        for(String op:List.of("odd?","even?","gcd","lcm"))
            for(String x:List.of("1/2","0.5","+inf.0","+nan.0","3+0.0i"))rejected("("+op+" "+x+")");
        for(String x:List.of("-1","1.0","1/2","1+i"))rejected("(exact-integer-sqrt "+x+")");
        rejected("(log 0)");rejected("(log 2 0)");
    }
    @Test void undefinedInexactDivisionReturnsOneOrTwoNaNs() {
        for (String op : List.of("div", "mod", "div0", "mod0", "div-and-mod", "div0-and-mod0")) {
            String expected = op.contains("-and-") ? "(#t #t)" : "(#t)";
            for (String args : List.of("3 0.0", "3 -0.0", "3.0 0", "0.0 0.0",
                    "+inf.0 3", "-inf.0 3", "+nan.0 3", "2 +nan.0", "+inf.0 -inf.0")) {
                assertEquals(expected, evaluate("(call-with-values (lambda () (" + op + " " + args
                    + ")) (lambda values (map nan? values)))"), op + " " + args);
            }
        }
    }
    @Test void roundingAndRationalPartsMatchIndependentSmallIntegerModels() {
        Map<String,Value.Procedure> b=bindings();
        for(int n=-48;n<=48;n++)for(int d=1;d<=12;d++) {
            Fraction x=new Fraction(n,d);double a=(double)n/d;
            for(String op:List.of("floor","ceiling","truncate","round")) {
                long expected=(long)(op.equals("floor")?Math.floor(a):op.equals("ceiling")?Math.ceil(a):op.equals("round")?Math.rint(a):a);
                assertEquals(Long.toString(expected),invoke(b,op,x.value()).get(0).toString(),op+" "+x);
            }
            assertEquals(x.n.toString(),invoke(b,"numerator",x.value()).get(0).toString());
            assertEquals(x.d.toString(),invoke(b,"denominator",x.value()).get(0).toString());
        }
        assertEquals("(-2.0 -1.0 -1.0 -2.0 #t #t)",evaluate("(list (floor -1.5) (ceiling -1.5) "
            +"(truncate -1.5) (round -1.5) (infinite? (floor +inf.0)) (nan? (round +nan.0)))"));
    }
    @Test void rationalizeMatchesAnIndependentSmallestDenominatorSearch() {
        Map<String,Value.Procedure> b=bindings();Random r=new Random(784421);
        for(int i=0;i<200;i++) {
            Fraction x=new Fraction(r.nextInt(81)-40,r.nextInt(12)+1),t=new Fraction(r.nextInt(9),r.nextInt(20)+1);
            Fraction lo=x.subtract(t),hi=x.add(t),expected=null;
            for(int q=1;q<=40;q++) {
                BigInteger first=lo.multiply(new Fraction(q,1)).ceiling(),last=hi.multiply(new Fraction(q,1)).floor();
                if(first.compareTo(last)<=0) {
                    BigInteger p=first.signum()>0?first:last.signum()<0?last:BigInteger.ZERO;
                    expected=new Fraction(p,BigInteger.valueOf(q));break;
                }
            }
            assertNotNull(expected);
            assertEquals(expected.toString(),invoke(b,"rationalize",x.value(),t.value()).get(0).toString());
            assertEquals(expected.toString(),invoke(b,"rationalize",x.value(),t.negate().value()).get(0).toString());
        }
    }
    @Test void rationalizeClassifiesOriginalExactObjectsBeforeAnyBinary64Conversion() {
        assertEquals("(0.0 0.0 +inf.0 -inf.0 #t #t #t #t #t 0.0)",evaluate("(define h (expt 10 1000)) "
            +"(list (rationalize h +inf.0) (rationalize (- h) -inf.0) "
            +"(rationalize +inf.0 h) (rationalize -inf.0 (- h)) "
            +"(nan? (rationalize +inf.0 +inf.0)) (nan? (rationalize -inf.0 -inf.0)) "
            +"(nan? (rationalize h +nan.0)) (nan? (rationalize +nan.0 h)) "
            +"(= (rationalize (/ 1 h) 0) (/ 1 h)) (rationalize (/ 1 h) +inf.0))"));
    }
    @Test void gcdAndLcmMatchIndependentEuclidAndPreserveInexactContagion() {
        Map<String,Value.Procedure> b=bindings();Random r=new Random(449535);
        for(int i=0;i<300;i++) {
            int x=r.nextInt(2001)-1000,y=r.nextInt(2001)-1000;long a=Math.abs(x),c=Math.abs(y);
            while(c!=0) { long next=a%c;a=c;c=next; }
            long lcm=a==0?0:Math.abs((long)x*y)/a;
            assertEquals(Long.toString(a),invoke(b,"gcd",new Value.Int(x),new Value.Int(y)).get(0).toString());
            assertEquals(Long.toString(lcm),invoke(b,"lcm",new Value.Int(x),new Value.Int(y)).get(0).toString());
        }
        assertEquals("(0 1 4.0 36.0 0.0 0)",evaluate("(list (gcd) (lcm) (gcd 32.0 -36) (lcm 4.0 9) (lcm 0 2.0) (gcd 0 0))"));
        rejected("(lcm 0 #f)");rejected("(gcd 1 #f)");
    }
    @Test void powersAndIntegerSquareRootsKeepExactResultsAndBothReturnValues() {
        Map<String,Value.Procedure> b=bindings();
        for(int n=-5;n<=5;n++)for(int exponent=-8;exponent<=8;exponent++) {
            if(n==0&&exponent<0)continue;
            BigInteger numerator=BigInteger.valueOf(n).pow(Math.abs(exponent));
            Fraction expected=exponent<0?new Fraction(BigInteger.ONE,numerator):new Fraction(numerator,BigInteger.ONE);
            assertEquals(expected.toString(),invoke(b,"expt",new Value.Int(n),new Value.Int(exponent)).get(0).toString());
        }
        Random r=new Random(58442);
        for(int i=0;i<150;i++) {
            BigInteger n=new BigInteger(512,r);List<Value> values=invoke(b,"exact-integer-sqrt",new Value.Int(n));
            assertEquals(2,values.size());BigInteger s=((Value.Int)values.get(0)).value,t=((Value.Int)values.get(1)).value;
            assertTrue(s.signum()>=0&&t.signum()>=0);assertEquals(n,s.multiply(s).add(t));
            assertTrue(n.compareTo(s.add(BigInteger.ONE).pow(2))<0);
        }
        assertEquals("(0 1 1.0 0 0.0 0+1i)",evaluate("(list (sqrt 0) (expt 0 0) (expt 0.0 0.0) "
            +"(expt 0 2+i) (expt 0.0 2+i) (sqrt -1))"));
    }
    @Test void elementaryFunctionsAndComplexGeometryKeepPrincipalBranchesAndOptionalShapes() {
        assertEquals("(#t #t #t #t #t #t #t #t #t #t #t #t #t)",evaluate("(list "
            +"(= (exp 0) 1) (= (log 1) 0) (= (sin 0) 0) (= (cos 0) 1) (= (tan 0) 0) "
            +"(= (asin 0) 0) (= (acos 1) 0) (= (atan 0) 0) (= (log 8 2) 3) "
            +"(< 1.57 (atan 1 0) 1.58) (< 3.14 (imag-part (log -1)) 3.15) "
            +"(< (imag-part (log -1.0-0.0i)) -3.14) (< (magnitude (- (expt -1 1/2) +i)) 1e-12))"));
        assertEquals("(3 4 5 25 #t #t #t #t)",evaluate("(list (real-part 3+4i) (imag-part 3+4i) "
            +"(magnitude 3+4i) (magnitude (make-rectangular 7 24)) "
            +"(< (magnitude (- (make-polar 2 0) 2)) 1e-12) "
            +"(infinite? (magnitude (make-rectangular +inf.0 +nan.0))) "
            +"(finite? (expt 10 1000)) (nan? (sin +inf.0)))"));
    }
}
