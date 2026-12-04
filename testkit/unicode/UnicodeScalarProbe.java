package parrot.lang.scheme;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Compares the candidate against expectations derived from the official UCD, without ICU in the oracle. */
public final class UnicodeScalarProbe {
    private static final String[] CATEGORIES = ("Cn Lu Ll Lt Lm Lo Mn Mc Me Nd Nl No Pc Pd Ps Pe Pi Pf Po Sm Sc Sk So Zs Zl Zp Cc Cf Cs Co").split(" ");
    private static final String[] PREDICATES = {"char-whitespace?", "char-alphabetic?", "char-numeric?",
        "char-upper-case?", "char-lower-case?", "char-title-case?"};
    private static final String[] MAPPINGS = {"char-upcase", "char-downcase", "char-titlecase", "char-foldcase"};
    private static long checks, mismatches;
    private static void check(int cp, String property, Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual)) {
            if (mismatches++ < 32) System.err.println(String.format("U+%06X %s expected=%s actual=%s", cp, property, expected, actual));
        }
    }
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("Expected the official scalar oracle path");
        Map<String, Value.Procedure> bindings = new HashMap<>();
        UnicodeLibrary.install(bindings);
        Source.Span span = new Source.Span("<official-unicode-scalar-audit>", 0, 0, 1, 1);
        int scalars = 0;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(arguments[0]))))) {
            if (input.readInt() != 0x50535531 || input.readInt() != 1_112_064)
                throw new IllegalArgumentException("Invalid Unicode15.1 scalar oracle header");
            for (int cp = 0; cp <= 0x10ffff; cp++) {
                if (cp >= 0xd800 && cp <= 0xdfff) continue;
                int category = input.readUnsignedByte(), flags = input.readUnsignedShort();
                if (category >= CATEGORIES.length || (flags & ~511) != 0)
                    throw new IllegalArgumentException("Invalid Unicode scalar oracle record");
                check(cp, "identifier-initial", (flags & 1) != 0, Reader.initial(cp));
                check(cp, "identifier-subsequent", (flags & 2) != 0, Reader.subsequent(cp));
                check(cp, "reader-whitespace", (flags & 4) != 0, Reader.space(cp));
                List<Value> args = List.of(new Value.Chr(cp));
                for (int i = 0; i < PREDICATES.length; i++) {
                    Value actual = ((Primitives.Native) bindings.get(PREDICATES[i])).call(args, span);
                    check(cp, PREDICATES[i], (flags & (1 << (i + 3))) != 0, actual == Value.TRUE);
                }
                Value.Sym actualCategory = (Value.Sym) ((Primitives.Native) bindings.get("char-general-category")).call(args, span);
                check(cp, "char-general-category", CATEGORIES[category], actualCategory.name);
                for (String mapping : MAPPINGS) {
                    int expected = input.readInt();
                    Value.Chr actual = (Value.Chr) ((Primitives.Native) bindings.get(mapping)).call(args, span);
                    check(cp, mapping, expected, actual.scalar);
                }
                scalars++;
            }
            if (input.read() != -1) throw new IllegalArgumentException("Trailing Unicode scalar oracle data");
        }
        System.out.println("unicode-scalars: " + scalars + " scalars, " + checks + " checks, " + mismatches + " mismatches");
        if (mismatches != 0) System.exit(1);
    }
}
