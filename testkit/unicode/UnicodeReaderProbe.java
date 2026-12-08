package parrot.lang.scheme;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** R6RS 4.1 / 4.2.1 lexical expectations from UnicodeData general categories. */
public final class UnicodeReaderProbe {
    private static final List<String> CATEGORIES = List.of(
        "Cn", "Lu", "Ll", "Lt", "Lm", "Lo", "Mn", "Mc", "Me", "Nd", "Nl", "No", "Pc", "Pd", "Ps",
        "Pe", "Pi", "Pf", "Po", "Sm", "Sc", "Sk", "So", "Zs", "Zl", "Zp", "Cc", "Cf", "Cs", "Co");
    private static final int LIMIT = 0x110000;
    private static final int SCALARS = LIMIT - 0x800;

    private static void require(boolean ok, int scalar, String rule) {
        if (!ok) throw new AssertionError(String.format("U+%04X %s", scalar, rule));
    }

    private static boolean readsAsSymbol(String spelling) {
        try {
            List<Datum> result = new Reader("identifier.ss", spelling).readAll();
            if (result.size() != 1 || !(result.get(0).value instanceof Datum.Symbol)) return false;
            return spelling.equals(((Datum.Symbol) result.get(0).value).name);
        } catch (Source.Error failure) {
            if (!failure.code.equals("reader")) throw failure;
            return false;
        }
    }

    private static boolean readsSeparatedIntegers(String separator) {
        try {
            List<Datum> result = new Reader("separator.ss", "(7" + separator + "9)").readAll();
            return result.size() == 1 && result.get(0).toValue(false).toString().equals("(7 9)");
        } catch (Source.Error failure) {
            if (!failure.code.equals("reader")) throw failure;
            return false;
        }
    }

    private static void checkBoundary(int cp, int flags, boolean whitespace) {
        String scalar = new String(Character.toChars(cp));
        require(readsAsSymbol(scalar + "qz") == ((flags & 1) != 0), cp, "initial in source");
        require(readsAsSymbol("q" + scalar + "z") == ((flags & 2) != 0), cp, "subsequent in source");
        require(readsSeparatedIntegers(scalar) == whitespace, cp, "whitespace in source");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected the Unicode scalar oracle");
        int count = 0, boundaries = 0, previousCategory = -1, previousFlags = 0, previousCp = -1;
        boolean previousWhitespace = false;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(Files.newInputStream(Path.of(args[0]))))) {
            if (input.readInt() != 0x50535531 || input.readInt() != SCALARS)
                throw new IllegalArgumentException("Invalid Unicode scalar oracle header");
            int lastBoundary = -1;
            for (int cp = 0; cp < LIMIT; cp++) {
                if (cp >= 0xd800 && cp <= 0xdfff) continue;
                int category = input.readUnsignedByte(), flags = input.readUnsignedShort();
                if (category >= CATEGORIES.size() || (flags & ~511) != 0)
                    throw new IllegalArgumentException("Invalid Unicode scalar oracle record");
                for (int i = 0; i < 4; i++) input.readInt();
                String generalCategory = CATEGORIES.get(category);
                boolean whitespace = (cp >= 9 && cp <= 13) || cp == 0x85 || generalCategory.startsWith("Z");
                boolean delimiter = whitespace || "()[]\";#".indexOf(cp) >= 0;
                boolean intraline = cp == 9 || generalCategory.equals("Zs");
                boolean lineEnding = cp == 10 || cp == 13 || cp == 0x85 || cp == 0x2028;
                require(Reader.space(cp) == whitespace, cp, "whitespace");
                require(Reader.delimiter(cp) == delimiter, cp, "delimiter");
                require(Reader.intraline(cp) == intraline, cp, "intraline whitespace");
                require(Reader.lineEnding(cp) == lineEnding, cp, "line ending");
                if (cp <= 127 || cp != previousCp + 1 || category != previousCategory || flags != previousFlags) {
                    if (previousCp > lastBoundary) {
                        checkBoundary(previousCp, previousFlags, previousWhitespace);
                        boundaries++;
                    }
                    checkBoundary(cp, flags, whitespace);
                    boundaries++;
                    lastBoundary = cp;
                }
                previousCp = cp;
                previousFlags = flags;
                previousCategory = category;
                previousWhitespace = whitespace;
                count++;
            }
            if (lastBoundary != previousCp) {
                checkBoundary(previousCp, previousFlags, previousWhitespace);
                boundaries++;
            }
            if (count != SCALARS || input.read() != -1)
                throw new IllegalArgumentException("Incomplete or trailing Unicode scalar data");
        }
        System.out.printf("reader-scalars=%d class-checks=%d source-scalars=%d source-checks=%d%n",
                          count, 4 * count, boundaries, 3 * boundaries);
    }
}
