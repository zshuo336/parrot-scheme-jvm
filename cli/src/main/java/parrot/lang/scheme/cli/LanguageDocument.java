package parrot.lang.scheme.cli;

import com.google.gson.*;
import parrot.lang.scheme.Datum;
import parrot.lang.scheme.Reader;
import parrot.lang.scheme.Source;
import java.util.*;

/** Static lexical index. It never loads libraries or invokes Scheme transformers. */
final class LanguageDocument {
    static final class Binding {
        final String name; final Datum declaration; final boolean syntax;
        Binding(Datum declaration, boolean syntax) {
            this.name = symbol(declaration); this.declaration = declaration; this.syntax = syntax;
        }
    }
    static final class Scope {
        final Scope parent; final Map<String,Binding> bindings = new LinkedHashMap<>();
        final int start, end;
        Scope(Scope parent, int start, int end) { this.parent = parent; this.start = start; this.end = end; }
        Binding find(String name) { Binding local = bindings.get(name); return local != null || parent == null ? local : parent.find(name); }
    }
    static final class Reference {
        final Datum datum; final Binding target;
        Reference(Datum datum, Binding target) { this.datum = datum; this.target = target; }
    }
    final String uri, text, sha256;
    final int version, bytes;
    final List<Integer> lines = new ArrayList<>();
    final List<Scope> scopes = new ArrayList<>();
    final List<Binding> declarations = new ArrayList<>();
    final List<Reference> references = new ArrayList<>();
    final JsonArray diagnostics = new JsonArray();
    int indexedNodes;
    private int[] byteToUtf16;
    LanguageDocument(String uri, int version, String text) {
        this(uri, version, text, 50000);
    }
    LanguageDocument(String uri, int version, String text, int nodeLimit) {
        this.uri = uri; this.version = version; this.text = text;
        lines.add(0);
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\r' || text.charAt(i) == '\n') {
            if (text.charAt(i) == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            lines.add(i + 1);
        }
        String hash = null; int size = 0;
        try {
            Source.Identity identity = Source.Identity.text(uri, text); hash = identity.sha256; size = identity.utf8Bytes;
            byteToUtf16 = new int[size + 1]; int offset = 0;
            for (int i = 0; i < text.length();) {
                int cp = text.codePointAt(i), width = cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
                for (int n = 0; n < width; n++) byteToUtf16[offset++] = i;
                i += Character.charCount(cp);
            }
            byteToUtf16[size] = text.length();
            List<Datum> forms = Reader.readAll(uri, text, SchemeFormatter.PARSE_LIMITS);
            Deque<Datum> pending = new ArrayDeque<>(forms); int count = 0;
            while (!pending.isEmpty() && count <= nodeLimit) {
                Datum node = pending.removeLast(); count++;
                if (node.value instanceof Datum.Form) {
                    Datum.Form form = (Datum.Form)node.value; pending.addAll(form.elements); if (form.tail != null) pending.add(form.tail);
                } else if (node.value instanceof Datum.Vector) pending.addAll(((Datum.Vector)node.value).elements);
            }
            if (count > nodeLimit) diagnostic("tool-index-limit", "Static index node budget exceeded", 0, 0);
            else { indexedNodes = count; Scope root = scope(null, 0, size); body(forms, root); }
        } catch (Source.Error error) {
            diagnostic(error.code, error.getMessage(), byteToUtf16 == null ? 0 : utf16(error.span.startByte),
                byteToUtf16 == null ? 0 : utf16(error.span.endByte));
        } catch (IllegalArgumentException encoding) {
            diagnostic("encoding", encoding.getMessage(), 0, 0);
        }
        sha256 = hash; bytes = size;
        for (JsonElement item : diagnostics) {
            JsonObject data = new JsonObject(); data.addProperty("version", version);
            if (hash != null) data.addProperty("sourceSha256", hash); else data.addProperty("sourceEncodingInvalid", true);
            item.getAsJsonObject().add("data", data);
        }
    }
    private void diagnostic(String code, String message, int start, int end) {
        JsonObject item = new JsonObject(); item.add("range", range(start, end)); item.addProperty("severity", 1);
        item.addProperty("source", "parrot-scheme-jvm-reader"); item.addProperty("code", code); item.addProperty("message", message);
        diagnostics.add(item);
    }
    int utf16(int bytes) { return byteToUtf16[Math.max(0, Math.min(bytes, byteToUtf16.length - 1))]; }
    JsonObject position(int offset) {
        int found = Collections.binarySearch(lines, offset); int line = found >= 0 ? found : -found - 2;
        JsonObject result = new JsonObject(); result.addProperty("line", line); result.addProperty("character", offset - lines.get(line)); return result;
    }
    int offset(int line, int character) {
        if (line < 0 || line >= lines.size() || character < 0) throw new IllegalArgumentException("Position outside document");
        int offset = lines.get(line) + character, end = line + 1 < lines.size() ? lines.get(line + 1) : text.length();
        while (end > lines.get(line) && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r')) end--;
        if (offset > end || (offset > 0 && offset < text.length() && Character.isLowSurrogate(text.charAt(offset))
                && Character.isHighSurrogate(text.charAt(offset - 1)))) throw new IllegalArgumentException("Position splits a scalar or line");
        return offset;
    }
    JsonObject range(int start, int end) {
        JsonObject result = new JsonObject(); result.add("start", position(start)); result.add("end", position(end)); return result;
    }
    JsonObject range(Source.Span span) { return range(utf16(span.startByte), utf16(span.endByte)); }
    Reference reference(int offset) {
        for (Reference reference : references)
            if (utf16(reference.datum.span.startByte) <= offset && offset < utf16(reference.datum.span.endByte)) return reference;
        return null;
    }
    List<Binding> visible(int offset) {
        Scope found = null;
        for (Scope scope : scopes) if (utf16(scope.start) <= offset && offset <= utf16(scope.end)) found = scope;
        Map<String,Binding> result = new LinkedHashMap<>();
        for (Scope at = found; at != null; at = at.parent) at.bindings.forEach(result::putIfAbsent);
        return new ArrayList<>(result.values());
    }
    String prefix(int offset) {
        int start = offset;
        while (start > 0) {
            char c = text.charAt(start - 1);
            if (Character.isWhitespace(c) || "()[]\";'`,".indexOf(c) >= 0) break; start--;
        }
        return text.substring(start, offset);
    }
    private Scope scope(Scope parent, int start, int end) { Scope result = new Scope(parent, start, end); scopes.add(result); return result; }
    private Scope scope(Scope parent, Datum owner) { return scope(parent, owner.span.startByte, owner.span.endByte); }
    private Binding bind(Datum datum, Scope scope, boolean syntax) {
        String name = symbol(datum); if (name == null) return null;
        Binding result = new Binding(datum, syntax); scope.bindings.put(name, result); declarations.add(result);
        references.add(new Reference(datum, result)); return result;
    }
    private void formals(Datum datum, Scope scope) {
        if (symbol(datum) != null) { bind(datum, scope, false); return; }
        Datum.Form form = form(datum); if (form == null) return;
        for (Datum parameter : form.elements) bind(parameter, scope, false);
        if (form.tail != null) bind(form.tail, scope, false);
    }
    private void predefine(List<Datum> forms, Scope scope) {
        for (Datum datum : forms) {
            List<Datum> list = elements(datum); if (list.isEmpty()) continue;
            String head = symbol(list.get(0));
            if ("begin".equals(head)) predefine(list.subList(1, list.size()), scope);
            else if (list.size() > 1 && ("define".equals(head) || "define-syntax".equals(head))) {
                Datum target = list.get(1); List<Datum> signature = elements(target);
                if (!signature.isEmpty()) target = signature.get(0);
                bind(target, scope, "define-syntax".equals(head));
            }
        }
    }
    private void body(List<Datum> forms, Scope scope) { predefine(forms, scope); for (Datum datum : forms) walk(datum, scope); }
    private void walk(Datum datum, Scope scope) {
        String name = symbol(datum);
        if (name != null) { references.add(new Reference(datum, scope.find(name))); return; }
        List<Datum> list = elements(datum); if (list.isEmpty()) return;
        String head = symbol(list.get(0)); Binding keyword = scope.find(head);
        // Locally rebound keywords are ordinary applications; macro operands need expansion to classify safely.
        if (keyword != null && (keyword.syntax || !declarationHead(head))) {
            references.add(new Reference(list.get(0), keyword));
            if (!keyword.syntax) for (int i = 1; i < list.size(); i++) walk(list.get(i), scope);
            return;
        }
        if (head == null) { for (Datum part : list) walk(part, scope); return; }
        switch (head) {
            case "quote": case "syntax": case "syntax-rules": case "import": case "export": return;
            case "quasiquote": case "quasisyntax":
                if (list.size() > 1) template(list.get(1), scope, head.equals("quasisyntax"), 1); return;
            case "library":
                if (list.size() > 4) body(list.subList(4, list.size()), scope(scope, datum)); return;
            case "define": case "define-syntax":
                if (list.size() < 3) return;
                Datum.Form signature = form(list.get(1));
                if (signature != null && !signature.elements.isEmpty()) {
                    Scope local = scope(scope, datum);
                    for (Datum parameter : signature.elements.subList(1, signature.elements.size())) bind(parameter, local, false);
                    if (signature.tail != null) bind(signature.tail, local, false);
                    body(list.subList(2, list.size()), local);
                } else for (Datum part : list.subList(2, list.size())) walk(part, scope);
                return;
            case "lambda":
                if (list.size() > 2) { Scope local = scope(scope, datum); formals(list.get(1), local); body(list.subList(2, list.size()), local); } return;
            case "case-lambda":
                for (Datum clause : list.subList(1, list.size())) {
                    List<Datum> parts = elements(clause); if (parts.size() < 2) continue;
                    Scope local = scope(scope, clause); formals(parts.get(0), local); body(parts.subList(1, parts.size()), local);
                } return;
            case "let": case "let*": case "letrec": case "letrec*": case "let-values": case "let*-values":
            case "let-syntax": case "letrec-syntax":
                bindings(datum, list, scope, head); return;
            case "do": doLoop(datum, list, scope); return;
            case "case":
                if (list.size() > 1) walk(list.get(1), scope);
                for (Datum clause : list.subList(Math.min(2, list.size()), list.size())) {
                    List<Datum> parts = elements(clause);
                    for (int i = 1; i < parts.size(); i++) walk(parts.get(i), scope);
                } return;
            case "guard":
                if (list.size() > 2) {
                    Scope condition = scope(scope, list.get(1)); List<Datum> clauses = elements(list.get(1));
                    if (!clauses.isEmpty()) { bind(clauses.get(0), condition, false); for (int i = 1; i < clauses.size(); i++) walk(clauses.get(i), condition); }
                    body(list.subList(2, list.size()), scope(scope, datum));
                } return;
            case "begin": for (Datum part : list.subList(1, list.size())) walk(part, scope); return;
            case "syntax-case": case "with-syntax": case "identifier-syntax":
            case "define-record-type": case "define-condition-type": case "define-enumeration":
                return; // Binding patterns and generated identifiers require a phase-aware expansion index.
            default: for (Datum part : list) walk(part, scope);
        }
    }
    private static boolean declarationHead(String name) { return "define".equals(name) || "define-syntax".equals(name); }
    private void bindings(Datum owner, List<Datum> list, Scope outer, String kind) {
        if (list.size() < 3) return; int at = 1;
        Datum label = null; if (kind.equals("let") && symbol(list.get(at)) != null) { label = list.get(at++); if (list.size() < 4) return; }
        List<Datum> bindings = elements(list.get(at));
        boolean recursive = kind.startsWith("letrec"), sequential = kind.equals("let*") || kind.equals("let*-values");
        Scope local = scope(outer, recursive ? owner.span.startByte : list.get(at).span.endByte, owner.span.endByte);
        boolean multiple = kind.endsWith("values"), syntax = kind.endsWith("syntax");
        if (label != null) bind(label, local, false);
        if (recursive) for (Datum binding : bindings) {
            List<Datum> pair = elements(binding); if (!pair.isEmpty()) bind(pair.get(0), local, syntax);
        }
        Scope previous = outer;
        for (Datum binding : bindings) {
            List<Datum> pair = elements(binding); if (pair.size() < 2) continue;
            Scope initializer = recursive ? local : sequential ? previous : outer;
            walk(pair.get(1), initializer);
            if (sequential) {
                Scope next = scope(previous, pair.get(1).span.endByte, owner.span.endByte);
                if (multiple) formals(pair.get(0), next); else bind(pair.get(0), next, syntax); previous = next;
            } else if (!recursive) { if (multiple) formals(pair.get(0), local); else bind(pair.get(0), local, syntax); }
        }
        body(list.subList(at + 1, list.size()), sequential ? previous : local);
    }
    private void doLoop(Datum owner, List<Datum> list, Scope outer) {
        if (list.size() < 3) return; Scope local = scope(outer, owner); List<Datum> bindings = elements(list.get(1));
        for (Datum binding : bindings) {
            List<Datum> pair = elements(binding); if (pair.size() > 1) { walk(pair.get(1), outer); bind(pair.get(0), local, false); }
        }
        for (Datum binding : bindings) {
            List<Datum> pair = elements(binding); for (int i = 2; i < pair.size(); i++) walk(pair.get(i), local);
        }
        for (int i = 2; i < list.size(); i++) walk(list.get(i), local);
    }
    private void template(Datum datum, Scope scope, boolean syntax, int depth) {
        List<Datum> parts = elements(datum);
        if (parts.size() == 2) {
            String head = symbol(parts.get(0));
            if ((syntax ? "quasisyntax" : "quasiquote").equals(head)) { template(parts.get(1), scope, syntax, depth + 1); return; }
            if ((syntax ? "unsyntax" : "unquote").equals(head) || (syntax ? "unsyntax-splicing" : "unquote-splicing").equals(head)) {
                if (depth == 1) walk(parts.get(1), scope); else template(parts.get(1), scope, syntax, depth - 1); return;
            }
        }
        for (Datum part : parts) template(part, scope, syntax, depth);
        if (datum.value instanceof Datum.Vector) for (Datum part : ((Datum.Vector)datum.value).elements) template(part, scope, syntax, depth);
        Datum.Form form = form(datum); if (form != null && form.tail != null) template(form.tail, scope, syntax, depth);
    }
    private static String symbol(Datum datum) { return datum.value instanceof Datum.Symbol ? ((Datum.Symbol)datum.value).name : null; }
    private static Datum.Form form(Datum datum) { return datum.value instanceof Datum.Form ? (Datum.Form)datum.value : null; }
    private static List<Datum> elements(Datum datum) { Datum.Form form = form(datum); return form == null ? List.of() : form.elements; }
}
