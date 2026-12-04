package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SpecializedNumericContractTest {
    private static final Source.Span HERE=new Source.Span("specialized-numeric.ss",0,0,1,1);
    private final Map<String,Value.Procedure> fx=new HashMap<>(),fl=new HashMap<>();
    SpecializedNumericContractTest() { Fixnums.install(fx);Flonums.install(fl); }
    private static Value.Int integer(long n) { return new Value.Int(n); }
    private static Value.Real real(double n) { return new Value.Real(n); }
    private static List<Value> invoke(Map<String,Value.Procedure> bindings,String name,Value... args) {
        Value.Procedure procedure=bindings.get(name);assertNotNull(procedure,name);
        return procedure instanceof Primitives.Native ? List.of(((Primitives.Native)procedure).call(Arrays.asList(args),HERE))
            : ((Primitives.Multiple)procedure).call(Arrays.asList(args),HERE);
    }
    private BigInteger fx(String name,long... args) {
        return ((Value.Int)invoke(fx,name,Arrays.stream(args).mapToObj(SpecializedNumericContractTest::integer).toArray(Value[]::new)).get(0)).value;
    }
    private double fl(String name,double... args) {
        return ((Value.Real)invoke(fl,name,Arrays.stream(args).mapToObj(SpecializedNumericContractTest::real).toArray(Value[]::new)).get(0)).value;
    }
    private static String evaluate(String text) {
        try(Engine engine=new Engine()) { return engine.evaluate("specialized-numeric.ss","(import (rnrs)) "+text).value.toString(); }
    }
    private static void ieee(double expected,double actual) {
        if(Double.isNaN(expected))assertTrue(Double.isNaN(actual));
        else assertEquals(Double.doubleToRawLongBits(expected),Double.doubleToRawLongBits(actual));
    }
    private static final class Call {
        final int min,max;final List<String> args;
        Call(int min,int max,String sample) { this.min=min;this.max=max;args=sample.isEmpty()?List.of():List.of(sample.split(" ")); }
    }
    private static void add(Map<String,Call> calls,String prefix,String names,int min,int max,String sample) {
        for(String name:names.split(" "))assertNull(calls.put(prefix+name,new Call(min,max,sample)),name);
    }
    private static Map<String,Call> fixnumCalls() {
        Map<String,Call> b=new LinkedHashMap<>();
        add(b,"","fixnum?",1,1,"0");add(b,"","fixnum-width least-fixnum greatest-fixnum",0,0,"");
        add(b,"fx","=? <? >? <=? >=?",2,Integer.MAX_VALUE,"1 2 3");
        add(b,"fx","zero? positive? negative? odd? even? not bit-count length first-bit-set",1,1,"-3");
        add(b,"fx","min max",1,Integer.MAX_VALUE,"1 2 3");
        add(b,"fx","+ *",2,2,"3 4");add(b,"fx","-",1,2,"3 4");
        add(b,"fx","div mod div0 mod0 div-and-mod div0-and-mod0",2,2,"13 4");
        add(b,"fx","+/carry -/carry */carry",3,3,"3 4 -12");
        add(b,"fx","and ior xor",0,Integer.MAX_VALUE,"1 2 3");add(b,"fx","if",3,3,"42 77 -1");
        add(b,"fx","bit-set?",2,2,"42 1");add(b,"fx","copy-bit",3,3,"42 1 0");
        add(b,"fx","bit-field reverse-bit-field",3,3,"42 1 5");
        add(b,"fx","copy-bit-field rotate-bit-field",4,4,"42 1 5 1");
        add(b,"fx","arithmetic-shift arithmetic-shift-left arithmetic-shift-right",2,2,"3 4");return b;
    }
    private static Map<String,Call> flonumCalls() {
        Map<String,Call> b=new LinkedHashMap<>();
        add(b,"","flonum? real->flonum",1,1,"0.75");add(b,"","fixnum->flonum",1,1,"3");
        add(b,"fl","=? <? >? <=? >=?",2,Integer.MAX_VALUE,"1.0 2.0 3.0");
        add(b,"fl","integer? zero? positive? negative? odd? even? finite? infinite? nan?",1,1,"-3.0");
        add(b,"fl","min max",1,Integer.MAX_VALUE,"1.0 2.0 3.0");
        add(b,"fl","+ *",0,Integer.MAX_VALUE,"1.0 2.0 3.0");
        add(b,"fl","- /",1,Integer.MAX_VALUE,"1.0 2.0 3.0");
        add(b,"fl","div mod div0 mod0 div-and-mod div0-and-mod0",2,2,"13.0 4.0");
        add(b,"fl","numerator denominator abs floor ceiling truncate round exp sin cos tan asin acos sqrt",1,1,"0.75");
        add(b,"fl","log atan",1,2,"0.75 2.0");add(b,"fl","expt",2,2,"2.0 3.0");return b;
    }
    private static void domains(Map<String,Call> specs,Map<String,Value.Procedure> installed,boolean flonum) {
        assertEquals(installed.keySet(),specs.keySet(),"Independent call-shape inventory must be exhaustive");
        for(Map.Entry<String,Call> row:specs.entrySet()) {
            String name=row.getKey();Call call=row.getValue();
            assertTrue(evaluate("(call-with-values (lambda () ("+name+" "+String.join(" ",call.args)+")) "
                +"(lambda values #t))").equals("#t"),name);
            if(call.min>0)rejected("("+name+" "+String.join(" ",java.util.Collections.nCopies(call.min-1,flonum?"1.0":"1"))+")");
            if(call.max<Integer.MAX_VALUE)rejected("("+name+" "+String.join(" ",java.util.Collections.nCopies(call.max+1,flonum?"1.0":"1"))+")");
            if(name.equals("fixnum?")||name.equals("flonum?")||call.max==0)continue;
            List<String> bad=name.equals("real->flonum")?List.of("#f","1+1i","'symbol")
                :name.equals("fixnum->flonum")||!flonum?List.of("#f","1.0","1/2","1+1i","(expt 2 100)","(- (expt 2 100))")
                :List.of("#f","1","1/2","1+1i");
            for(int i=0;i<call.args.size();i++)for(String invalid:bad) {
                List<String> args=new ArrayList<>(call.args);args.set(i,invalid);
                rejected("("+name+" "+String.join(" ",args)+")");
            }
        }
    }
    private static void rejected(String form) {
        assertEquals("#t",evaluate("(guard (c ((assertion-violation? c) #t) (else #f)) "+form+" #f)"),form);
    }
    @Test void fixnumMetadataPredicatesAndComparisonsCoverTheEntireClosedRange() {
        assertEquals("(61 -1152921504606846976 1152921504606846975 #t #t #f #f #f #f)",evaluate("(list (fixnum-width) "
            +"(least-fixnum) (greatest-fixnum) (fixnum? (least-fixnum)) (fixnum? (greatest-fixnum)) "
            +"(fixnum? (- (least-fixnum) 1)) (fixnum? (+ (greatest-fixnum) 1)) (fixnum? 1.0) (fixnum? #f))"));
        for(long n:new long[]{-(1L<<60),-3,-1,0,1,2,(1L<<60)-1}) {
            Value[] a={integer(n)};
            for(String op:List.of("zero?","positive?","negative?","odd?","even?"))
                assertSame(Value.bool(op.equals("zero?")?n==0:op.equals("positive?")?n>0:op.equals("negative?")?n<0:op.equals("odd?")?n%2!=0:n%2==0),invoke(fx,"fx"+op,a).get(0));
            assertEquals(BigInteger.valueOf(n),fx("fxmin",n));assertEquals(BigInteger.valueOf(n),fx("fxmax",n));
        }
        assertEquals("(#t #t #t #t #t #f #f -3 8)",evaluate("(list (fx=? 2 2 2) (fx<? -3 0 8) (fx>? 8 0 -3) "
            +"(fx<=? 0 0 8) (fx>=? 8 0 0) (fx<? 8 0 -3) (fx=? 2 2 3) (fxmin 8 0 -3) (fxmax 8 0 -3))"));
    }
    @Test void fixnumArithmeticAndAllCarryVariantsMatchIndependentModularReconstruction() {
        Random random=new Random(943813);BigInteger modulus=BigInteger.ONE.shiftLeft(61),half=modulus.shiftRight(1);
        for(int i=0;i<600;i++) {
            long x=random.nextLong()>>3,y=random.nextLong()>>3,z=random.nextLong()>>3;
            BigInteger a=BigInteger.valueOf(x),b=BigInteger.valueOf(y),c=BigInteger.valueOf(z);
            for(String op:List.of("+","-","*")) {
                BigInteger simple=op.equals("+")?a.add(b):op.equals("-")?a.subtract(b):a.multiply(b);
                if(simple.compareTo(half.negate())>=0&&simple.compareTo(half)<0)assertEquals(simple,fx("fx"+op,x,y));
                else assertEquals("unsupported",assertThrows(Source.Error.class,()->fx("fx"+op,x,y)).code);
                BigInteger total=op.equals("+")?simple.add(c):op.equals("-")?simple.subtract(c):simple.add(c);
                BigInteger high=total.add(half).divideAndRemainder(modulus)[0];
                if(total.add(half).signum()<0&&!total.add(half).mod(modulus).equals(BigInteger.ZERO))high=high.subtract(BigInteger.ONE);
                BigInteger low=total.subtract(high.multiply(modulus));
                List<Value> actual=invoke(fx,"fx"+op+"/carry",integer(x),integer(y),integer(z));
                assertEquals(List.of(low.toString(),high.toString()),List.of(actual.get(0).toString(),actual.get(1).toString()));
            }
        }
        assertEquals("(4 -4)",evaluate("(list (fx- -4) (fx- 4))"));
    }
    @Test void fixnumDivisionAndBalancedTiesMatchIndependentEuclideanRemainders() {
        for(long x=-40;x<=40;x++)for(long y=-12;y<=12;y++)if(y!=0)for(boolean balanced:List.of(false,true)) {
            long remainder=Math.floorMod(x,Math.abs(y));
            if(balanced&&2*remainder>=Math.abs(y))remainder-=Math.abs(y);
            long quotient=(x-remainder)/y;
            String suffix=balanced?"0":"";
            assertEquals(BigInteger.valueOf(quotient),fx("fxdiv"+suffix,x,y));assertEquals(BigInteger.valueOf(remainder),fx("fxmod"+suffix,x,y));
            List<Value> pair=invoke(fx,balanced?"fxdiv0-and-mod0":"fxdiv-and-mod",integer(x),integer(y));
            assertEquals(List.of(Long.toString(quotient),Long.toString(remainder)),List.of(pair.get(0).toString(),pair.get(1).toString()));
        }
    }
    @Test void fixnumLogicFieldsAndShiftsKeepSignBitAndOutsideBits() {
        Random random=new Random(163511);
        for(int i=0;i<500;i++) {
            long n=random.nextLong()>>3,m=random.nextLong()>>3,z=random.nextLong()>>3;
            assertEquals(BigInteger.valueOf(~n),fx("fxnot",n));
            assertEquals(BigInteger.valueOf(n&m),fx("fxand",n,m));
            assertEquals(BigInteger.valueOf(n|m),fx("fxior",n,m));
            assertEquals(BigInteger.valueOf(n^m),fx("fxxor",n,m));
            assertEquals(BigInteger.valueOf((n&m)|(~n&z)),fx("fxif",n,m,z));
            assertEquals(BigInteger.valueOf(n<0?Long.bitCount(n)-65:Long.bitCount(n)),fx("fxbit-count",n));
            assertEquals(BigInteger.valueOf(64-Long.numberOfLeadingZeros(n<0?~n:n)),fx("fxlength",n));
            assertEquals(BigInteger.valueOf(n==0?-1:Long.numberOfTrailingZeros(n)),fx("fxfirst-bit-set",n));
        }
        assertEquals("(-1 0 0 -43 68 111 -101 -35 -4 6 3)",evaluate("(list (fxand) (fxior) (fxxor) "
            +"(fxnot 42) (fxand -42 77 255) (fxior 42 77) (fxxor -42 77) (fxif 42 77 -1) "
            +"(fxbit-count -42) (fxlength -42) (fxfirst-bit-set -40))"));
        assertEquals("(#t #f #t #f 11 -58 52 52 0 -42 -42)",evaluate("(list "
            +"(fxbit-set? -42 60) (fxbit-set? 42 60) (fxbit-set? -1 (greatest-fixnum)) (fxbit-set? 1 61) "
            +"(fxbit-field -42 1 6) (fxcopy-bit-field -42 1 5 3) (fxrotate-bit-field 42 1 5 1) "
            +"(fxreverse-bit-field 42 1 5) (fxbit-field -42 5 5) (fxcopy-bit-field -42 5 5 0) (fxreverse-bit-field -42 5 5))"));
        for(long n=-127;n<128;n++)for(int count=0;count<12;count++) {
            assertEquals(BigInteger.valueOf(n<<count),fx("fxarithmetic-shift-left",n,count));
            assertEquals(BigInteger.valueOf(n>>count),fx("fxarithmetic-shift-right",n,count));
            assertEquals(BigInteger.valueOf(n>>count),fx("fxarithmetic-shift",n,-count));
        }
    }
    @Test void everyFixnumCallShapeChecksArityAndEveryOperand() { domains(fixnumCalls(),fx,false); }
    @Test void fixnumDomainErrorsAndUnrepresentableResultsRemainDifferentConditions() {
        assertEquals("(1 -42)",evaluate("(list (fxrotate-bit-field 1 3 3 0) (fxrotate-bit-field -42 2 7 5))"));
        for(String form:List.of("(fxcopy-bit 1 0 2)","(fxbit-set? 0 -1)","(fxcopy-bit -1 60 1)",
                "(fxbit-field 1 0 61)","(fxcopy-bit-field 1 2 1 0)","(fxreverse-bit-field 1 3 2)",
                "(fxrotate-bit-field 1 0 0 1)","(fxrotate-bit-field 1 0 4 5)","(fxarithmetic-shift 1 -61)",
                "(fxarithmetic-shift-left 1 -1)","(fxarithmetic-shift-right 1 61)","(fxdiv 1 0)","(fxmod0 1 0)"))rejected(form);
        for(String form:List.of("(fx+ (greatest-fixnum) 1)","(fx- (least-fixnum))","(fx* (least-fixnum) -1)",
                "(fxdiv (least-fixnum) -1)","(fxdiv0-and-mod0 (least-fixnum) -1)","(fxarithmetic-shift-left 1 60)"))
            assertEquals("#t",evaluate("(guard (c ((implementation-restriction-violation? c) (not (assertion-violation? c))) (else #f)) "+form+" #f)"));
    }
    @Test void flonumPredicatesComparisonsAndMinMaxHandleAllIeeeClasses() {
        assertEquals("(#f #t #f #t #f #f #f #f #t #t #t #f #t #t)",evaluate("(list "
            +"(flonum? 1) (flonum? 1.0) (flonum? #f) (fl=? 0.0 -0.0) (fl<? 0.0 -0.0) "
            +"(fl=? +nan.0 +nan.0) (fl>=? +nan.0 1.0) (flpositive? +nan.0) (flinteger? -0.0) "
            +"(flzero? -0.0) (flodd? -3.0) (flnegative? -0.0) (fleven? 1e20) (flinfinite? +inf.0))"));
        assertEquals("(#t #t #t #t #f #t #f #f)",evaluate("(list (fl<? -1.0 0.0 1.0) (fl>? 1.0 0.0 -1.0) "
            +"(fl<=? 0.0 0.0 1.0) (fl>=? 1.0 0.0 0.0) (flinteger? +inf.0) (flfinite? 1.0) "
            +"(flfinite? +nan.0) (flnan? +inf.0))"));
        ieee(-0.0,fl("flmin",0.0,-0.0));ieee(0.0,fl("flmax",0.0,-0.0));
        ieee(Double.NaN,fl("flmin",1.0,Double.NaN));ieee(Double.NaN,fl("flmax",Double.NaN,1.0));
        ieee(0.75,fl("flmin",0.75));ieee(0.75,fl("flmax",0.75));
    }
    @Test void flonumArithmeticPreservesSpecialValuesAndRoundingBoundaryIdentities() {
        ieee(0.0,fl("fl+"));ieee(1.0,fl("fl*"));ieee(-0.0,fl("fl+",-0.0));
        ieee(-0.0,fl("fl*",-0.0));ieee(0.0,fl("fl-",-0.0));ieee(Double.NEGATIVE_INFINITY,fl("fl/",-0.0));
        ieee(Double.NaN,fl("fl+",Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY));
        ieee(Double.NaN,fl("fl*",0.0,Double.POSITIVE_INFINITY));ieee(Double.NaN,fl("fl/",0.0,0.0));
        ieee(Double.POSITIVE_INFINITY,fl("fl/",1.0,0.0));ieee(Double.NEGATIVE_INFINITY,fl("fl/",-1.0,0.0));
        ieee(Double.MIN_VALUE,fl("fl*",Double.MIN_NORMAL,Math.scalb(1.0,-52)));
        ieee(0.0,fl("fl/",Double.MIN_VALUE,2.0));ieee(-0.0,fl("fl/",-Double.MIN_VALUE,2.0));
        ieee(9007199254740992.0,fl("fl+",9007199254740992.0,1.0));
        ieee(9007199254740996.0,fl("fl+",9007199254740994.0,1.0));
        ieee(2.0,fl("fl/",12.0,3.0,2.0));ieee(-4.0,fl("fl-",1.0,2.0,3.0));
    }
    @Test void flonumDivisionMatchesIndependentSmallIntegerEquationsAndReturnsTwoValues() {
        for(int x=-24;x<=24;x++)for(int y=-8;y<=8;y++)if(y!=0)for(boolean balanced:List.of(false,true)) {
            int remainder=Math.floorMod(x,Math.abs(y));if(balanced&&2*remainder>=Math.abs(y))remainder-=Math.abs(y);
            int quotient=(x-remainder)/y;String suffix=balanced?"0":"";
            assertEquals((double)quotient,fl("fldiv"+suffix,x,y));assertEquals((double)remainder,fl("flmod"+suffix,x,y));
            List<Value> pair=invoke(fl,balanced?"fldiv0-and-mod0":"fldiv-and-mod",real(x),real(y));
            assertEquals(2,pair.size());assertEquals((double)quotient,((Value.Real)pair.get(0)).value);assertEquals((double)remainder,((Value.Real)pair.get(1)).value);
        }
        for(String name:List.of("fldiv","flmod","fldiv0","flmod0"))ieee(Double.NaN,fl(name,1.0,0.0));
    }
    @Test void flonumRationalPartsAndAllRoundingModesKeepSignsAndTies() {
        ieee(3.0,fl("flnumerator",0.75));ieee(4.0,fl("fldenominator",0.75));
        ieee(-0.0,fl("flnumerator",-0.0));ieee(1.0,fl("fldenominator",-0.0));
        ieee(Double.NEGATIVE_INFINITY,fl("flnumerator",Double.NEGATIVE_INFINITY));ieee(1.0,fl("fldenominator",Double.NEGATIVE_INFINITY));
        ieee(Double.NaN,fl("flnumerator",Double.NaN));ieee(Double.NaN,fl("fldenominator",Double.NaN));
        ieee(0.0,fl("flabs",-0.0));ieee(-4.0,fl("flfloor",-3.5));ieee(-3.0,fl("flceiling",-3.5));ieee(-3.0,fl("fltruncate",-3.5));
        for(double[] row:new double[][]{{2.5,2.0},{3.5,4.0},{-2.5,-2.0},{-3.5,-4.0},{-0.25,-0.0}})ieee(row[1],fl("flround",row[0]));
        for(String name:List.of("flfloor","flceiling","fltruncate","flround")) {
            ieee(-0.0,fl(name,-0.0));ieee(Double.POSITIVE_INFINITY,fl(name,Double.POSITIVE_INFINITY));ieee(Double.NaN,fl(name,Double.NaN));
        }
    }
    @Test void flonumElementaryFunctionsCoverExactIdentitiesDomainsAndBothOptionalShapes() {
        for(String name:List.of("flsin","fltan","flasin","flatan","flsqrt"))ieee(-0.0,fl(name,-0.0));
        ieee(1.0,fl("flexp",0.0));ieee(1.0,fl("flcos",0.0));ieee(0.0,fl("flacos",1.0));
        ieee(Double.NEGATIVE_INFINITY,fl("fllog",0.0));ieee(0.0,fl("fllog",1.0));ieee(2.0,fl("fllog",4.0,2.0));
        ieee(8.0,fl("flexpt",2.0,3.0));ieee(0.125,fl("flexpt",2.0,-3.0));
        assertEquals(Math.PI/2,fl("flatan",1.0,0.0),1e-15);assertEquals(Math.PI,fl("flacos",-1.0),1e-15);
        ieee(Double.NaN,fl("flsqrt",-1.0));ieee(Double.NaN,fl("fllog",-1.0));
        ieee(Double.NaN,fl("flasin",2.0));ieee(Double.NaN,fl("flacos",2.0));ieee(Double.NaN,fl("flexpt",-1.0,0.5));
    }
    @Test void everyFlonumCallShapeChecksArityAndEveryOperand() { domains(flonumCalls(),fl,true); }
    @Test void conversionsSupportExactRationalsAndRejectNonRealOrNonFixnumInputs() {
        assertEquals("(0.5 3.0 1.0 -0.0 +inf.0 +nan.0)",evaluate("(list (real->flonum 1/2) (fixnum->flonum 3) "
            +"(real->flonum 1) (real->flonum -0.0) (real->flonum +inf.0) (real->flonum +nan.0))"));
        for(String form:List.of("(flodd? 1.5)","(fleven? +inf.0)","(flodd? +nan.0)",
                "(real->flonum 1+1i)","(fixnum->flonum 3.0)","(fixnum->flonum (expt 2 100))"))rejected(form);
    }
}
