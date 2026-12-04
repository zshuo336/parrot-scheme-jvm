package parrot.lang.scheme;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CallbackDatumReaderTest {
    private static final String IMPORT="(import (rnrs) (rnrs mutable-pairs) (rnrs mutable-strings)) ";
    private String source(String text) {
        return IMPORT+"(define source (open-string-input-port "+new Value.Str(text,false)+")) "
            +"(define p (make-custom-textual-input-port \"datum\" (lambda (b s n) "
            +"(let ((count (get-string-n! source b s n))) (if (eof-object? count) 0 count))) #f #f #f)) ";
    }
    private Engine.Result evaluate(String text,String body) { return new Engine().evaluate("datum.ss",source(text)+body); }
    private void same(String text) {
        String literal=new Value.Str(text,false).toString();
        Value expected=new Engine().evaluate("reference.ss",IMPORT+"(get-datum (open-string-input-port "+literal+"))").value;
        assertEquals(expected.toString(),evaluate(text,"(get-datum p)").value.toString(),text);
    }
    @Test void scalarTokensShareTheSynchronousReaderRules() {
        for(String text:new String[]{"#t","#F","foo\\x3b;bar","\\x66;oo","->value","...","+","-",
            "#e#x2a","#i#b110","-5/3","3+4i","+nan.0","2.5|53","#\\space","#\\x1f600","#\\;","#\\\\","#\\\""})same(text);
    }
    @Test void compoundDataCommentsAndAbbreviationsMatchTheSynchronousReader() {
        for(String text:new String[]{"[1 (2 . 3) #(4 #vu8(5 6))]","'(a . b)","`(a ,b ,@c)","#'(a)","#`(a #,b #,@c)",
            "#|a #|b|# c|# #;#;ignored ignored 42","#!r6rs\n#;ignored #vu8(1 #xFF)","; line\n  ",
            "\"A\\x1f600;\\n\\\"\\\\\"","\"a\\ \t\r\n  b\"","\"a\r\nb\r\u0085c\u2028d\""})same(text);
    }
    @Test void completedDataDoNotConsumeFollowingCharactersOrTheNextDatum() {
        assertEquals("((1 . 2) 32 #vu8(3 4) 32 5 #t)",evaluate("(1 . 2) #vu8(3 4) 5",
            "(list (read p) (char->integer (get-char p)) (read p) (char->integer (get-char p)) (read p) (port-eof? p))").value.toString());
        assertEquals("(42 35 116)",evaluate("42#t","(list (read p) (char->integer (get-char p)) (char->integer (get-char p)))").value.toString());
    }
    @Test void dataReturnedByTheCallbackReaderAreMutable() {
        assertEquals("#((9 . 2) #vu8(8) \"z\")",evaluate("#((1 . 2) #vu8(0) \"a\")",
            "(define x (read p)) (set-car! (vector-ref x 0) 9) (bytevector-u8-set! (vector-ref x 1) 0 8) "
            +"(string-set! (vector-ref x 2) 0 #\\z) x").value.toString());
    }
    @Test void malformedInputsCarryBothLexicalAndActualPortConditions() {
        for(String text:new String[]{"(",")","[)","(1 . 2 3)","(. 1)","#(1 . 2)","#vu8(256)","#vu8(1.0)","#\\",
            "\"bad\\q\"","\\x;","#|missing","#;","'","#'","#tgarbage","#!r6rX"}) {
            assertEquals("(#t #t #t)",evaluate(text,"(guard (c ((lexical-violation? c) "
                +"(list (i/o-read-error? c) (i/o-error? c) (eq? p (i/o-error-port c))))) (read p))").value.toString(),text);
        }
    }
    @Test void sourceOffsetsCountUtf8AndPreserveStreamLineEndingsWithoutAFalseDigest() {
        String text="\n (\"😀\"\r\n .";
        Source.Error failure=assertThrows(Source.Error.class,()->evaluate(text,"(read p)"));
        assertEquals("reader",failure.code); assertEquals("<input-port>",failure.span.name);
        assertEquals(text.getBytes(StandardCharsets.UTF_8).length,failure.span.endByte);
        assertEquals(3,failure.span.line); assertTrue(failure.span.source.isEmpty());
    }
    @Test void unknownStringEscapeReportsTheSameLocationInSourceAndBothPortReaders() {
        String text = "\"头\r\n😀\\q!tail\"";
        Source.Error file = assertThrows(Source.Error.class, () -> new Reader("bad.ss", text).readAll());
        Source.Error custom = assertThrows(Source.Error.class, () -> evaluate(text, "(read p)"));
        Source.Error memory = assertThrows(Source.Error.class, () -> evaluate(text, "(read source)"));
        for (Source.Error error : java.util.List.of(file, custom, memory)) {
            assertEquals("reader", error.code);
            assertEquals(12, error.span.endByte);
            assertEquals(2, error.span.line);
            assertEquals(4, error.span.column);
        }
    }
    @Test void largeListsAndTokensHaveLinearInstructionGrowthAndBoundedFrames() {
        Engine.Result small=evaluate("a".repeat(2000),"(string-length (symbol->string (read p)))");
        Engine.Result large=evaluate("a".repeat(4000),"(string-length (symbol->string (read p)))");
        assertEquals("4000",large.value.toString()); assertTrue(large.instructions<small.instructions*3);
        Engine.Result list=evaluate("("+"1 ".repeat(3000)+")","(length (read p))");
        assertEquals("3000",list.value.toString()); assertTrue(list.maxFrames<30);
    }
    @Test void tokenAndNestingLimitsFailAsResourcesRatherThanJavaStackOverflow() {
        for(String text:new String[]{"a".repeat(65537),"(".repeat(130)+"0"+")".repeat(130),"#|".repeat(130)+"|#".repeat(130)})
            assertEquals("restriction",assertThrows(Source.Error.class,()->evaluate(text,"(read p)")).code);
    }
}
