package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BitwiseContractTest {
    private static final Source.Span HERE=new Source.Span("bitwise-contract.ss",0,0,1,1);
    private final Map<String,Value.Procedure> bindings=new HashMap<>();
    BitwiseContractTest() { NumericLibrary.install(bindings); }
    private Value call(String name,BigInteger... operands) {
        List<Value> args=new ArrayList<>();
        for(BigInteger operand:operands)args.add(new Value.Int(operand));
        return ((Primitives.Native)bindings.get(name)).call(args,HERE);
    }
    private BigInteger integer(String name,BigInteger... args) { return ((Value.Int)call(name,args)).value; }
    private String eval(String program) {
        try(Engine engine=new Engine()) {
            return engine.evaluate("bitwise-contract.ss","(import (rnrs) (rnrs eval)) "+program).value.toString();
        }
    }
    private static boolean bit(BigInteger number,int position) {
        boolean negative=number.signum()<0;
        String magnitude=(negative ? number.negate().subtract(BigInteger.ONE) : number).toString(2);
        int index=magnitude.length()-position-1;
        boolean value=index>=0&&magnitude.charAt(index)=='1';
        return negative!=value;
    }
    private static BigInteger truthModel(BigInteger a,BigInteger b,BigInteger c,String operation) {
        StringBuilder text=new StringBuilder();
        for(int i=511;i>=0;i--) {
            boolean x=bit(a,i),y=bit(b,i),z=bit(c,i);
            boolean result=operation.equals("not") ? !x : operation.equals("and") ? x&&y
                : operation.equals("ior") ? x||y : operation.equals("xor") ? x!=y : x ? y : z;
            text.append(result?'1':'0');
        }
        BigInteger result=new BigInteger(text.toString(),2);
        return text.charAt(0)=='1' ? result.subtract(BigInteger.ONE.shiftLeft(512)) : result;
    }
    @Test void arbitraryPrecisionLogicAgreesWithIndependentBooleanTruthTables() {
        Random random=new Random(641183);
        for(int i=0;i<160;i++) {
            BigInteger a=new BigInteger(257,random),b=new BigInteger(257,random),c=new BigInteger(257,random);
            if(i%2==0)a=a.negate();if(i%3==0)b=b.negate();if(i%5==0)c=c.negate();
            for(String op:List.of("not","and","ior","xor","if"))
                assertEquals(truthModel(a,b,c,op),op.equals("not") ? integer("bitwise-not",a)
                    : op.equals("if") ? integer("bitwise-if",a,b,c) : integer("bitwise-"+op,a,b));
        }
        assertEquals(BigInteger.valueOf(-1),integer("bitwise-and"));
        assertEquals(BigInteger.ZERO,integer("bitwise-ior"));assertEquals(BigInteger.ZERO,integer("bitwise-xor"));
        assertEquals("(-7 -7 -7)",eval("(list (bitwise-and -7) (bitwise-ior -7) (bitwise-xor -7))"));
    }
    @Test void populationAndLengthMatchTextualTwosComplementModel() {
        Random random=new Random(149251);
        for(int i=0;i<400;i++) {
            BigInteger n=i==0 ? BigInteger.ZERO : new BigInteger(i%257+1,random);
            if(i%2==0)n=n.negate();
            String text=(n.signum()<0 ? n.negate().subtract(BigInteger.ONE) : n).toString(2);
            long count=text.chars().filter(c->c=='1').count();
            assertEquals(BigInteger.valueOf(n.signum()<0 ? -1-count : count),integer("bitwise-bit-count",n));
            assertEquals(BigInteger.valueOf(text.equals("0") ? 0 : text.length()),integer("bitwise-length",n));
            int first=-1;
            if(n.signum()!=0) { first=0;while(!bit(n,first))first++; }
            assertEquals(BigInteger.valueOf(first),integer("bitwise-first-bit-set",n));
        }
    }
    private static long fieldModel(long n,int start,int end) {
        long result=0;
        for(int i=start;i<end;i++)if((n&(1L<<i))!=0)result|=1L<<(i-start);
        return result;
    }
    private static long copyModel(long n,int start,int end,long from) {
        for(int i=start;i<end;i++) {
            if((from&(1L<<(i-start)))==0)n&=~(1L<<i);else n|=1L<<i;
        }
        return n;
    }
    @Test void fieldsCopiesRotationsAndReversalsMatchIndependentBitArrays() {
        Random random=new Random(798431);
        for(int i=0;i<700;i++) {
            long n=random.nextInt(131072)-65536,from=random.nextInt(131072)-65536;
            int start=random.nextInt(20),end=start+random.nextInt(25-start),width=end-start;
            int count=random.nextInt(200000);
            BigInteger a=BigInteger.valueOf(n),s=BigInteger.valueOf(start),e=BigInteger.valueOf(end);
            long field=fieldModel(n,start,end),rotate=0,reverse=0;
            for(int position=0;position<width;position++)if((field&(1L<<position))!=0) {
                rotate|=1L<<((position+count%width)%width);
                reverse|=1L<<(width-position-1);
            }
            assertEquals(BigInteger.valueOf(field),integer("bitwise-bit-field",a,s,e));
            assertEquals(BigInteger.valueOf(copyModel(n,start,end,from)),integer("bitwise-copy-bit-field",a,s,e,BigInteger.valueOf(from)));
            assertEquals(BigInteger.valueOf(copyModel(n,start,end,rotate)),integer("bitwise-rotate-bit-field",a,s,e,BigInteger.valueOf(count)));
            assertEquals(BigInteger.valueOf(copyModel(n,start,end,reverse)),integer("bitwise-reverse-bit-field",a,s,e));
            assertEquals(Value.bool((n&(1L<<start))!=0),call("bitwise-bit-set?",a,s));
            for(int bit=0;bit<2;bit++) {
                long copied=bit==0 ? n&~(1L<<start) : n|1L<<start;
                assertEquals(BigInteger.valueOf(copied),integer("bitwise-copy-bit",a,s,BigInteger.valueOf(bit)));
            }
        }
    }
    @Test void hugeNonnegativeIndexesQueryTheInfiniteSignExtension() {
        for(BigInteger index:List.of(BigInteger.valueOf(65537),BigInteger.ONE.shiftLeft(100),BigInteger.ONE.shiftLeft(4096)))
            for(int n:List.of(0,1,42,-1,-42))
                assertSame(Value.bool(n<0),call("bitwise-bit-set?",BigInteger.valueOf(n),index));
    }
    @Test void hugeNoOpUpdatesAndEmptyFieldsNeverAllocateTheirIndex() {
        assertEquals("(42 -42 42 42 -42 42)",eval("(let ((huge (expt 2 4096))) (list "
            +"(bitwise-copy-bit 42 huge 0) (bitwise-copy-bit -42 huge 1) "
            +"(bitwise-reverse-bit-field 42 huge huge) (bitwise-copy-bit-field 42 huge huge -1) "
            +"(bitwise-copy-bit-field -42 huge (+ huge 100) -1) (bitwise-rotate-bit-field 42 huge huge huge)))"));
    }
    @Test void rotationCountsAreReducedAsExactIntegersBeforeResourceChecks() {
        assertEquals("(1 2 128 1 -1 0)",eval("(let ((huge (expt 2 4096))) (list "
            +"(bitwise-rotate-bit-field 1 0 8 huge) (bitwise-rotate-bit-field 1 0 8 (+ huge 1)) "
            +"(bitwise-rotate-bit-field 1 0 8 (- huge 1)) (bitwise-rotate-bit-field 1 0 huge huge) "
            +"(bitwise-rotate-bit-field -1 0 huge 42) (bitwise-rotate-bit-field 0 0 huge huge)))"));
    }
    @Test void fieldSlicesBeyondStoredBitsRetainFiniteAndSignExtendedResults() {
        assertEquals("(0 1 7 42 3 -3 42 -42)",eval("(let ((huge (expt 2 100))) (list "
            +"(bitwise-bit-field 42 huge (+ huge 1)) (bitwise-bit-field -42 huge (+ huge 1)) "
            +"(bitwise-bit-field -42 huge (+ huge 3)) (bitwise-bit-field 42 0 huge) "
            +"(bitwise-copy-bit-field 42 0 huge 3) (bitwise-copy-bit-field -42 0 huge -3) "
            +"(bitwise-copy-bit-field 42 huge (+ huge 1) 2) (bitwise-copy-bit-field -42 huge (+ huge 1) 3)))"));
    }
    @Test void allShiftDirectionsSupportHugeCountsForConstantResults() {
        assertEquals("(0 0 -1 0 -1)",eval("(let ((huge (expt 2 4096))) (list "
            +"(bitwise-arithmetic-shift-left 0 huge) (bitwise-arithmetic-shift 0 huge) "
            +"(bitwise-arithmetic-shift -42 (- huge)) (bitwise-arithmetic-shift-right 42 huge) "
            +"(bitwise-arithmetic-shift-right -42 huge)))"));
        for(long n:List.of(-65536L,-1L,0L,1L,65535L))for(int shift=-20;shift<=20;shift++) {
            long expected=shift<0 ? n>>-shift : n<<shift;
            assertEquals(BigInteger.valueOf(expected),integer("bitwise-arithmetic-shift",BigInteger.valueOf(n),BigInteger.valueOf(shift)));
        }
    }
    @Test void actualGrowingResultsRaiseCatchableImplementationRestrictions() {
        for(String form:List.of("(bitwise-copy-bit 0 huge 1)","(bitwise-copy-bit -1 huge 0)",
                "(bitwise-bit-field -1 0 huge)","(bitwise-copy-bit-field 0 0 huge -1)",
                "(bitwise-reverse-bit-field 1 0 huge)","(bitwise-rotate-bit-field 1 0 huge (- huge 1))",
                "(bitwise-arithmetic-shift-left 1 huge)"))
            assertEquals("restriction",eval("(define huge (expt 2 100)) "
                +"(guard (c ((implementation-restriction-violation? c) 'restriction) (else 'wrong)) "+form+")"),form);
    }
    @Test void widePermutationsAreLimitedByTheSignificantResult() {
        BigInteger width = BigInteger.ONE.shiftLeft(100);
        for (long number : new long[]{1, 3, 8, 29}) {
            BigInteger positive = BigInteger.valueOf(number);
            for (BigInteger n : List.of(positive, positive.not())) {
                BigInteger expected = n.signum() < 0 ? positive.shiftLeft(2).not() : positive.shiftLeft(2);
                BigInteger rotated = integer("bitwise-rotate-bit-field", n, BigInteger.ZERO, width, BigInteger.TWO);
                assertEquals(expected, rotated);
                assertEquals(n, integer("bitwise-rotate-bit-field", rotated, BigInteger.ZERO, width,
                                        width.subtract(BigInteger.TWO)));
            }
        }
        BigInteger upper = BigInteger.ONE.shiftLeft(65535);
        BigInteger end = BigInteger.valueOf(65537);
        assertEquals(upper, integer("bitwise-reverse-bit-field", BigInteger.TWO, BigInteger.ZERO, end));
        assertEquals(upper.not(), integer("bitwise-reverse-bit-field", BigInteger.TWO.not(), BigInteger.ZERO, end));
        assertEquals(BigInteger.TWO, integer("bitwise-reverse-bit-field", upper, BigInteger.ZERO, end));
        assertEquals("restriction", eval("(guard (c ((implementation-restriction-violation? c) 'restriction)) "
            + "(bitwise-reverse-bit-field 3 0 (expt 2 64)))"));
    }
    private static final Map<String,int[]> ARITIES=Map.ofEntries(
        Map.entry("bitwise-not",new int[]{1,1}),Map.entry("bitwise-and",new int[]{0,99}),
        Map.entry("bitwise-ior",new int[]{0,99}),Map.entry("bitwise-xor",new int[]{0,99}),
        Map.entry("bitwise-if",new int[]{3,3}),Map.entry("bitwise-bit-count",new int[]{1,1}),
        Map.entry("bitwise-length",new int[]{1,1}),Map.entry("bitwise-first-bit-set",new int[]{1,1}),
        Map.entry("bitwise-bit-set?",new int[]{2,2}),Map.entry("bitwise-copy-bit",new int[]{3,3}),
        Map.entry("bitwise-bit-field",new int[]{3,3}),Map.entry("bitwise-copy-bit-field",new int[]{4,4}),
        Map.entry("bitwise-arithmetic-shift",new int[]{2,2}),Map.entry("bitwise-arithmetic-shift-left",new int[]{2,2}),
        Map.entry("bitwise-arithmetic-shift-right",new int[]{2,2}),Map.entry("bitwise-rotate-bit-field",new int[]{4,4}),
        Map.entry("bitwise-reverse-bit-field",new int[]{3,3}));
    private void assertion(String form) {
        assertEquals("#t",eval("(guard (c ((assertion-violation? c) #t)) "+form+" #f)"),form);
    }
    @Test void allSeventeenProceduresEnforceArityAndExactIntegerDomains() {
        assertEquals(17,bindings.keySet().stream().filter(name->name.startsWith("bitwise-")).count());
        for(Map.Entry<String,int[]> entry:ARITIES.entrySet()) {
            String name=entry.getKey();int min=entry.getValue()[0],max=entry.getValue()[1];
            if(min>0)assertion("("+name+" "+String.join(" ",java.util.Collections.nCopies(min-1,"0"))+")");
            if(max!=99)assertion("("+name+" "+String.join(" ",java.util.Collections.nCopies(max+1,"0"))+")");
            int count=Math.max(min,3);
            if(max!=99)count=min;
            for(int position=0;position<count;position++)for(String invalid:List.of("#f","1.0","1/2","1+1i")) {
                List<String> args=new ArrayList<>(java.util.Collections.nCopies(count,"0"));args.set(position,invalid);
                assertion("("+name+" "+String.join(" ",args)+")");
            }
        }
    }
    @Test void malformedRangesBitsAndCountsRemainAssertionViolations() {
        for(String form:List.of("(bitwise-bit-set? 1 -1)","(bitwise-copy-bit 1 -1 0)","(bitwise-copy-bit 1 0 2)",
                "(bitwise-bit-field 1 -1 0)","(bitwise-bit-field 1 1 0)","(bitwise-copy-bit-field 1 0 -1 0)",
                "(bitwise-reverse-bit-field 1 2 1)","(bitwise-rotate-bit-field 1 0 1 -1)",
                "(bitwise-arithmetic-shift-left 1 -1)","(bitwise-arithmetic-shift-right 1 -1)"))assertion(form);
    }
    @Test void zeroWidthCallsStillValidateEveryOperand() {
        for(String form:List.of("(bitwise-bit-field #f 0 0)","(bitwise-copy-bit-field 42 0 0 #f)",
                "(bitwise-rotate-bit-field #f 0 0 0)","(bitwise-rotate-bit-field 42 0 0 -1)",
                "(bitwise-rotate-bit-field 42 0 0 1.0)","(bitwise-reverse-bit-field #f 0 0)"))assertion(form);
    }
}
