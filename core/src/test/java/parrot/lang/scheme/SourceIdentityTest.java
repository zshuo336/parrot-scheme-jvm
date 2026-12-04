package parrot.lang.scheme;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SourceIdentityTest {
    private Source.Identity identity(String name,String text) { return new Reader(name,text).readAll().get(0).span.source.orElseThrow(); }
    @Test void identityUsesTheOriginalUtf8BytesIncludingCommentsAndLineEndings() throws Exception {
        String source="; 中文😀\r\n42";
        Source.Identity identity=identity("program.ss",source);
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
        StringBuilder expected=new StringBuilder(); for(byte octet:digest)expected.append(String.format("%02x",octet&255));
        assertEquals(expected.toString(),identity.sha256); assertEquals(source.getBytes(StandardCharsets.UTF_8).length,identity.utf8Bytes);
        assertEquals("program.ss",identity.name);
        assertNotEquals(identity,identity("program.ss",source.replace("\r\n","\n")));
    }
    @Test void samePathRevisionsAndSameContentsAtDifferentPathsHaveDistinctIdentities() {
        Source.Identity original=identity("same.ss","42"), same=identity("same.ss","42");
        assertEquals(original,same); assertEquals(original.hashCode(),same.hashCode());
        assertNotEquals(original,identity("same.ss","43"));
        assertNotEquals(original,identity("other.ss","42"));
        assertTrue(original.toString().contains(original.sha256));
    }
    @Test void allNestedSpansShareOneImmutableIdentityAndKeepTheirByteOffsets() {
        String source="(a '\"😀\" #(1))";
        Datum root=new Reader("nested.ss",source).readAll().get(0);
        List<Datum> elements=((Datum.Form)root.value).elements;
        Source.Identity identity=root.span.source.orElseThrow();
        assertSame(identity,elements.get(0).span.source.orElseThrow());
        List<Datum> abbreviation=((Datum.Form)elements.get(1).value).elements;
        assertSame(identity,abbreviation.get(0).span.source.orElseThrow());
        assertSame(identity,abbreviation.get(1).span.source.orElseThrow());
        assertEquals(1,elements.get(0).span.startByte); assertEquals(2,elements.get(0).span.endByte);
        assertEquals(source.getBytes(StandardCharsets.UTF_8).length,root.span.endByte);
    }
    @Test void readerCompileAndVmErrorsRetainTheSourceRevisionAfterLaterReads() {
        Source.Error lexical=assertThrows(Source.Error.class,()->new Reader("errors.ss","(").readAll());
        Source.Error compile=assertThrows(Source.Error.class,()->new Engine().evaluate("errors.ss","(if)"));
        Source.Error runtime=assertThrows(Source.Error.class,()->new Engine().evaluate("errors.ss","(car 1)"));
        assertEquals(Source.Identity.text("errors.ss","("),lexical.span.source.orElseThrow());
        assertEquals(Source.Identity.text("errors.ss","(if)"),compile.span.source.orElseThrow());
        assertEquals(Source.Identity.text("errors.ss","(car 1)"),runtime.span.source.orElseThrow());
        identity("errors.ss","99");
        assertEquals(Source.Identity.text("errors.ss","(car 1)"),runtime.span.source.orElseThrow());
        assertEquals("errors.ss:1:1",runtime.span.toString());
    }
    @Test void exportedMacroErrorsIdentifyTheirDefiningLibraryText() {
        String library="(library (bad) (export fail) (import (rnrs)) (define-syntax fail (identifier-syntax (car 1))))";
        Engine engine=new Engine(text->{},Map.of("bad.sls",library));
        Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("client.ss","(import (rnrs) (bad)) fail"));
        assertEquals("bad.sls",failure.span.name);
        assertEquals(Source.Identity.text("bad.sls",library),failure.span.source.orElseThrow());
    }
    @Test void syntheticAndStreamingSpansDoNotInventAContentDigest() {
        assertTrue(new Source.Span("host",0,0,1,1).source.isEmpty());
        Reader stream=new Reader("stream",new Reader.Input() {
            private int offset;
            public int peek(int ahead) { return offset+ahead<1 ? '1' : -1; }
            public int take() { return offset++<1 ? '1' : -1; }
        });
        assertTrue(stream.readNext().orElseThrow().span.source.isEmpty());
        Source.Error invalid=assertThrows(Source.Error.class,()->new Reader("invalid","\ud800"));
        assertTrue(invalid.span.source.isEmpty());
    }
    @Test void sourceRevisionsRetainTheirExactImmutableContentsAndUtf8Slices() {
        String text="; comment\r\n(中 \"😀\" a\\x20;b)";
        Datum root=new Reader("slices.ss",text).readAll().get(0);
        Source.Identity source=root.span.source.orElseThrow();
        assertEquals(text,source.content());
        assertEquals("(中 \"😀\" a\\x20;b)",root.span.text().orElseThrow());
        List<Datum> parts=((Datum.Form)root.value).elements;
        assertEquals("中",source.slice(parts.get(0).span));
        assertEquals("\"😀\"",source.slice(parts.get(1).span));
        assertEquals("a\\x20;b",source.slice(parts.get(2).span));
        assertEquals("",source.slice(new Source.Span(source,source.utf8Bytes,source.utf8Bytes,2,1)));
    }
    @Test void slicesRejectOtherRevisionsInvalidRangesAndPartialUnicodeScalars() {
        Source.Identity source=Source.Identity.text("same.ss","中😀");
        Source.Identity newer=Source.Identity.text("same.ss","中😃");
        assertThrows(IllegalArgumentException.class,()->source.slice(new Source.Span(newer,0,3,1,1)));
        assertThrows(IllegalArgumentException.class,()->source.slice(new Source.Span("same.ss",0,3,1,1)));
        for(int[] range:new int[][]{{-1,0},{0,8},{3,2},{1,3},{0,1},{3,6}})
            assertThrows(IllegalArgumentException.class,()->source.slice(new Source.Span(source,range[0],range[1],1,1)));
        assertEquals("中",source.slice(new Source.Span(source,0,3,1,1)));
        assertEquals("😀",source.slice(new Source.Span(source,3,7,1,2)));
        assertTrue(new Source.Span("stream",0,0,1,1).text().isEmpty());
    }
    @Test void lineLookupAgreesWithEveryR6rsPhysicalLineEndingAndPreservesParagraphSeparators() {
        for(String ending:List.of("\n","\r","\r\n","\u0085","\r\u0085","\u2028")) {
            Source.Identity source=Source.Identity.text("lines.ss","中"+ending+ending+"😀\u2029x"+ending);
            assertEquals("中",source.line(1).orElseThrow());
            assertEquals("",source.line(2).orElseThrow());
            assertEquals("😀\u2029x",source.line(3).orElseThrow());
            assertEquals("",source.line(4).orElseThrow());
            assertTrue(source.line(5).isEmpty());
            assertThrows(IllegalArgumentException.class,()->source.line(0));
        }
        assertEquals("",Source.Identity.text("empty.ss","").line(1).orElseThrow());
        assertTrue(Source.Identity.text("empty.ss","").line(2).isEmpty());
    }
    @Test void errorsFromOldClosuresRetrieveTheOriginalRevisionAfterTheSameNameIsRedefined() {
        String original="(define (f) (car 1)) (define old f)";
        try(Engine engine=new Engine(); Engine.Interaction session=engine.interaction()) {
            session.evaluate("same.ss",original);
            session.evaluate("same.ss","(define (f) 42)");
            Source.Error error=assertThrows(Source.Error.class,()->session.evaluate("same.ss","(old)"));
            assertEquals(original,error.span.source.orElseThrow().content());
            assertEquals("(car 1)",error.span.text().orElseThrow());
            assertEquals("42",session.evaluate("same.ss","(f)").value.toString());
            assertEquals(original,error.span.source.orElseThrow().content());
        }
    }
    @Test void publicIdentityCreationRejectsTextWithoutAValidUtf8Representation() {
        for(String text:List.of("\ud800","\udc00","a\ud800b","\ud800\ud800"))
            assertThrows(IllegalArgumentException.class,()->Source.Identity.text("invalid.ss",text));
    }
}
