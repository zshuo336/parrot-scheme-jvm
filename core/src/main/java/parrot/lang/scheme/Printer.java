package parrot.lang.scheme;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;

public final class Printer {
    static final class LimitExceeded extends IllegalArgumentException {
        LimitExceeded(String message) { super(message); }
    }
    private interface Work {}
    private static final class Text implements Work {
        final String text; Text(String text) { ResourceBudget.allocate(32); this.text = text; }
    }
    private static final class Item implements Work {
        final Value value; final boolean tail;
        Item(Value value, boolean tail) { ResourceBudget.allocate(32); this.value = value; this.tail = tail; }
    }
    private static final class Leave implements Work {
        final Value value; Leave(Value value) { ResourceBudget.allocate(32); this.value = value; }
    }
    public static String render(Value value, boolean display) {
        StringBuilder out = new StringBuilder();
        Deque<Work> work = new ArrayDeque<>(); work.push(new Item(value, false));
        IdentityHashMap<Value, Boolean> active = new IdentityHashMap<>();
        int steps = 0;
        while (!work.isEmpty()) {
            ResourceBudget.allocate(32);
            RuntimeChecks.check();
            if (++steps > 4_194_304 || out.length() > 1_048_576)
                throw new LimitExceeded("Printed value exceeds resource limit");
            Work next = work.pop();
            if (next instanceof Text) { out.append(((Text) next).text); continue; }
            if (next instanceof Leave) { active.remove(((Leave) next).value); continue; }
            Item item = (Item) next; Value v = item.value;
            if (item.tail && v == Value.NIL) continue;
            if (v instanceof Value.Pair) {
                if (active.put(v, true) != null) throw new IllegalArgumentException("Cannot print cyclic datum without graph extensions");
                Value.Pair p = (Value.Pair) v;
                if (item.tail) out.append(' '); else { out.append('('); work.push(new Text(")")); }
                work.push(new Leave(v)); work.push(new Item(p.cdr(), true)); work.push(new Item(p.car(), false));
            } else {
                if (item.tail) out.append(" . ");
                if (v == Value.NIL || v == Value.UNSPECIFIED || v == Value.EOF) out.append(Value.marker(v));
                else if (v instanceof Value.Bool) out.append(v == Value.TRUE ? "#t" : "#f");
                else if (v instanceof Value.Int) out.append(((Value.Int) v).value);
                else if (v instanceof Value.Rat) {
                    Value.Rat r = (Value.Rat) v; out.append(r.numerator).append('/').append(r.denominator);
                } else if (v instanceof Value.Real) {
                    out.append(NumberSyntax.formatReal(((Value.Real) v).value));
                } else if (v instanceof Value.Cpx) {
                    Value.Cpx number = (Value.Cpx)v; String imaginary = render(number.imaginary,false);
                    out.append(render(number.real,false));
                    if (!imaginary.startsWith("+") && !imaginary.startsWith("-")) out.append('+');
                    out.append(imaginary).append('i');
                } else if (v instanceof Value.Sym) out.append(symbol(((Value.Sym) v).name));
                else if (v instanceof Value.Chr) {
                    int cp = ((Value.Chr) v).scalar;
                    if (display) out.appendCodePoint(cp); else out.append("#\\x").append(Integer.toHexString(cp));
                } else if (v instanceof Value.Str) {
                    String text = ((Value.Str) v).text();
                    if (display) out.append(text);
                    else {
                        out.append('"');
                        for (int i = 0; i < text.length();) {
                            int cp = text.codePointAt(i);
                            i += Character.charCount(cp);
                            ResourceBudget.allocate(24);
                            RuntimeChecks.check();
                            if (cp == '"' || cp == '\\') out.append('\\').appendCodePoint(cp);
                            else if (cp == '\n') out.append("\\n");
                            else if (cp == '\r') out.append("\\r");
                            else if (cp == '\t') out.append("\\t");
                            else if (Character.isISOControl(cp) || Reader.lineEnding(cp)) out.append("\\x").append(Integer.toHexString(cp)).append(';');
                            else out.appendCodePoint(cp);
                        }
                        out.append('"');
                    }
                } else if (v instanceof Value.Vec) {
                    if (active.put(v, true) != null) throw new IllegalArgumentException("Cannot print cyclic vector");
                    Value.Vec vector = (Value.Vec) v; out.append("#(");
                    work.push(new Leave(v)); work.push(new Text(")"));
                    for (int i = vector.length() - 1; i >= 0; i--) {
                        work.push(new Item(vector.ref(i), false)); if (i > 0) work.push(new Text(" "));
                    }
                } else if (v instanceof Value.Bytes) {
                    Value.Bytes bytes = (Value.Bytes) v; out.append("#vu8(");
                    for (int i = 0; i < bytes.length(); i++) { ResourceBudget.allocate(16); if (i > 0) out.append(' '); out.append(bytes.ref(i)); }
                    out.append(')');
                } else if (v instanceof Value.HostReference) out.append("#<host:").append(((Value.HostReference) v).typeName()).append('>');
                else if (v instanceof Value.Procedure) out.append("#<procedure>");
                else if (v instanceof Value.Condition) out.append("#<condition>");
                else if (v instanceof Records.Type) out.append("#<record-type>");
                else if (v instanceof Records.Constructor) out.append("#<record-constructor-descriptor>");
                else if (v instanceof Records.Instance) out.append("#<record>");
                else if (v instanceof Enumerations.SetValue) out.append("#<enum-set>");
                else if (v instanceof LazyPromises.Promise) out.append("#<promise>");
                else if (v instanceof Hashtables.Table) out.append("#<hashtable>");
                else if (v instanceof Ports.Port) out.append("#<port>");
                else if (v instanceof CustomPorts.Position) out.append("#<custom-port-position>");
                else if (v instanceof TextCodecs.Codec) out.append("#<codec>");
                else if (v instanceof TextCodecs.Transcoder) out.append("#<transcoder>");
                else if (v instanceof DynamicEval.Environment) out.append("#<environment>");
                else if (v instanceof SyntaxObjects.Wrapped) out.append("#<syntax>");
                else if (v instanceof SyntaxObjects.VariableTransformer) out.append("#<variable-transformer>");
                else throw new IllegalArgumentException("Unknown Scheme value");
            }
        }
        if (out.length() > 1_048_576) throw new LimitExceeded("Printed value exceeds output limit");
        return out.toString();
    }
    private static String symbol(String name) {
        if (name.isEmpty()) throw new IllegalArgumentException("Empty symbol has no R6RS external representation");
        if (name.equals("+") || name.equals("-") || name.equals("...")) return name;
        StringBuilder escaped = null;
        int start = 0;
        for (int i = 0; i < name.length();) {
            RuntimeChecks.check();
            int cp = name.codePointAt(i);
            boolean literal = i == 0 ? Reader.initial(cp) || name.startsWith("->") : Reader.subsequent(cp);
            if (!literal) {
                if (escaped == null) escaped = new StringBuilder(name.length());
                escaped.append(name, start, i).append("\\x").append(Integer.toHexString(cp)).append(';');
                start = i + Character.charCount(cp);
            }
            i += Character.charCount(cp);
        }
        return escaped == null ? name : escaped.append(name, start, name.length()).toString();
    }
}
