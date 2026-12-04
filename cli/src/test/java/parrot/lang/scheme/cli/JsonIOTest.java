package parrot.lang.scheme.cli;

import java.io.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JsonIOTest {
    private ByteArrayInputStream input(String value) { return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8)); }
    @Test void frameLengthCountsUtf8BytesAndWritesProtocolOnly() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); JsonIO.write(output, JsonIO.parse("{\"x\":\"中\"}"));
        assertEquals("Content-Length: 11\r\n\r\n{\"x\":\"中\"}", output.toString(StandardCharsets.UTF_8));
        assertEquals("中", JsonIO.read(input(output.toString(StandardCharsets.UTF_8))).getAsJsonObject().get("x").getAsString());
    }
    @Test void frameRejectsMissingDuplicateNegativeOversizedAndTruncatedLengths() {
        for (String text : new String[] {"X: 2\r\n\r\n{}", "Content-Length: 2\r\nContent-Length: 2\r\n\r\n{}",
                "Content-Length: -1\r\n\r\n", "Content-Length: 4194305\r\n\r\n", "Content-Length: 2\r\n\r\n{", "Content-Length: 2\r"})
            assertThrows(IOException.class, () -> JsonIO.read(input(text)), text);
        assertThrows(IOException.class, () -> JsonIO.read(input("a".repeat(8193))));
    }
    @Test void jsonRejectsCommentsDuplicatesTrailingInputAndExcessiveNesting() {
        for (String text : new String[] {"{/*x*/\"a\":1}", "{\"a\":1,\"a\":2}", "{}{}", "[1,]", "[".repeat(130) + "0" + "]".repeat(130)})
            assertThrows(IOException.class, () -> JsonIO.parse(text), text);
    }
    @Test void invalidUtf8IsNotSilentlyReplaced() {
        byte[] head = "Content-Length: 1\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] frame = java.util.Arrays.copyOf(head, head.length + 1); frame[head.length] = (byte)0xff;
        assertThrows(JsonIO.ParseFailure.class, () -> JsonIO.read(new ByteArrayInputStream(frame)));
    }
    @Test void nullResultsAndNullRequestIdentifiersRemainInTheWireEnvelope() throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); JsonIO.write(output, JsonIO.parse("{\"id\":null,\"result\":null}"));
        assertEquals("Content-Length: 25\r\n\r\n{\"id\":null,\"result\":null}", output.toString(StandardCharsets.UTF_8));
    }
}
