package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReaderTest {
    @Test void spansUseUtf8BytesAndScalarColumns() {
        List<Datum> forms = new Reader("unicode.scm", "\"中😀\" name\r\n42").readAll();
        assertEquals(9, forms.get(0).span.endByte);
        assertEquals(10, forms.get(1).span.startByte);
        assertEquals(6, forms.get(1).span.column);
        assertEquals(2, forms.get(2).span.line);
        assertEquals(1, forms.get(2).span.column);
        assertEquals(BigInteger.valueOf(42), forms.get(2).value);
    }
    @Test void nestedCommentsAndQuoteAreRead() {
        List<Datum> forms = new Reader("comments.scm", ";line\n#| outer #| inner |# |# '(1 #t)").readAll();
        assertEquals(1, forms.size());
        assertEquals("(1 #t)", Engine.write(new Engine().evaluate("quote.scm", "'(1 #t)").value));
    }
    @Test void malformedInputDoesNotGetSilentlyAccepted() {
        for (String text : List.of("(", ")", "\"oops", "#|oops", "(1 . 2 3)", "\"\\q\"", "#unknown")) {
            assertThrows(Source.Error.class, () -> new Reader("bad.scm", text).readAll(), text);
        }
    }
    @Test void rejectsUnpairedSurrogates() {
        assertEquals("reader", assertThrows(Source.Error.class,
            () -> new Reader("bad.scm", "\uD800")).code);
    }
    @Test void limitsDepthAndSourceBytesBeforeStackOverflow() {
        assertEquals("restriction", assertThrows(Source.Error.class,
            () -> new Reader("deep.scm", "(".repeat(140) + "0" + ")".repeat(140)).readAll()).code);
        assertEquals("restriction", assertThrows(Source.Error.class,
            () -> new Reader("large.scm", "中".repeat(400000))).code);
    }
    @Test void readNextPreservesPositionsBetweenDatumsAndReportsEof() {
        Reader reader=new Reader("stream.ss","1\r\n\"中\" #;ignored 2");
        assertEquals(BigInteger.ONE,reader.readNext().orElseThrow().value);
        Datum text=reader.readNext().orElseThrow(); assertEquals(2,text.span.line); assertEquals(3,text.span.startByte);
        assertEquals(BigInteger.valueOf(2),reader.readNext().orElseThrow().value);
        assertTrue(reader.readNext().isEmpty()); assertTrue(reader.readNext().isEmpty());
    }
    @Test void repeatedNumericPrefixesHaveBoundedLinearTokenWork() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),()-> {
            assertEquals("restriction",assertThrows(Source.Error.class,
                ()->new Reader("prefix.ss","#e".repeat(40000)+"1").readAll()).code);
        });
    }
}
