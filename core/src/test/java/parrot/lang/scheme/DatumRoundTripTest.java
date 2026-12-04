package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DatumRoundTripTest {
    private static final String IMPORT="(import (rnrs)) ";
    private static final String[] SYMBOLS={"a","Foo","FOO","+","-","...","->","->-","->0",
        ".","1","#t","1+2i","a b","a'b","a;b","a#b","a|b","\u0000","\n","\u0085",
        "\u2028","\u2029","\ud83d\ude00","\u0301a","\ue000","\\x31;","\uffff","\udbff\udfff"};

    @Test void generatedAcyclicDataRoundTripThroughTheSourceReaderWithoutChangingTypesOrComponents() {
        for(Value expected:corpus()) {
            String text=Engine.write(expected);
            Reader reader=new Reader("generated.ss",text);
            Value actual=reader.readNext().orElseThrow().toValue(true);
            assertTrue(reader.readNext().isEmpty(),text);
            same(expected,actual,text);
            assertEquals(text,Engine.write(actual),text);
        }
    }

    @Test void ordinaryAndSingleCharacterCallbackPortsReadTheSameWholeStreamAndPreserveMutableData() {
        List<Value> corpus=corpus();
        StringBuilder stream=new StringBuilder();
        for(int i=0;i<corpus.size();i++) {
            stream.append(i%2==0 ? "#|outer #|inner|#|# #;ignored " : ";line\r\u0085");
            stream.append(Engine.write(corpus.get(i))).append('\n');
        }
        String literal=Engine.write(new Value.Str(stream.toString(),false));
        for(boolean custom:List.of(false,true)) {
            String port=custom ? "(make-custom-textual-input-port \"one-scalar\" "
                +"(lambda (buffer start count) (let ((n (get-string-n! input buffer start (min count 1)))) "
                +"(if (eof-object? n) 0 n))) #f #f #f)" : "input";
            String program=IMPORT+"(define input (open-string-input-port "+literal+")) (define p "+port+") "
                +"(let loop ((values '())) (let ((next (read p))) "
                +"(if (eof-object? next) (list->vector (reverse values)) (loop (cons next values)))))";
            try(Engine engine=new Engine()) {
                Value.Vec actual=(Value.Vec)engine.evaluate("generated-ports.ss",program).value;
                assertEquals(corpus.size(),actual.length());
                for(int i=0;i<corpus.size();i++)same(corpus.get(i),actual.ref(i),"datum "+i+", custom="+custom);
            }
        }
    }

    @Test void printedSymbolsWithEveryAsciiCharacterAndSampledUnicodeScalarsRemainSymbols() {
        List<String> names=new ArrayList<>();
        for(int cp=0;cp<128;cp++) {
            String scalar=new String(Character.toChars(cp));
            names.add(scalar); names.add("a"+scalar+"b"); names.add("->"+scalar);
        }
        SplittableRandom random=new SplittableRandom(0x73796d626f6cL);
        for(int i=0;i<1024;i++) {
            int cp=scalar(random);
            names.add(new String(Character.toChars(cp)));
        }
        for(String name:names) {
            String printed=Engine.write(new Value.Sym(name));
            Value parsed=new Reader("symbol.ss",printed).readNext().orElseThrow().toValue(true);
            assertInstanceOf(Value.Sym.class,parsed,printed);
            assertEquals(name,((Value.Sym)parsed).name,printed);
        }
    }

    @Test void symbolsWithSparseEscapesRoundTripAtTheReaderTokenLimit() {
        // The emoji occupies two UTF-16 units; the space requires five units as an inline escape.
        String name = "->" + "a".repeat(65527) + " \ud83d\ude00";
        String spelling = Engine.write(new Value.Sym(name));
        assertEquals(65536, spelling.length());
        assertEquals(name, ((Datum.Symbol)new Reader("limit.ss", spelling).readNext().orElseThrow().value).name);
        Source.Error error = assertThrows(Source.Error.class, () -> new Reader("over.ss", spelling + "a").readNext());
        assertEquals("restriction", error.code);
    }

    @Test void portWritersAndReadersPreserveLongSymbolsWithMixedCharacters() {
        String init = IMPORT + "(define sym (string->symbol (string-append \"1\" (make-string 14000 #\\a) \" b\"))) ";
        for (boolean custom : List.of(false, true)) {
            String input = custom ? "(make-custom-textual-input-port \"chunk\" "
                + "(lambda (buf i n) (let ((k (get-string-n! raw buf i (min n 64)))) "
                + "(if (eof-object? k) 0 k))) #f #f #f)" : "raw";
            try (Engine engine = new Engine()) {
                String program = init + "(let* ((text (call-with-string-output-port (lambda (p) ("
                    + (custom ? "write sym p" : "put-datum p sym") + ")))) "
                    + "(raw (open-string-input-port (string-append text \" 42\"))) (p " + input + ")) "
                    + "(and (eq? sym (" + (custom ? "read" : "get-datum") + " p)) (= 42 (read p)) (eof-object? (read p))))";
                assertSame(Value.TRUE, engine.evaluate("long-symbol.ss", program).value);
            }
        }
    }

    @Test void writeAndPutDatumEscapeLineSeparatorsWhileDisplayPreservesTheOriginalString() {
        try(Engine engine=new Engine()) {
            Value.Vec result=(Value.Vec)engine.evaluate("string-lines.ss",IMPORT
                +"(let ((text (string #\\x2028 #\\x2029 #\\x85 #\\return #\\linefeed))) "
                +"(vector (call-with-string-output-port (lambda (p) (write text p))) "
                +"(call-with-string-output-port (lambda (p) (put-datum p text))) "
                +"(call-with-string-output-port (lambda (p) (display text p)))))").value;
            assertEquals("\"\\x2028;\u2029\\x85;\\r\\n\"",((Value.Str)result.ref(0)).text());
            assertEquals(((Value.Str)result.ref(0)).text(),((Value.Str)result.ref(1)).text());
            assertEquals("\u2028\u2029\u0085\r\n",((Value.Str)result.ref(2)).text());
        }
    }

    private static List<Value> corpus() {
        List<Value> values=new ArrayList<>();
        values.add(Value.NIL); values.add(Value.TRUE); values.add(Value.FALSE);
        for(String name:SYMBOLS)values.add(new Value.Sym(name));
        for(int cp:new int[]{0,9,10,13,0x85,0x2028,0x2029,0xd7ff,0xe000,0xffff,0x10000,0x10ffff}) {
            values.add(new Value.Chr(cp)); values.add(new Value.Str("a"+new String(Character.toChars(cp))+"z",false));
        }
        for(double number:new double[]{0.0,-0.0,Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,
                Double.MIN_VALUE,Double.MIN_NORMAL,Double.MAX_VALUE,1e23})values.add(new Value.Real(number));
        SplittableRandom random=new SplittableRandom(0x646174756dL);
        for(int i=0;i<384;i++)values.add(value(random,3));
        return values;
    }

    private static Value value(SplittableRandom random,int depth) {
        int kind=random.nextInt(depth==0 ? 8 : 12);
        switch(kind) {
            case 0:return Value.bool(random.nextBoolean());
            case 1:return new Value.Int(BigInteger.valueOf(random.nextLong()).shiftLeft(random.nextInt(256)));
            case 2:return Value.rational(BigInteger.valueOf(random.nextLong()),BigInteger.valueOf(random.nextLong() | 1));
            case 3:return new Value.Real(Double.longBitsToDouble(random.nextLong()));
            case 4:return Value.rectangular(new Value.Real(Double.longBitsToDouble(random.nextLong())),
                new Value.Real(Double.longBitsToDouble(random.nextLong())));
            case 5:return new Value.Chr(scalar(random));
            case 6:return new Value.Sym(SYMBOLS[random.nextInt(SYMBOLS.length)]);
            case 7:{
                StringBuilder text=new StringBuilder();
                for(int i=random.nextInt(6);i>0;i--)text.appendCodePoint(scalar(random));
                return new Value.Str(text.toString(),false);
            }
            case 8:{
                List<Value> elements=new ArrayList<>();
                for(int i=random.nextInt(5);i>0;i--)elements.add(value(random,depth-1));
                return new Value.Vec(elements,false);
            }
            case 9:{
                byte[] bytes=new byte[random.nextInt(8)];
                for(int i=0;i<bytes.length;i++)bytes[i]=(byte)random.nextInt(256);
                return new Value.Bytes(bytes,false);
            }
            case 10:return new Value.Pair(value(random,depth-1),value(random,depth-1),false);
            default:{
                List<Value> elements=new ArrayList<>();
                for(int i=random.nextInt(5);i>0;i--)elements.add(value(random,depth-1));
                return Value.list(elements,false);
            }
        }
    }

    private static int scalar(SplittableRandom random) {
        int cp=random.nextInt(0x110000-0x800); return cp<0xd800 ? cp : cp+0x800;
    }

    private static void same(Value expected,Value actual,String context) {
        assertEquals(expected.getClass(),actual.getClass(),context);
        if(expected instanceof Value.Real) {
            double left=((Value.Real)expected).value,right=((Value.Real)actual).value;
            if(Double.isNaN(left))assertTrue(Double.isNaN(right),context);
            else assertEquals(Double.doubleToRawLongBits(left),Double.doubleToRawLongBits(right),context);
        } else if(expected instanceof Value.Cpx) {
            same(((Value.Cpx)expected).real,((Value.Cpx)actual).real,context);
            same(((Value.Cpx)expected).imaginary,((Value.Cpx)actual).imaginary,context);
        } else if(expected instanceof Value.Pair) {
            assertTrue(((Value.Pair)actual).mutable,context);
            same(((Value.Pair)expected).car(),((Value.Pair)actual).car(),context);
            same(((Value.Pair)expected).cdr(),((Value.Pair)actual).cdr(),context);
        } else if(expected instanceof Value.Vec) {
            Value.Vec left=(Value.Vec)expected,right=(Value.Vec)actual;
            assertTrue(right.mutable,context); assertEquals(left.length(),right.length(),context);
            for(int i=0;i<left.length();i++)same(left.ref(i),right.ref(i),context);
        } else if(expected instanceof Value.Str) {
            assertTrue(((Value.Str)actual).mutable,context);
            assertEquals(((Value.Str)expected).text(),((Value.Str)actual).text(),context);
        } else if(expected instanceof Value.Bytes) {
            Value.Bytes left=(Value.Bytes)expected,right=(Value.Bytes)actual;
            assertTrue(right.mutable,context); assertEquals(left.length(),right.length(),context);
            for(int i=0;i<left.length();i++)assertEquals(left.ref(i),right.ref(i),context);
        } else if(expected instanceof Value.Sym)assertEquals(((Value.Sym)expected).name,((Value.Sym)actual).name,context);
        else if(expected instanceof Value.Chr)assertEquals(((Value.Chr)expected).scalar,((Value.Chr)actual).scalar,context);
        else if(expected instanceof Value.Int)assertEquals(((Value.Int)expected).value,((Value.Int)actual).value,context);
        else if(expected instanceof Value.Rat) {
            assertEquals(((Value.Rat)expected).numerator,((Value.Rat)actual).numerator,context);
            assertEquals(((Value.Rat)expected).denominator,((Value.Rat)actual).denominator,context);
        } else assertSame(expected,actual,context);
    }
}
