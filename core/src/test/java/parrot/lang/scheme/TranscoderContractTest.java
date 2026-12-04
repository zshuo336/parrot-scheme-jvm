package parrot.lang.scheme;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class TranscoderContractTest {
    @TempDir Path directory;
    private String eval(String body) {
        try(Engine engine=new Engine()) {
            return engine.evaluate("transcoder-contract.ss","(import (rnrs) (rnrs eval)) "+body).value.toString();
        }
    }
    private static final String TX="(make-transcoder (utf-16-codec) (eol-style none))";
    private static final String BIG="#vu8(254 255 254 255 0 65)";
    private static final String LITTLE="#vu8(255 254 255 254 65 0)";
    private String readMalformed(String bytes,String codec,String mode,boolean callback) {
        String raw="(open-bytevector-input-port "+bytes+")";
        String tx="(make-transcoder ("+codec+") (eol-style none) (error-handling-mode "+mode+"))";
        String port=callback ? "(let ((raw "+raw+")) (transcoded-port (make-custom-binary-input-port \"octets\" "
            +"(lambda (buffer start count) (let ((n (get-bytevector-n! raw buffer start (min count 1)))) (if (eof-object? n) 0 n))) #f #f #f) "+tx+"))"
            : "(open-bytevector-input-port "+bytes+" "+tx+")";
        return eval("(let ((p "+port+")) (let loop ((result '()) (remaining 64)) "
            +"(if (= remaining 0) 'stuck (let ((c (guard (error ((i/o-decoding-error? error) -1)) (get-char p)))) "
            +"(if (eof-object? c) (reverse result) (loop (cons (if (char? c) (char->integer c) c) result) (- remaining 1)))))))");
    }
    private void malformed(String bytes,String codec,String replacement,boolean callback) {
        assertEquals(replacement,readMalformed(bytes,codec,"replace",callback),bytes);
        assertEquals(replacement.replace("65533 ","").replace(" 65533","").replace("65533",""),readMalformed(bytes,codec,"ignore",callback),bytes);
        assertEquals(replacement.replace("65533","-1"),readMalformed(bytes,codec,"raise",callback),bytes);
    }
    @Test void malformedUtf8ConsumesMaximalSubpartsAndAlwaysPreservesTheValidSuffix() {
        for(String[] fixture:new String[][] {
            {"#vu8(255 65)","(65533 65)"}, {"#vu8(194 65)","(65533 65)"},
            {"#vu8(224 128 128 65)","(65533 65533 65533 65)"},
            {"#vu8(237 160 128 65)","(65533 65533 65533 65)"},
            {"#vu8(244 144 128 128 65)","(65533 65533 65533 65533 65)"},
            {"#vu8(192 175 65)","(65533 65533 65)"},
            {"#vu8(240 159 152 65)","(65533 65)"}, {"#vu8(240 159)","(65533)"},
            {"#vu8(226 130)","(65533)"}, {"#vu8(194)","(65533)"}})
            malformed(fixture[0],"utf-8-codec",fixture[1],false);
    }
    @Test void malformedUtf16PreservesWholeFollowingUnitsAndReportsEveryTruncatedTail() {
        for(String[] fixture:new String[][] {
            {"#vu8(254 255 216 0 0 65)","(65533 65)"},
            {"#vu8(255 254 0 216 65 0)","(65533 65)"},
            {"#vu8(254 255 220 0 0 65)","(65533 65)"},
            {"#vu8(255 254 0 220 65 0)","(65533 65)"},
            {"#vu8(254 255 216 0 65)","(65533 65533)"},
            {"#vu8(255 254 0 216 65)","(65533 65533)"},
            {"#vu8(254)","(65533)"}, {"#vu8(255)","(65533)"}})
            malformed(fixture[0],"utf-16-codec",fixture[1],false);
    }
    @Test void oneByteCallbacksRetainPartialSequencesAcrossSuspensionErrorsAndEof() {
        malformed("#vu8(65 240 159 152 128 255 66 240 159)","utf-8-codec","(65 128512 65533 66 65533)",true);
        malformed("#vu8(254 255 254 255 216 61 222 0 216 0 0 65 216)","utf-16-codec","(65279 128512 65533 65 65533)",true);
        malformed("#vu8(255 254 255 254 61 216 0 222 0 216 65 0 216)","utf-16-codec","(65279 128512 65533 65 65533)",true);
    }
    @Test void utf8BomIsOnlySpecialAtTheBeginningEvenAfterAnIgnoredMalformedPrefix() {
        malformed("#vu8(255 239 187 191 65)","utf-8-codec","(65533 65279 65)",false);
        malformed("#vu8(255 239 187 191 65)","utf-8-codec","(65533 65279 65)",true);
    }
    @Test void sampledUnicodeScalarsMatchIndependentCharsetEncodingInBothUtf16Orders() {
        StringBuilder sample=new StringBuilder("\uFEFF\u0000\u007f\u0080\u07ff\u0800\ud7ff\ue000\uffff");
        sample.appendCodePoint(0x10000).appendCodePoint(0x10ffff);
        java.util.Random random=new java.util.Random(624178);
        for(int i=0;i<2048;i++) {
            int cp;
            do { cp=random.nextInt(0x110000); } while(cp>=0xd800&&cp<=0xdfff);
            sample.appendCodePoint(cp);
        }
        String text=sample.toString(),literal=new Value.Str(text,false).toString();
        for(java.nio.charset.Charset codec:List.of(StandardCharsets.UTF_8,StandardCharsets.UTF_16BE,StandardCharsets.UTF_16LE)) {
            byte[] encoded=(codec==StandardCharsets.UTF_8 ? text : "\uFEFF"+text).getBytes(codec);
            StringBuilder bytes=new StringBuilder("#vu8(");
            for(byte octet:encoded)bytes.append(octet&255).append(' ');
            String tx="(make-transcoder ("+(codec==StandardCharsets.UTF_8 ? "utf-8-codec" : "utf-16-codec")+") (eol-style none))";
            String expected=codec==StandardCharsets.UTF_8 ? new Value.Str(text.substring(1),false).toString() : literal;
            assertEquals("#t",eval("(string=? "+expected+" (bytevector->string "+bytes.append(')')+" "+tx+"))"));
        }
    }
    @Test void utf16CodecConsumesOnlyTheEncodingBomAndPreservesTheFirstDataScalar() {
        for(String text:List.of("\"A\"","\"\\xFEFF;A\"","\"\\xFEFF;\\xFEFF;A\"","\"\\xFEFF;\\x1F600;\\x10FFFF;\""))
            assertEquals("#t",eval("(let* ((s "+text+") (tx "+TX+")) (string=? s (bytevector->string (string->bytevector s tx) tx)))"));
        assertEquals("(65279 65)",eval("(map char->integer (string->list (bytevector->string "+BIG+" "+TX+")))"));
        assertEquals("(65279 65)",eval("(map char->integer (string->list (bytevector->string "+LITTLE+" "+TX+")))"));
    }
    @Test void utf16MemoryPortsKeepRepeatedLookaheadAndCharacterReadsInBothOrders() {
        for(String bytes:List.of(BIG,LITTLE))
            assertEquals("(65279 65279 65279 65 #t)",eval("(let ((p (open-bytevector-input-port "+bytes+" "+TX+"))) "
                +"(list (char->integer (lookahead-char p)) (char->integer (lookahead-char p)) "
                +"(char->integer (get-char p)) (char->integer (get-char p)) (eof-object? (get-char p))))"));
    }
    @Test void chunkedCustomInputSharesTheCodecWithoutDroppingDataOrReplayingBytes() {
        for(String bytes:List.of(BIG,LITTLE))for(String errors:List.of("ignore","replace","raise"))
            assertEquals("(65279 65)",eval("(let* ((raw (open-bytevector-input-port "+bytes+")) "
                +"(binary (make-custom-binary-input-port \"octets\" "
                +"(lambda (buffer start count) (let ((n (get-bytevector-n! raw buffer start (min count 1)))) (if (eof-object? n) 0 n))) #f #f #f)) "
                +"(p (transcoded-port binary (make-transcoder (utf-16-codec) (eol-style none) (error-handling-mode "+errors+"))))) "
                +"(map char->integer (string->list (get-string-all p))))"));
    }
    @Test void emptyInputSingleBomAndBomlessDataKeepTheirDistinctMeanings() {
        for(String bytes:List.of("#vu8()","#vu8(254 255)","#vu8(255 254)"))
            assertEquals("(0 #t)",eval("(list (string-length (bytevector->string "+bytes+" "+TX+")) "
                +"(eof-object? (get-char (open-bytevector-input-port "+bytes+" "+TX+"))))"));
        assertEquals("(65 65279 66)",eval("(map char->integer (string->list (bytevector->string #vu8(0 65 254 255 0 66) "+TX+")))"));
    }
    @Test void utf16FilesRoundTripLeadingFeffAndStoreBothBomAndData() throws Exception {
        Path file=directory.resolve("leading-feff.txt");
        String name=new Value.Str(file.toString(),false).toString();
        assertEquals("(65279 65)",eval("(let ((p (open-file-output-port "+name+" (file-options) (buffer-mode none) "+TX+"))) "
            +"(put-string p \"\\xFEFF;A\") (close-port p)) "
            +"(let ((p (open-file-input-port "+name+" (file-options) (buffer-mode none) "+TX+"))) "
            +"(map char->integer (string->list (get-string-all p))))"));
        assertArrayEquals("\uFEFF\uFEFFA".getBytes(StandardCharsets.UTF_16BE),Files.readAllBytes(file));
    }
    @Test void utf8StillConsumesExactlyOneLeadingBomAndLatin1TreatsAllBytesAsData() {
        assertEquals("(65279 65)",eval("(map char->integer (string->list (bytevector->string #vu8(239 187 191 239 187 191 65) "
            +"(make-transcoder (utf-8-codec) (eol-style none)))))"));
        assertEquals("(239 187 191 65)",eval("(map char->integer (string->list (bytevector->string #vu8(239 187 191 65) "
            +"(make-transcoder (latin-1-codec) (eol-style none)))))"));
    }
    @Test void predefinedCodecsAndEveryTranscoderOptionRetainTheirIdentityAndDefaults() {
        assertEquals("(#t #t #t)",eval("(list (eqv? (latin-1-codec) (latin-1-codec)) "
            +"(eqv? (utf-8-codec) (utf-8-codec)) (eqv? (utf-16-codec) (utf-16-codec)))"));
        for(String codec:List.of("latin-1-codec","utf-8-codec","utf-16-codec"))for(String eol:List.of("none","lf","cr","crlf","nel","crnel","ls"))for(String errors:List.of("ignore","replace","raise"))
            assertEquals("(#t "+eol+" "+errors+")",eval("(let* ((c ("+codec+")) (tx (make-transcoder c (eol-style "+eol+") (error-handling-mode "+errors+")))) "
                +"(list (eqv? c (transcoder-codec tx)) (transcoder-eol-style tx) (transcoder-error-handling-mode tx)))"));
        assertEquals("(#t replace)",eval("(let ((tx (make-transcoder (utf-8-codec)))) "
            +"(list (eq? (native-eol-style) (transcoder-eol-style tx)) (transcoder-error-handling-mode tx)))"));
        assertEquals("(lf crlf raise)",eval("(let ((lf #f) (crlf #f) (raise #f)) (list (eol-style lf) (eol-style crlf) (error-handling-mode raise)))"));
    }
    @Test void allEolStylesNormalizeInputAndOnlyRewriteOutputLinefeeds() {
        String literal="\"A\\rB\\r\\nC\\x85;D\\r\\x85;E\\x2028;F\\n\"";
        for(String eol:List.of("lf","cr","crlf","nel","crnel","ls"))
            assertEquals("#t",eval("(string=? \"A\\nB\\nC\\nD\\nE\\nF\\n\" "
                +"(bytevector->string (string->utf8 "+literal+") (make-transcoder (utf-8-codec) (eol-style "+eol+"))))"));
        assertEquals("#t",eval("(string=? "+literal+" (bytevector->string (string->utf8 "+literal+") (make-transcoder (utf-8-codec) (eol-style none))))"));
        for(String eol:List.of("none","lf","cr","crlf","nel","crnel","ls")) {
            String ending=eol.equals("cr")?"\\r":eol.equals("crlf")?"\\r\\n":eol.equals("nel")?"\\x85;":eol.equals("crnel")?"\\r\\x85;":eol.equals("ls")?"\\x2028;":"\\n";
            assertEquals("#t",eval("(bytevector=? (string->utf8 \"A"+ending+"\\r\\x85;\\x2028;B\") "
                +"(string->bytevector \"A\\n\\r\\x85;\\x2028;B\" (make-transcoder (utf-8-codec) (eol-style "+eol+"))))"));
        }
    }
    @Test void codecDomainsAndEveryProcedureCallShapeRaiseAssertionConditions() {
        List<String> forms=new ArrayList<>(List.of("(make-transcoder #f)","(make-transcoder (utf-8-codec) #f)",
            "(make-transcoder (utf-8-codec) 'wrong)","(make-transcoder (utf-8-codec) 'none #f)",
            "(make-transcoder (utf-8-codec) 'none 'wrong)","(bytevector->string #f (native-transcoder))",
            "(bytevector->string #vu8() #f)","(string->bytevector #f (native-transcoder))","(string->bytevector \"\" #f)"));
        for(String name:List.of("latin-1-codec","utf-8-codec","utf-16-codec","native-eol-style","native-transcoder"))forms.add("("+name+" #f)");
        for(String name:List.of("transcoder-codec","transcoder-eol-style","transcoder-error-handling-mode")) {
            forms.add("("+name+")");forms.add("("+name+" #f)");forms.add("("+name+" (native-transcoder) #f)");
        }
        forms.add("(make-transcoder)");forms.add("(make-transcoder (utf-8-codec) 'none 'replace #f)");
        forms.add("(bytevector->string #vu8())");forms.add("(bytevector->string #vu8() (native-transcoder) #f)");
        forms.add("(string->bytevector \"\")");forms.add("(string->bytevector \"\" (native-transcoder) #f)");
        StringBuilder source=new StringBuilder("(list ");
        for(String form:forms)source.append("(guard (c ((assertion-violation? c) #t)) ").append(form).append(" #f) ");
        assertEquals("("+String.join(" ",java.util.Collections.nCopies(forms.size(),"#t"))+")",eval(source.append(')').toString()));
    }
}
