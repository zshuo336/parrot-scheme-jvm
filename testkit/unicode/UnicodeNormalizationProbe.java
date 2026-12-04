package parrot.lang.scheme;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Executes the official normalization invariants against the candidate's actual string primitives. */
public final class UnicodeNormalizationProbe {
    private static final String[] OPERATIONS = {"string-normalize-nfc", "string-normalize-nfd",
        "string-normalize-nfkc", "string-normalize-nfkd"};
    private static final int[][] TARGETS = {{1, 1, 1, 3, 3}, {2, 2, 2, 4, 4},
        {3, 3, 3, 3, 3}, {4, 4, 4, 4, 4}};
    private static long checks, mismatches;
    private static String decode(String column) {
        StringBuilder result = new StringBuilder();
        for (String value : column.trim().split(" +")) {
            if (!value.matches("[0-9A-F]{4,6}")) throw new IllegalArgumentException("Invalid normalization scalar");
            int cp = Integer.parseInt(value, 16);
            if (cp > 0x10ffff || cp >= 0xd800 && cp <= 0xdfff)
                throw new IllegalArgumentException("Normalization scalar out of bounds");
            result.appendCodePoint(cp);
        }
        return result.toString();
    }
    private static void check(Map<String, Value.Procedure> bindings, Source.Span span,
            String operation, String input, String expected, String context) {
        Value.Str actual = (Value.Str) ((Primitives.Native) bindings.get(operation))
            .call(List.of(new Value.Str(input, false)), span);
        checks++;
        if (!expected.equals(actual.text()) && mismatches++ < 32)
            System.err.println(context + " " + operation + " expected=" + Engine.write(new Value.Str(expected, false))
                + " actual=" + Engine.write(actual));
    }
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 2) throw new IllegalArgumentException("Expected NormalizationTest and scalar oracle");
        Map<String, Value.Procedure> bindings = new HashMap<>();
        UnicodeLibrary.install(bindings);
        Source.Span span = new Source.Span("<official-normalization-audit>", 0, 0, 1, 1);
        List<String> lines = Files.readAllLines(Path.of(arguments[0]), StandardCharsets.UTF_8);
        if (!lines.get(0).equals("# NormalizationTest-15.1.0.txt"))
            throw new IllegalArgumentException("Unexpected normalization test version");
        BitSet partOne = new BitSet(0x110000);
        int part = -1, rows = 0, untouched = 0;
        for (int lineNumber = 1; lineNumber <= lines.size(); lineNumber++) {
            String data = lines.get(lineNumber - 1).split("#", 2)[0].trim();
            if (data.isEmpty()) continue;
            if (data.matches("@Part[0-3]")) { part = data.charAt(5) - '0'; continue; }
            String[] fields = data.split(";", -1);
            if (part == -1 || fields.length != 6 || !fields[5].isBlank())
                throw new IllegalArgumentException("Invalid normalization row: " + lineNumber);
            String[] columns = new String[5];
            for (int i = 0; i < 5; i++) columns[i] = decode(fields[i]);
            if (part == 1) {
                if (columns[0].codePointCount(0, columns[0].length()) != 1)
                    throw new IllegalArgumentException("Part1 source is not one scalar");
                partOne.set(columns[0].codePointAt(0));
            }
            for (int operation = 0; operation < 4; operation++)
                for (int column = 0; column < 5; column++)
                    check(bindings, span, OPERATIONS[operation], columns[column], columns[TARGETS[operation][column]],
                        "line " + lineNumber + " column " + (column + 1));
            rows++;
        }
        if (rows == 0 || partOne.isEmpty()) throw new IllegalArgumentException("Missing normalization test rows");
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(arguments[1]))))) {
            if (input.readInt() != 0x50535531 || input.readInt() != 1_112_064)
                throw new IllegalArgumentException("Invalid scalar oracle");
            for (int cp = 0; cp <= 0x10ffff; cp++) {
                if (cp >= 0xd800 && cp <= 0xdfff) continue;
                int category = input.readUnsignedByte();
                input.readUnsignedShort();
                for (int i = 0; i < 4; i++) input.readInt();
                if (category == 0 || partOne.get(cp)) continue;
                String scalar = new String(Character.toChars(cp));
                for (String operation : OPERATIONS)
                    check(bindings, span, operation, scalar, scalar, String.format("U+%06X", cp));
                untouched++;
            }
            if (input.read() != -1) throw new IllegalArgumentException("Trailing scalar oracle bytes");
        }
        System.out.println("unicode-normalization: " + rows + " rows, " + untouched
            + " assigned scalars outside Part1, " + checks + " checks, " + mismatches + " mismatches");
        if (mismatches != 0) System.exit(1);
    }
}
