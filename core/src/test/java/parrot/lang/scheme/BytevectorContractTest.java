package parrot.lang.scheme;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BytevectorContractTest {
    private Value value(String body) {
        try (Engine engine = new Engine()) {
            return engine.evaluate("bytevector-contract.ss", "(import (rnrs) (rnrs eval) (rnrs mutable-strings)) " + body).value;
        }
    }
    private String eval(String body) { return value(body).toString(); }
    private byte[] bytes(Value value) {
        Value.Bytes b = assertInstanceOf(Value.Bytes.class, value);
        byte[] result = new byte[b.length()];
        for (int i=0;i<result.length;i++) result[i]=(byte)b.ref(i);
        return result;
    }
    private static byte[] model(BigInteger n, int size, boolean little) {
        byte[] result=new byte[size];
        Arrays.fill(result,n.signum()<0?(byte)-1:(byte)0);
        byte[] encoded=n.toByteArray();
        int count=Math.min(size,encoded.length);
        System.arraycopy(encoded,encoded.length-count,result,size-count,count);
        if(little)for(int i=0;i<size/2;i++){byte x=result[i];result[i]=result[size-1-i];result[size-1-i]=x;}
        return result;
    }
    private void assertions(List<String> expressions) {
        StringBuilder program=new StringBuilder("(list ");
        for(String expression:expressions)program.append("(guard (c ((assertion-violation? c) #t)) ").append(expression).append(" #f) ");
        List<Value> results=Value.properList(value(program.append(')').toString()));
        assertEquals(expressions.size(),results.size());
        for(int i=0;i<results.size();i++)assertSame(Value.TRUE,results.get(i),expressions.get(i));
    }
    @Test void mandatoryEndiannessAcceptsEverySchemeTruthValueAndFalseStillDetectsBom() {
        for(int width:new int[]{16,32}) {
            String data=width==16?"#vu8(254 255 0 65)":"#vu8(0 0 254 255 0 0 0 65)";
            for(String flag:List.of("#t","'mandatory","0","'()","\"\"","(vector)","(lambda () #f)"))
                assertEquals("(65279 65)",eval("(map char->integer (string->list (utf"+width+"->string "+data+" (endianness big) "+flag+")))"),width+flag);
            for(String flag:List.of(""," #f"))
                assertEquals("(65)",eval("(map char->integer (string->list (utf"+width+"->string "+data+" (endianness little)"+flag+")))"));
        }
    }
    @Test void generalOperationsPreserveDisjointnessFreshStorageAndSignedFills() {
        assertEquals("(#t #f #f #f #t #f #t 2 #vu8(128 128) #vu8(255 255))",eval(
            "(let* ((a (make-bytevector 2 -128)) (b (bytevector-copy a))) (bytevector-fill! b -1) "
            +"(list (bytevector? a) (bytevector? (vector 1)) (bytevector? '(1)) (bytevector? \"x\") "
            +"(bytevector=? a (make-bytevector 2 -128)) (eq? a b) (not (bytevector=? a b)) (bytevector-length a) a b))"));
        for(int fill=-128;fill<=255;fill++) {
            Value.Bytes b=assertInstanceOf(Value.Bytes.class,value("(make-bytevector 2 "+fill+")"));
            assertTrue(b.mutable);assertEquals(fill&255,b.ref(0));assertEquals(fill&255,b.ref(1));
        }
        assertEquals("(0 0 #t)",eval("(list (bytevector-length (make-bytevector 0)) (bytevector-length (bytevector-copy #vu8())) (bytevector=? #vu8() #vu8()))"));
    }
    @Test void encodedBytevectorsAllowAccessThroughTheirActualLastByte() {
        assertEquals("(1050000 130 255 255)", eval(
            "(let ((b (string->utf8 (make-string 350000 #\\x20ac)))) "
            + "(let ((first (bytevector-u8-ref b 1048576))) "
            + "(bytevector-u8-set! b 1049999 255) (bytevector-copy! b 1049999 b 1048576 1) "
            + "(list (bytevector-length b) first (bytevector-u8-ref b 1048576) (bytevector-u8-ref b 1049999))))"));
    }
    @Test void emptyIntegerListsAcceptEveryPositiveWidthWithoutAllocatingAField() {
        for (String width : List.of("8193", "1048576", "(expt 2 64)")) {
            assertEquals("(0 ())", eval("(let ((w " + width + ") (bo (endianness big))) "
                + "(list (bytevector-length (uint-list->bytevector '() bo w)) "
                + "(bytevector->sint-list #vu8() bo w)))"));
        }
        assertions(List.of("(uint-list->bytevector '() (endianness big) -1)",
            "(uint-list->bytevector '() (endianness big) 0)",
            "(bytevector-uint-ref (make-bytevector 8193) 1 (endianness little) 8193)",
            "(bytevector->sint-list #vu8(0) (endianness little) (expt 2 64))"));
    }
    @Test void wideFieldsUseTheSignificantIntegerBitsForTheRepresentationLimit() {
        for (String order : List.of("big", "little")) {
            String setup = "(define bo (endianness " + order + ")) "
                + "(define b (make-bytevector 8193 0)) "
                + "(define top " + (order.equals("big") ? 0 : 8192) + ") ";
            assertEquals("(65536 #t #t limit limit)", eval(setup
                + "(define (limited thunk) (guard (c ((implementation-restriction-violation? c) 'limit)) (thunk))) "
                + "(bytevector-fill! b 255) (bytevector-u8-set! b top 0) "
                + "(let ((maximum (bytevector-uint-ref b 0 bo 8193))) "
                + "(bytevector-fill! b 0) (bytevector-u8-set! b top 255) "
                + "(let ((minimum (bytevector-sint-ref b 0 bo 8193))) "
                + "(bytevector-sint-set! b 0 minimum bo 8193) "
                + "(list (bitwise-length maximum) (= minimum (bitwise-not maximum)) "
                + "(= minimum (bytevector-sint-ref b 0 bo 8193)) "
                + "(limited (lambda () (bytevector-uint-ref b 0 bo 8193))) "
                + "(begin (bytevector-u8-set! b top 254) (limited (lambda () (bytevector-sint-ref b 0 bo 8193)))))))"));
        }
    }
    @Test void wideFieldWriteLeavesDestinationIntactWhenWorkBudgetRunsOut() {
        Source.Span span = new Source.Span("wide-field.ss", 0, 0, 1, 1);
        byte[] initial = new byte[8195];
        Arrays.fill(initial, (byte) 77);
        for (boolean little : List.of(false, true)) {
            Value.Bytes dest = new Value.Bytes(initial, true);
            ResourceBudget budget = new ResourceBudget(new ResourceLimits(1024, 0, 0, 8192), span);
            try (ResourceBudget.Scope scope = ResourceBudget.enter(budget, () -> span)) {
                Source.Error error = assertThrows(Source.Error.class,
                    () -> dest.setIntegerField(1, 8193, little, BigInteger.valueOf(-257).toByteArray()));
                assertEquals("resource", error.code);
            }
            assertArrayEquals(initial, bytes(dest));
        }
    }
    @Test void integerFieldsMatchIndependentTwosComplementArraysAcrossSizesSignsAndOffsets() {
        StringBuilder program=new StringBuilder("(list ");
        List<byte[]> expectedBytes=new ArrayList<>();List<BigInteger> expectedNumbers=new ArrayList<>();
        for(int size:new int[]{1,2,3,4,8,16,32})for(boolean signed:new boolean[]{false,true})for(boolean little:new boolean[]{false,true}) {
            int bits=size*8;
            BigInteger lower=signed?BigInteger.ONE.shiftLeft(bits-1).negate():BigInteger.ZERO;
            BigInteger upper=BigInteger.ONE.shiftLeft(signed?bits-1:bits).subtract(BigInteger.ONE);
            List<BigInteger> numbers=List.of(lower,upper,BigInteger.ZERO,BigInteger.ONE,upper.shiftRight(1),signed?BigInteger.ONE.negate():BigInteger.valueOf(255));
            for(BigInteger number:numbers)for(int offset:new int[]{0,1,5}) {
                String stem="bytevector-"+(signed?"s":"u")+(size==1||size==2||size==4||size==8?Integer.toString(bits):"int");
                String order=" (endianness "+(little?"little":"big")+")";
                String suffix=size==1?"":order+(size==3||size==16||size==32?" "+size:"");
                program.append("(let ((b (make-bytevector ").append(size+offset+2).append(" 85))) (").append(stem).append("-set! b ").append(offset).append(' ').append(number).append(suffix)
                    .append(") (list b (").append(stem).append("-ref b ").append(offset).append(suffix).append("))) ");
                byte[] expected=new byte[size+offset+2];Arrays.fill(expected,(byte)85);
                System.arraycopy(model(number,size,little),0,expected,offset,size);
                expectedBytes.add(expected);expectedNumbers.add(number);
            }
        }
        List<Value> rows=Value.properList(value(program.append(')').toString()));
        assertEquals(504,rows.size());
        for(int i=0;i<rows.size();i++) {
            List<Value> row=Value.properList(rows.get(i));
            assertArrayEquals(expectedBytes.get(i),bytes(row.get(0)),"row "+i);
            assertEquals(expectedNumbers.get(i),assertInstanceOf(Value.Int.class,row.get(1)).value,"row "+i);
        }
    }
    @Test void nativeIntegerFieldsUseHostByteOrderAndRejectOnlyUnalignedNativeAccess() {
        assertEquals(ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN?"little":"big",eval("(native-endianness)"));
        for(int width:new int[]{16,32,64})for(boolean signed:new boolean[]{false,true}) {
            int size=width/8;String stem="bytevector-"+(signed?"s":"u")+width;
            BigInteger n=signed?BigInteger.ONE.shiftLeft(width-1).negate():BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE);
            for(int offset:new int[]{0,size}) {
                List<Value> row=Value.properList(value("(let ((b (make-bytevector "+(size*2)+"))) ("+stem+"-native-set! b "+offset+" "+n+") (list ("+stem+"-native-ref b "+offset+") b))"));
                assertEquals(n,assertInstanceOf(Value.Int.class,row.get(0)).value);
                byte[] expected=new byte[size*2];System.arraycopy(model(n,size,ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN),0,expected,offset,size);
                assertArrayEquals(expected,bytes(row.get(1)));
            }
            assertions(List.of("("+stem+"-native-ref (make-bytevector 16) 1)","("+stem+"-native-set! (make-bytevector 16) 1 0)"));
            assertEquals("42",eval("(let ((b (make-bytevector 16))) ("+stem+"-set! b 1 42 (endianness big)) ("+stem+"-ref b 1 (endianness big)))"));
        }
    }
    @Test void genericFieldsAndIntegerListsPreserveWideNumbersAndElementOrder() {
        for(int size:new int[]{1,2,3,8,16})for(String order:List.of("big","little"))for(boolean signed:new boolean[]{false,true}) {
            String type=signed?"sint":"uint";BigInteger end=BigInteger.ONE.shiftLeft(size*8-(signed?1:0)).subtract(BigInteger.ONE);
            String values="'(0 "+(signed?"-1":"1")+" "+end+")";
            assertEquals("#t",eval("(equal? "+values+" (bytevector->"+type+"-list ("+type+"-list->bytevector "+values+" (endianness "+order+") "+size+") (endianness "+order+") "+size+"))"));
            assertEquals("(0 ())",eval("(list (bytevector-length ("+type+"-list->bytevector '() (endianness "+order+") "+size+")) (bytevector->"+type+"-list #vu8() (endianness "+order+") "+size+"))"));
        }
        assertEquals("#t",eval("(let* ((n (- (expt 2 4096) 3)) (b (make-bytevector 512))) (bytevector-uint-set! b 0 n (endianness little) 512) (and (= n (bytevector-uint-ref b 0 (endianness little) 512)) (= -3 (bytevector-sint-ref b 0 (endianness little) 512))))"));
    }
    @Test void overlappingCopyAgreesWithIndependentArraycopyForEverySmallRange() {
        StringBuilder program=new StringBuilder("(list ");List<byte[]> expected=new ArrayList<>();
        for(int length=0;length<=6;length++)for(int from=0;from<=length;from++)for(int to=0;to<=length;to++)for(int count=0;count<=Math.min(length-from,length-to);count++) {
            byte[] data=new byte[length];StringBuilder literal=new StringBuilder("(u8-list->bytevector '(");
            for(int i=0;i<length;i++){data[i]=(byte)(i+1);literal.append(i+1).append(' ');}literal.append("))");
            System.arraycopy(data,from,data,to,count);expected.add(data);
            program.append("(let ((b ").append(literal).append(")) (bytevector-copy! b ").append(from).append(" b ").append(to).append(' ').append(count).append(") b) ");
        }
        List<Value> actual=Value.properList(value(program.append(')').toString()));assertEquals(expected.size(),actual.size());
        for(int i=0;i<actual.size();i++)assertArrayEquals(expected.get(i),bytes(actual.get(i)),"copy row "+i);
    }
    @Test void ieeeRepresentationsMatchIndependentByteBuffersIncludingSignedZeroAndSubnormals() {
        for(int width:new int[]{32,64})for(String order:List.of("big","little","native"))
            for(double n:new double[]{0.0,-0.0,1.5,-3.25,Double.MIN_VALUE,Double.MIN_NORMAL,Double.MAX_VALUE,Float.MIN_VALUE,Float.MIN_NORMAL,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,Double.NaN}) {
                int size=width/8,offset=order.equals("native")?size:1;
                String stem="bytevector-ieee-"+(width==32?"single":"double")+(order.equals("native")?"-native":"");
                String suffix=order.equals("native")?"":" (endianness "+order+")";
                String number=Double.isNaN(n)?"+nan.0":n==Double.POSITIVE_INFINITY?"+inf.0":n==Double.NEGATIVE_INFINITY?"-inf.0":Double.toString(n);
                List<Value> row=Value.properList(value("(let ((b (make-bytevector "+(offset+size)+"))) ("+stem+"-set! b "+offset+" "+number+suffix+") (list b ("+stem+"-ref b "+offset+suffix+")))"));
                double actual=assertInstanceOf(Value.Real.class,row.get(1)).value;
                if(Double.isNaN(n)){assertTrue(Double.isNaN(actual));continue;}
                double expected=width==32?(double)(float)n:n;
                assertEquals(Double.doubleToRawLongBits(expected),Double.doubleToRawLongBits(actual),stem+number);
                ByteOrder byteOrder=order.equals("native")?ByteOrder.nativeOrder():order.equals("little")?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN;
                ByteBuffer bytes=ByteBuffer.allocate(offset+size).order(byteOrder);bytes.position(offset);
                if(width==32)bytes.putFloat((float)n);else bytes.putDouble(n);
                assertArrayEquals(bytes.array(),bytes(row.get(0)),stem+number);
            }
        assertEquals("1.5",eval("(let ((b (make-bytevector 4))) (bytevector-ieee-single-set! b 0 3/2 (endianness big)) (bytevector-ieee-single-ref b 0 (endianness big)))"));
    }
    @Test void unicodeEncodingsMatchIndependentCharsetsAndUtf32ScalarWordsWithoutAddingBom() {
        String text="A\u0000\uFEFF\uD83D\uDE00\uDBFF\uDFFF";
        String literal="\"A\\x0;\\xFEFF;\\x1F600;\\x10FFFF;\"";
        assertArrayEquals(text.getBytes(java.nio.charset.StandardCharsets.UTF_8),bytes(value("(string->utf8 "+literal+")")));
        for(boolean little:new boolean[]{false,true}) {
            String suffix=little?" (endianness little)":" (endianness big)";
            assertArrayEquals(text.getBytes(little?java.nio.charset.StandardCharsets.UTF_16LE:java.nio.charset.StandardCharsets.UTF_16BE),bytes(value("(string->utf16 "+literal+suffix+")")));
            int[] scalars=text.codePoints().toArray();ByteBuffer b=ByteBuffer.allocate(scalars.length*4).order(little?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
            for(int cp:scalars)b.putInt(cp);
            assertArrayEquals(b.array(),bytes(value("(string->utf32 "+literal+suffix+")")));
            assertEquals("#t",eval("(and (string=? "+literal+" (utf16->string (string->utf16 "+literal+suffix+")"+suffix+")) (string=? "+literal+" (utf32->string (string->utf32 "+literal+suffix+")"+suffix+")))"));
        }
        assertEquals("#t",eval("(and (bytevector=? (string->utf16 \"A\") #vu8(0 65)) (bytevector=? (string->utf32 \"A\") #vu8(0 0 0 65)))"));
    }
    @Test void malformedEncodingReplacementPreservesFollowingValidCharacters() {
        assertEquals("(65533 65)",eval("(map char->integer (string->list (utf8->string #vu8(255 65))))"));
        assertEquals("(65533 65)",eval("(map char->integer (string->list (utf16->string #vu8(216 0 0 65) (endianness big))))"));
        assertEquals("(65533 65)",eval("(map char->integer (string->list (utf32->string #vu8(0 17 0 0 0 0 0 65) (endianness big))))"));
        assertEquals("(65534 65)",eval("(map char->integer (string->list (utf16->string #vu8(255 254 0 65) (endianness big) 'mandatory)))"));
        for(int width:new int[]{16,32})assertEquals("0",eval("(string-length (utf"+width+"->string #vu8() (endianness big) 'mandatory))"));
    }
    @Test void invalidTypesRangesListsAndMutationFailuresDoNotModifyDestinations() {
        List<String> invalid=new ArrayList<>(List.of("(make-bytevector -1)","(make-bytevector 1.0)","(make-bytevector 1 -129)","(make-bytevector 1 256)","(make-bytevector 1 0.0)","(bytevector-length #f)","(bytevector=? #vu8() #f)","(bytevector-copy #f)","(bytevector-fill! (make-bytevector 2) -129)","(bytevector-copy! #vu8(1) 0 (make-bytevector 1) 0 2)","(bytevector-copy! #vu8(1) 0 (make-bytevector 1) 2 0)","(u8-list->bytevector '(1 . 2))","(u8-list->bytevector '(1 -1))","(u8-list->bytevector '(256))","(u8-list->bytevector '(1.0))"));
        for(String type:List.of("u","s"))for(int width:new int[]{8,16,32,64}) {
            int size=width/8;String stem="bytevector-"+type+width,suffix=width==8?"":" (endianness big)";
            BigInteger below=type.equals("u")?BigInteger.ONE.negate():BigInteger.ONE.shiftLeft(width-1).negate().subtract(BigInteger.ONE);
            BigInteger above=BigInteger.ONE.shiftLeft(type.equals("u")?width:width-1);
            for(String arg:List.of("#f","0.0",below.toString(),above.toString()))invalid.add("("+stem+"-set! (make-bytevector 8) 0 "+arg+suffix+")");
            for(String offset:List.of("-1","0.0","8","#f"))invalid.add("("+stem+"-ref (make-bytevector 8) "+offset+suffix+")");
            invalid.add("("+stem+"-ref (make-bytevector "+(size-1)+") 0"+suffix+")");
        }
        for(String type:List.of("uint","sint")) {
            invalid.add("(bytevector-"+type+"-ref #vu8(1 2) 0 'wrong 1)");
            for(String size:List.of("0","-1","1.0","#f"))invalid.add("(bytevector-"+type+"-ref #vu8(1 2) 0 (endianness big) "+size+")");
            invalid.add("(bytevector->"+type+"-list #vu8(1 2 3) (endianness big) 2)");
            invalid.add("("+type+"-list->bytevector '(1 . 2) (endianness big) 2)");
        }
        for(String proc:List.of("string->utf8","string->utf16","string->utf32","utf8->string"))invalid.add("("+proc+" #f)");
        for(int width:new int[]{16,32})for(String endian:List.of("#f","'middle","0"))invalid.add("(utf"+width+"->string #vu8() "+endian+")");
        assertions(invalid);
        assertEquals("(9 9)",eval("(let ((b (make-bytevector 2 9))) (guard (c ((assertion-violation? c) #t)) (bytevector-u16-set! b 0 65536 (endianness big))) (bytevector->u8-list b))"));
        assertions(List.of("(bytevector-u8-set! #vu8(0) 0 1)","(bytevector-fill! #vu8(0) 1)","(bytevector-copy! #vu8(1) 0 #vu8(0) 0 1)"));
    }
    @Test void everyStandardProcedureChecksItsArityAndEndiannessUsesOnlyTheSymbolName() {
        Map<String,int[]> arities=new LinkedHashMap<>();
        arities.put("native-endianness",new int[]{0,0});arities.put("bytevector?",new int[]{1,1});arities.put("make-bytevector",new int[]{1,2});
        for(String name:List.of("bytevector-length","bytevector-copy","bytevector->u8-list","u8-list->bytevector","string->utf8","utf8->string"))arities.put(name,new int[]{1,1});
        arities.put("bytevector=?",new int[]{2,2});arities.put("bytevector-fill!",new int[]{2,2});arities.put("bytevector-copy!",new int[]{5,5});
        for(String type:List.of("u","s"))for(int width:new int[]{8,16,32,64})for(boolean nativeOrder:new boolean[]{false,true}) {
            if(width==8&&nativeOrder)continue;String stem="bytevector-"+type+width+(nativeOrder?"-native":"");int n=width==8||nativeOrder?2:3;
            arities.put(stem+"-ref",new int[]{n,n});arities.put(stem+"-set!",new int[]{n+1,n+1});
        }
        for(String type:List.of("uint","sint")) {
            arities.put("bytevector-"+type+"-ref",new int[]{4,4});arities.put("bytevector-"+type+"-set!",new int[]{5,5});
            arities.put("bytevector->"+type+"-list",new int[]{3,3});arities.put(type+"-list->bytevector",new int[]{3,3});
        }
        for(String type:List.of("single","double"))for(boolean nativeOrder:new boolean[]{false,true}) {
            String stem="bytevector-ieee-"+type+(nativeOrder?"-native":"");int n=nativeOrder?2:3;
            arities.put(stem+"-ref",new int[]{n,n});arities.put(stem+"-set!",new int[]{n+1,n+1});
        }
        for(int width:new int[]{16,32}) {arities.put("string->utf"+width,new int[]{1,2});arities.put("utf"+width+"->string",new int[]{2,3});}
        List<String> invalid=new ArrayList<>();
        arities.forEach((name,bounds)->{if(bounds[0]>0)invalid.add("(apply "+name+" (make-list "+(bounds[0]-1)+" #f))");invalid.add("(apply "+name+" (make-list "+(bounds[1]+1)+" #f))");});
        // R6RS has no make-list; build the argument list inside this portable helper.
        invalid.replaceAll(form->form.replace("(make-list ","(args "));
        StringBuilder source=new StringBuilder("(define (args n x) (if (= n 0) '() (cons x (args (- n 1) x)))) (list ");
        for(String expression:invalid)source.append("(guard (c ((assertion-violation? c) #t)) ").append(expression).append(" #f) ");
        for(Value result:Value.properList(value(source.append(')').toString())))assertSame(Value.TRUE,result);
        assertEquals(60,arities.size());
        assertEquals("(big little)",eval("(let ((big #f) (little 42)) (list (endianness big) (endianness little)))"));
        for(String form:List.of("(endianness)","(endianness big little)","(endianness 'big)","(endianness middle)"))
            assertEquals("#t",eval("(guard (c ((syntax-violation? c) #t)) (eval '"+form+" (environment '(rnrs))))"));
    }
    @Test void exactValuesRoundDirectlyToBinary32OnBothSidesOfMidpoints() {
        BigInteger one = BigInteger.ONE;
        for (int exponent = 0; exponent < 255; exponent++) {
            int unitExponent = Math.max(1, exponent) - 150;
            for (int fraction : new int[] {0, 1, 0x7ffffe, 0x7fffff}) {
                int lower = (exponent << 23) | fraction;
                long significand = exponent == 0 ? fraction : (1L << 23) + fraction;
                // In units of 2^-70 ulp, keep one exact unit on either side of the midpoint.
                BigInteger midpoint = BigInteger.valueOf(2 * significand + 1).shiftLeft(69);
                for (int side = -1; side <= 1; side++) {
                    BigInteger n = midpoint.add(BigInteger.valueOf(side)).shiftLeft(Math.max(0, unitExponent - 70));
                    BigInteger d = one.shiftLeft(Math.max(0, 70 - unitExponent));
                    int expected = lower + (side < 0 ? 0 : side > 0 ? 1 : lower & 1);
                    assertEquals(expected, Float.floatToRawIntBits(Primitives.single(Value.rational(n, d))));
                    assertEquals(expected | Integer.MIN_VALUE,
                                 Float.floatToRawIntBits(Primitives.single(Value.rational(n.negate(), d))));
                }
            }
        }
    }

    @Test void ieeeSingleSettersPreserveTheCorrectSideOfAnExactMidpoint() {
        assertEquals("(1065353217 3212836865 1065353217)", eval(
            "(let ((b (make-bytevector 8)) (x (+ 1 (expt 2 -24) (expt 2 -94)))) "
            + "(bytevector-ieee-single-set! b 1 x (endianness big)) "
            + "(let ((big (bytevector-u32-ref b 1 (endianness big)))) "
            + "(bytevector-ieee-single-set! b 1 (- x) (endianness little)) "
            + "(let ((little (bytevector-u32-ref b 1 (endianness little)))) "
            + "(bytevector-ieee-single-native-set! b 4 x) "
            + "(list big little (bytevector-u32-native-ref b 4)))))"));
    }

    @Test void ieeeFieldsRejectInvalidDomainsBeforeChangingStorage() {
        List<String> invalid=new ArrayList<>();
        for(String type:List.of("single","double"))for(boolean nativeOrder:new boolean[]{false,true}) {
            int count=type.equals("single")?4:8;
            String stem="bytevector-ieee-"+type+(nativeOrder?"-native":"");
            String suffix=nativeOrder?"":" (endianness big)";
            for(String offset:List.of("-1","0.0","#f","16")) {
                invalid.add("("+stem+"-ref (make-bytevector 16) "+offset+suffix+")");
                invalid.add("("+stem+"-set! (make-bytevector 16) "+offset+" 1.0"+suffix+")");
            }
            for(String number:List.of("#f","'a","\"1\"","1+2i"))
                invalid.add("("+stem+"-set! (make-bytevector 16) 0 "+number+suffix+")");
            invalid.add("("+stem+"-ref (make-bytevector "+(count-1)+") 0"+suffix+")");
            invalid.add("("+stem+"-set! (make-bytevector "+(count-1)+") 0 1.0"+suffix+")");
            if(nativeOrder) {
                invalid.add("("+stem+"-ref (make-bytevector 16) 1)");
                invalid.add("("+stem+"-set! (make-bytevector 16) 1 1.0)");
            } else {
                invalid.add("("+stem+"-ref (make-bytevector 16) 0 'wrong)");
                invalid.add("("+stem+"-set! (make-bytevector 16) 0 1.0 'wrong)");
            }
            assertEquals("#t",eval("(let ((b (make-bytevector 16 85))) "
                +"(guard (c ((assertion-violation? c) #t)) ("+stem+"-set! b 0 #f"+suffix+")) "
                +"(bytevector=? b (make-bytevector 16 85)))"));
        }
        assertions(invalid);
    }
    @Test void encodingConversionsReturnIndependentMutableStorageAndRespectEveryBomOrder() {
        for(int width:new int[]{8,16,32}) {
            String decode="utf"+width+"->string",encode="string->utf"+width;
            String suffix=width==8?"":" (endianness big)";
            assertEquals("(#t #t 65 66)",eval("(let* ((a ("+encode+" \"A\")) (b ("+encode+" \"A\")) "
                +"(s ("+decode+" a"+suffix+")) (t ("+decode+" a"+suffix+"))) "
                +"(bytevector-u8-set! a 0 66) "
                +"(string-set! s 0 #\\B) "
                +"(list (not (eq? a b)) (not (eq? s t)) (char->integer (string-ref t 0)) (char->integer (string-ref s 0))))"));
        }
        for(int width:new int[]{16,32})for(String order:List.of("big","little")) {
            String data=width==16?(order.equals("big")?"#vu8(254 255 0 65)":"#vu8(255 254 65 0)")
                :(order.equals("big")?"#vu8(0 0 254 255 0 0 0 65)":"#vu8(255 254 0 0 65 0 0 0)");
            String opposite=order.equals("big")?"little":"big";
            assertEquals("(65)",eval("(map char->integer (string->list (utf"+width+"->string "+data+" (endianness "+opposite+") #f)))"));
            assertEquals("(65279 65)",eval("(map char->integer (string->list (utf"+width+"->string "+data+" (endianness "+order+") 'mandatory)))"));
        }
        assertions(List.of("(string->utf16 \"A\" 'bad)","(string->utf32 \"A\" 'bad)",
            "(utf16->string #f (endianness big))","(utf32->string #f (endianness big))"));
    }
}
