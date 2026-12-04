package parrot.lang.scheme.cli;

import parrot.lang.scheme.Reader;
import parrot.lang.scheme.ResourceLimits;

/** Changes indentation only; Reader remains the authority for Scheme syntax. */
public final class SchemeFormatter {
    static final ResourceLimits PARSE_LIMITS = new ResourceLimits(32L << 20, 2L << 20, 0, 20_000_000);
    private SchemeFormatter() {}
    public static String format(String name, String source) {
        Reader.readAll(name, source, PARSE_LIMITS);
        StringBuilder output = new StringBuilder(source.length());
        int depth = 0, block = 0;
        boolean string = false, escaped = false;
        for (int start = 0; start < source.length();) {
            int end = start;
            while (end < source.length() && !lineEnding(source.charAt(end))) end++;
            int body = start;
            while (body < end && (source.charAt(body) == ' ' || source.charAt(body) == '\t')) body++;
            boolean preserve = string || block > 0;
            if (preserve) output.append(source, start, end);
            else if (body < end) {
                int closing = 0;
                while (body + closing < end && (source.charAt(body + closing) == ')' || source.charAt(body + closing) == ']')) closing++;
                output.append("  ".repeat(Math.max(0, depth - closing))).append(source, body, end);
            }
            for (int i = start; i < end; i++) {
                char ch = source.charAt(i), next = i + 1 < end ? source.charAt(i + 1) : 0;
                if (string) {
                    if (escaped) escaped = false;
                    else if (ch == '\\') escaped = true;
                    else if (ch == '"') string = false;
                } else if (block > 0) {
                    if (ch == '#' && next == '|') { block++; i++; }
                    else if (ch == '|' && next == '#') { block--; i++; }
                } else if (ch == ';') break;
                else if (ch == '#' && next == '|') { block++; i++; }
                else if (ch == '"') string = true;
                else if (ch == '#' && next == '\\') {
                    i += 2;
                    while (i + 1 < end && !Character.isWhitespace(source.charAt(i + 1)) && "()[]\";".indexOf(source.charAt(i + 1)) < 0) i++;
                } else if (ch == '(' || ch == '[') depth++;
                else if (ch == ')' || ch == ']') depth--;
            }
            if (end < source.length()) {
                char newline = source.charAt(end++); output.append(newline);
                if (newline == '\r' && end < source.length() && (source.charAt(end) == '\n' || source.charAt(end) == 0x85)) output.append(source.charAt(end++));
                if (string) escaped = false;
            }
            if (output.length() > 1_048_576) throw new IllegalArgumentException("Formatted source exceeds tool size limit");
            start = end;
        }
        String formatted = output.toString();
        Reader.readAll(name, formatted, PARSE_LIMITS);
        return formatted;
    }
    private static boolean lineEnding(char ch) { return ch == '\r' || ch == '\n' || ch == 0x85 || ch == 0x2028; }
}
