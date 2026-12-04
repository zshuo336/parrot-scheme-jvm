package parrot.lang.scheme;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Expected title mappings use official word boundaries independently of ICU. */
public final class UnicodeWordsProbe {
    private static final String[] OPERATIONS = {"string-upcase", "string-downcase", "string-titlecase", "string-foldcase"};
    private static String text(DataInputStream input) throws Exception {
        int length = input.readInt();
        if (length < 0 || length > 4096) throw new IllegalArgumentException("Invalid word oracle length");
        byte[] raw = input.readNBytes(length);
        if (raw.length != length) throw new IllegalArgumentException("Truncated word oracle");
        return new String(raw, StandardCharsets.UTF_8);
    }
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("Expected word oracle");
        Map<String, Value.Procedure> bindings = new HashMap<>();
        UnicodeLibrary.install(bindings);
        Source.Span span = new Source.Span("<official-word-audit>", 0, 0, 1, 1);
        int count, mismatches = 0;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(arguments[0]))))) {
            if (input.readInt() != 0x50535731) throw new IllegalArgumentException("Invalid word oracle header");
            count = input.readInt();
            if (count < 1 || count > 100_000) throw new IllegalArgumentException("Invalid word oracle count");
            for (int i = 0; i < count; i++) {
                int line = input.readInt(), operation = input.readUnsignedByte();
                if (line < 1 || operation >= 4) throw new IllegalArgumentException("Invalid word case");
                String source = text(input), expected = text(input);
                Value.Str actual = (Value.Str) ((Primitives.Native) bindings.get(OPERATIONS[operation]))
                    .call(List.of(new Value.Str(source, false)), span);
                if (!expected.equals(actual.text()) && mismatches++ < 32)
                    System.err.println("line=" + line + " " + OPERATIONS[operation] + " source="
                        + Engine.write(new Value.Str(source, false)) + " expected="
                        + Engine.write(new Value.Str(expected, false)) + " actual=" + Engine.write(actual));
            }
            if (input.read() != -1) throw new IllegalArgumentException("Trailing word oracle bytes");
        }
        System.out.println("unicode-words: " + count + " checks, " + mismatches + " mismatches");
        if (mismatches != 0) System.exit(1);
    }
}
