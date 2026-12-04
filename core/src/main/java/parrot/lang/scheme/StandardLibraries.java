package parrot.lang.scheme;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

final class StandardLibraries {
    private static final Map<String, Map<String, Binding>> LIBRARIES = load();
    private static final Map<List<String>, Map<String, Binding>> IDENTITIES = identities();
    private StandardLibraries() {}

    static Map<String, Binding> find(String name) { return LIBRARIES.get(name); }
    static Map<String, Binding> find(List<String> name) { return IDENTITIES.get(name); }
    private static Map<List<String>, Map<String, Binding>> identities() {
        Map<List<String>, Map<String, Binding>> identities=new LinkedHashMap<>();
        LIBRARIES.forEach((name,exports)->identities.put(List.of(name.split(" ")),exports));
        return Map.copyOf(identities);
    }
    static Map<Object,Binding> reportEnvironment(boolean syntaxOnly) {
        Set<String> syntax=Set.of("quote","lambda","if","set!","begin","cond","and","or","case","let","let*","letrec","do",
            "delay","quasiquote","else","=>","unquote","unquote-splicing","define","define-syntax","let-syntax","letrec-syntax","syntax-rules","...","_");
        String procedures="eqv? eq? equal? number? complex? real? rational? integer? exact? inexact? = < > <= >= zero? positive? negative? odd? even? "
            + "max min + - * / abs quotient remainder modulo gcd lcm numerator denominator floor ceiling truncate round rationalize exp log "
            + "sin cos tan asin acos atan sqrt expt make-rectangular make-polar real-part imag-part magnitude angle exact->inexact inexact->exact "
            + "number->string string->number not boolean? pair? cons car cdr set-car! set-cdr! null? list? list length append reverse list-tail list-ref "
            + "memq memv member assq assv assoc symbol? symbol->string string->symbol char? char=? char<? char>? char<=? char>=? "
            + "char-ci=? char-ci<? char-ci>? char-ci<=? char-ci>=? char-alphabetic? char-numeric? char-whitespace? char-upper-case? char-lower-case? "
            + "char->integer integer->char char-upcase char-downcase string? make-string string string-length string-ref string-set! "
            + "string=? string-ci=? string<? string>? string<=? string>=? string-ci<? string-ci>? string-ci<=? string-ci>=? "
            + "substring string-append string->list list->string string-copy string-fill! vector? make-vector vector vector-length vector-ref vector-set! "
            + "vector->list list->vector vector-fill! procedure? apply map for-each force call-with-current-continuation values call-with-values dynamic-wind "
            + "eval scheme-report-environment null-environment call-with-input-file call-with-output-file input-port? output-port? current-input-port "
            + "current-output-port with-input-from-file with-output-to-file open-input-file open-output-file close-input-port close-output-port "
            + "read read-char peek-char eof-object? write display newline write-char";
        Map<String,Binding> available=new LinkedHashMap<>(find("rnrs"));
        for(String library:List.of("rnrs r5rs","rnrs eval","rnrs mutable-pairs","rnrs mutable-strings"))available.putAll(find(library));
        Map<Object,Binding> result=new LinkedHashMap<>();
        for(String name:syntax)result.put(name,required(available,name));
        if(!syntaxOnly) {
            for(String name:procedures.split(" "))result.put(name,required(available,name));
            available.forEach((name,binding)-> { if(name.matches("c[ad]{2,4}r"))result.put(name,binding); });
        }
        return result;
    }
    private static Binding required(Map<String,Binding> available,String name) {
        Binding binding=available.get(name);
        if(binding==null)throw new IllegalStateException("Missing report environment export: "+name);
        return binding;
    }
    private static Map<String, Map<String, Binding>> load() {
        Properties catalog = new Properties();
        try (InputStream input = StandardLibraries.class.getResourceAsStream("libraries.properties")) {
            if (input == null) throw new IllegalStateException("Missing standard library catalog");
            catalog.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException error) { throw new ExceptionInInitializerError(error); }
        Map<String, Map<String, Binding>> libraries = new LinkedHashMap<>();
        Map<String, Binding> canonical = new LinkedHashMap<>();
        for (String key : catalog.stringPropertyNames()) {
            boolean syntax = key.endsWith(".syntax");
            String name = "rnrs " + key.substring(0, key.lastIndexOf('.')).replace('.', ' ');
            Map<String, Binding> exports = libraries.computeIfAbsent(name, unused -> new LinkedHashMap<>());
            for (String identifier : catalog.getProperty(key).split(" +")) {
                if (identifier.isEmpty()) continue;
                Binding binding = canonical.computeIfAbsent((syntax ? "syntax:" : "value:") + identifier,
                    unused -> new Binding(identifier, syntax ? null : identifier, syntax ? identifier : null, null));
                if (syntax) binding.record = RecordSyntax.builtin(identifier);
                exports.put(identifier, binding);
            }
        }
        Map<String, Binding> composite = new LinkedHashMap<>();
        libraries.forEach((name, exports) -> {
            if (!name.equals("rnrs eval") && !name.equals("rnrs mutable-pairs") && !name.equals("rnrs mutable-strings") && !name.equals("rnrs r5rs"))
                exports.forEach((identifier, binding) -> {
                    Binding old = composite.putIfAbsent(identifier, binding);
                    if (old != null && old != binding) throw new IllegalStateException("Conflicting standard export " + identifier);
                });
        });
        libraries.put("rnrs", composite);
        return libraries;
    }
}
