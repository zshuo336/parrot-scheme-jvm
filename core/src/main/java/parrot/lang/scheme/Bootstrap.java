package parrot.lang.scheme;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

final class Bootstrap {
    static final List<String> EXPORTS = List.of(
        "map", "for-each", "vector-map", "vector-for-each", "string-for-each", "for-all", "exists",
        "fold-left", "fold-right", "filter", "partition", "find", "remp", "remove", "remv", "remq", "memp", "assp", "cons*",
        "list-sort", "vector-sort", "vector-sort!", "record-constructor", "condition-accessor", "force",
        "hashtable-ref", "hashtable-set!", "hashtable-delete!", "hashtable-contains?", "hashtable-update!",
        "call-with-port", "call-with-string-output-port", "call-with-bytevector-output-port",
        "call-with-input-file", "call-with-output-file", "with-input-from-file", "with-output-to-file");
    static final Compiler.Code CODE = compile();
    private Bootstrap() {}
    private static Compiler.Code compile() {
        try (InputStream input = Bootstrap.class.getResourceAsStream("bootstrap.scm")) {
            if (input == null) throw new IllegalStateException("Missing Scheme bootstrap resource");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return new Compiler().compile(new Reader("<stdlib/bootstrap>", new String(bytes.toByteArray(), StandardCharsets.UTF_8)).readAll());
        } catch (IOException error) { throw new ExceptionInInitializerError(error); }
    }
}
