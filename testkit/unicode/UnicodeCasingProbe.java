package parrot.lang.scheme;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Full string mappings use independent official data, including expansions and default contexts. */
public final class UnicodeCasingProbe {
    private static final String[] OPERATIONS = {"string-upcase", "string-downcase", "string-titlecase", "string-foldcase"};
    private static long checks, mismatches;
    private static String text(DataInputStream input) throws Exception {
        int length = input.readInt();
        if (length < 0 || length > 4096) throw new IllegalArgumentException("Invalid casing oracle string length");
        byte[] raw = input.readNBytes(length);
        if (raw.length != length) throw new IllegalArgumentException("Truncated casing oracle");
        return new String(raw, StandardCharsets.UTF_8);
    }
    private static void check(Map<String, Value.Procedure> bindings, Source.Span span,
            int operation, String input, String expected, String context) {
        Value.Str actual = (Value.Str) ((Primitives.Native) bindings.get(OPERATIONS[operation]))
            .call(List.of(new Value.Str(input, false)), span);
        checks++;
        if (!expected.equals(actual.text()) && mismatches++ < 32)
            System.err.println(context + " " + OPERATIONS[operation] + " expected=" + Engine.write(new Value.Str(expected, false))
                + " actual=" + Engine.write(actual));
    }
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("Expected full casing oracle");
        Map<String, Value.Procedure> bindings = new HashMap<>();
        UnicodeLibrary.install(bindings);
        Source.Span span = new Source.Span("<official-full-casing-audit>", 0, 0, 1, 1);
        int contexts;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(arguments[0]))))) {
            if (input.readInt() != 0x50534331 || input.readInt() != 1_112_064)
                throw new IllegalArgumentException("Invalid casing oracle header");
            int changes = input.readInt();
            if (changes < 1 || changes > 100_000) throw new IllegalArgumentException("Invalid casing override count");
            Map<Integer, String[]> mappings = new HashMap<>();
            for (int i = 0; i < changes; i++) {
                int cp = input.readInt();
                if (cp < 0 || cp > 0x10ffff || cp >= 0xd800 && cp <= 0xdfff || mappings.containsKey(cp))
                    throw new IllegalArgumentException("Invalid casing override scalar");
                String[] targets = new String[4];
                for (int j = 0; j < 4; j++) targets[j] = text(input);
                mappings.put(cp, targets);
            }
            for (int cp = 0; cp <= 0x10ffff; cp++) {
                if (cp >= 0xd800 && cp <= 0xdfff) continue;
                String scalar = new String(Character.toChars(cp));
                String[] targets = mappings.get(cp);
                for (int operation = 0; operation < 4; operation++)
                    check(bindings, span, operation, scalar, targets == null ? scalar : targets[operation],
                        Integer.toHexString(cp));
            }
            contexts = input.readInt();
            if (contexts < 1 || contexts > 100_000) throw new IllegalArgumentException("Invalid casing context count");
            for (int i = 0; i < contexts; i++) {
                int operation = input.readUnsignedByte();
                if (operation >= 4) throw new IllegalArgumentException("Invalid casing operation");
                String source = text(input), expected = text(input);
                check(bindings, span, operation, source, expected, "context " + i);
            }
            if (input.read() != -1) throw new IllegalArgumentException("Trailing casing oracle bytes");
        }
        System.out.println("unicode-casing: 1112064 singleton strings, " + contexts + " contexts, "
            + checks + " checks, " + mismatches + " mismatches");
        if (mismatches != 0) System.exit(1);
    }
}
