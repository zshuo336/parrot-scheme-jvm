package parrot.lang.scheme;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HostIOTest {
    private static final String IMPORTS="(import (rnrs)) ";
    private Engine engine(String input,OutputStream output,OutputStream error) {
        return new Engine(new HostIO(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),output,error),Map.of());
    }
    @Test void standardAndCurrentPortsShareHostStreamsAndErrorRemainsSeparate() {
        ByteArrayOutputStream output=new ByteArrayOutputStream(),error=new ByteArrayOutputStream();
        Engine engine=engine("AB",output,error);
        assertEquals("(#\\x41 66 #t #t #f)",engine.evaluate("host",IMPORTS
            + "(define raw (standard-output-port)) (display \"中文\") (put-u8 raw 33) "
            + "(display \"错\" (current-error-port)) (put-u8 (standard-error-port) 33) "
            + "(list (read-char) (get-u8 (standard-input-port)) (binary-port? raw) "
            + "(eq? (port-transcoder (current-output-port)) (native-transcoder)) (port-has-port-position? raw))").value.toString());
        assertEquals("中文!",output.toString(StandardCharsets.UTF_8)); assertEquals("错!",error.toString(StandardCharsets.UTF_8));
    }
    @Test void defaultTextInputNormalizesNewlinesAndSupportsDatumsAndScalars() {
        assertEquals("(\"😀\" (a 1) #t)",engine("😀\r\n(a 1)",new ByteArrayOutputStream(),new ByteArrayOutputStream())
            .evaluate("host",IMPORTS+"(list (get-line (current-input-port)) (read) (eof-object? (read-char)))").value.toString());
    }
    @Test void datumReadConsumesOneEofFromASynchronousHostStream() {
        InputStream input=new InputStream() {
            final int[] events={-1,'(',')',-1,'Z'};
            int index;
            @Override public int read() { return index<events.length ? events[index++] : -1; }
        };
        try(Engine engine=new Engine(new HostIO(input,new ByteArrayOutputStream(),new ByteArrayOutputStream()),Map.of())) {
            assertEquals("(#t #t () #t 90)",engine.evaluate("segments",IMPORTS
                +"(let* ((peek (port-eof? (current-input-port))) (x (read)) (y (read)) (z (read-char)) (v (read-char))) "
                +"(list peek (eof-object? x) y (eof-object? z) (char->integer v)))").value.toString());
        }
    }
    @Test void lookaheadKeepsItsByteWhileOtherHandlesAdvanceTheSource() {
        assertEquals("(65 66 65 #t)",engine("AB",new ByteArrayOutputStream(),new ByteArrayOutputStream())
            .evaluate("host",IMPORTS+"(define a (standard-input-port)) (define b (standard-input-port)) "
                + "(list (lookahead-u8 a) (get-u8 b) (get-u8 a) (eof-object? (get-u8 a)))").value.toString());
    }
    @Test void transcodingTransfersAnyLookedAheadBytesAndInvalidatesOnlyTheOriginalHandle() {
        assertEquals("(#\\x41 #\\x42 #t)",engine("AB",new ByteArrayOutputStream(),new ByteArrayOutputStream())
            .evaluate("host",IMPORTS+"(define raw (standard-input-port)) (define ignored (lookahead-u8 raw)) "
                + "(define text (transcoded-port raw (native-transcoder))) (close-port raw) "
                + "(list (get-char text) (get-char text) (guard (c ((assertion-violation? c) #t)) (get-u8 raw)))").value.toString());
    }
    @Test void closingSchemeHandlesNeverClosesTheBorrowedHostStreams() {
        boolean[] closed=new boolean[3];
        InputStream input=new ByteArrayInputStream(new byte[]{65,66}) { public void close() { closed[0]=true; } };
        OutputStream output=new ByteArrayOutputStream() { public void close() { closed[1]=true; } };
        OutputStream error=new ByteArrayOutputStream() { public void close() { closed[2]=true; } };
        Engine engine=new Engine(new HostIO(input,output,error),Map.of());
        engine.evaluate("close",IMPORTS+"(close-port (current-input-port)) (close-port (current-output-port)) (close-port (standard-error-port))");
        assertArrayEquals(new boolean[3],closed);
        assertEquals("#\\x41",engine.evaluate("next",IMPORTS+"(display \"ok\") (read-char)").value.toString());
        assertArrayEquals(new boolean[3],closed);
    }
    @Test void consumerEmbeddingDecodesBinaryUtf8AcrossWritesAndFinishesPartialSequences() {
        StringBuilder output=new StringBuilder(); Engine engine=new Engine(output::append);
        engine.evaluate("consumer",IMPORTS+"(define p (standard-output-port)) (put-bytevector p #vu8(240 159)) "
            + "(put-bytevector p #vu8(152 128)) (display \"中文\") (put-u8 p 240)");
        assertEquals("😀中文�",output.toString());
        engine.evaluate("next","(display \"A\")"); assertEquals("😀中文�A",output.toString());
    }
    @Test void streamReadFailuresCarryTheRequestedTextualPortAndOriginalCause() {
        InputStream input=new InputStream() { public int read() throws IOException { throw new IOException("offline"); } };
        Engine engine=new Engine(new HostIO(input,OutputStream.nullOutputStream(),OutputStream.nullOutputStream()),Map.of());
        assertEquals("#t",engine.evaluate("failure",IMPORTS+"(guard (c ((i/o-read-error? c) "
            + "(eq? (i/o-error-port c) (current-input-port)))) (read-char))").value.toString());
        Source.Error failure=assertThrows(Source.Error.class,()->engine.evaluate("failure","(read-char)"));
        assertEquals("i/o",failure.code); assertInstanceOf(IOException.class,failure.getCause());
    }
    @Test void streamWriteFailuresCarryTheRequestedTextualOrBinaryPort() {
        OutputStream output=new OutputStream() { public void write(int unit) throws IOException { throw new IOException("offline"); } };
        Engine engine=engine("",output,OutputStream.nullOutputStream());
        assertEquals("(#t #t)",engine.evaluate("failure",IMPORTS+"(define raw (standard-output-port)) "
            + "(list (guard (c ((i/o-write-error? c) (eq? (i/o-error-port c) (current-output-port)))) (display \"x\")) "
            + "(guard (c ((i/o-write-error? c) (eq? (i/o-error-port c) raw))) (put-u8 raw 1)))").value.toString());
    }
    @Test void flushingBothSinksIsAttemptedAndFailuresAreNotLost() {
        int[] calls={0};
        OutputStream output=new OutputStream() {
            public void write(int unit) {}
            public void flush() throws IOException { throw new IOException("output flush failed"); }
        };
        OutputStream error=new OutputStream() {
            public void write(int unit) {}
            public void flush() throws IOException { calls[0]++; throw new IOException("error flush failed"); }
        };
        Source.Error failure=assertThrows(Source.Error.class,()->engine("",output,error).evaluate("finish","42"));
        assertEquals("i/o",failure.code); assertEquals(1,calls[0]); assertEquals(1,failure.getCause().getSuppressed().length);
    }
    @Test void readSomeReturnsAfterReceivingDataWithoutWaitingForEofOrTheNextByte() {
        int[] reads={0};
        InputStream input=new InputStream() {
            public int read() throws IOException {
                if(reads[0]++==0)return 65;
                throw new IOException("A second read would block");
            }
        };
        Engine engine=new Engine(new HostIO(input,OutputStream.nullOutputStream(),OutputStream.nullOutputStream()),Map.of());
        assertEquals("#vu8(65)",engine.evaluate("some",IMPORTS+"(get-bytevector-some (standard-input-port))").value.toString());
        assertEquals(1,reads[0]);
    }
}
