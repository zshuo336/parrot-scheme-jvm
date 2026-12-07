package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pattern transformer with binding-aware literals and fresh introduced identifiers. */
final class SyntaxRules implements Transformer {
    private final Compiler.Code definition;
    private final Source.Span source;
    private final List<Datum.Symbol> literals = new ArrayList<>();
    private final List<Rule> rules = new ArrayList<>();
    private int work;
    private static final class Introductions extends HashMap<Object,Datum.Symbol> {
        final Datum.Symbol.Introduction mark=new Datum.Symbol.Introduction();
    }
    private static final class Capture {
        final int depth;
        final Map<List<Integer>, Datum> values = new HashMap<>();
        final Map<List<Integer>, Integer> counts = new HashMap<>();
        Capture(int depth) { ResourceBudget.allocate(160); this.depth = depth; }
    }
    private static final class Rule {
        final Datum pattern, template;
        final Map<Object, Capture> variables;
        Rule(Datum pattern, Datum template, Map<Object, Capture> variables) {
            ResourceBudget.allocate(48);
            this.pattern = pattern; this.template = template; this.variables = variables;
        }
    }
    SyntaxRules(Datum transformer, Compiler.Code definition) {
        ResourceBudget.allocate(192);
        source=transformer.span;
        this.definition = definition;
        List<Datum> form = proper(transformer);
        if (form.size() < 2 || !Compiler.coreHead(definition,form.get(0)).equals("syntax-rules")) fail("Expected syntax-rules transformer", transformer);
        for (Datum literal : proper(form.get(1))) {
            Compiler.checkCancelled(definition,literal.span); ResourceBudget.allocate(16);
            if (!(literal.value instanceof Datum.Symbol) || auxiliary(literal, "...") || auxiliary(literal, "_")) fail("Invalid literal identifier", literal);
            Datum.Symbol symbol = (Datum.Symbol) literal.value;
            literals.add(symbol);
        }
        for (int i = 2; i < form.size(); i++) {
            List<Datum> rule = proper(form.get(i));
            if (rule.size() != 2) fail("Expected pattern and template", form.get(i));
            Datum pattern = rule.get(0);
            if (!(pattern.value instanceof Datum.Form) || ((Datum.Form) pattern.value).elements.isEmpty()
                    ||!(((Datum.Form)pattern.value).elements.get(0).value instanceof Datum.Symbol
                        ||((Datum.Form)pattern.value).elements.get(0).value instanceof Datum.Core)) fail("Macro pattern needs a keyword identifier", pattern);
            Datum.Form p = (Datum.Form) pattern.value;
            // The keyword is not a pattern variable, even when it is not named _.
            ResourceBudget.array(p.elements.size(),8);
            List<Datum> parts = new ArrayList<>(p.elements); parts.set(0, new Datum(new Datum.Core("_"), pattern.span));
            pattern = new Datum(new Datum.Form(parts, p.tail), pattern.span);
            Map<Object, Capture> variables = new LinkedHashMap<>(); collect(pattern, 0, variables);
            // All rule templates are syntax-checked, including unused clauses and empty repetitions.
            ResourceBudget.array(variables.size(),112);
            Compiler.Code templateContext = new Compiler.Code(new ArrayList<>(variables.keySet()), definition);
            variables.forEach((key, capture) -> templateContext.patterns.put(key,
                new Compiler.PatternBinding(templateContext, key, capture.depth)));
            new SyntaxTemplate(rule.get(1), templateContext);
            rules.add(new Rule(pattern, rule.get(1), variables));
        }
    }
    @Override public Source.Span definition() { return source; }
    @Override public Datum expand(Datum input, Compiler.Code use) {
        work = 0;
        for (Rule rule : rules) {
            ResourceBudget.array(rule.variables.size(), 64);
            Map<Object, Capture> captures = new LinkedHashMap<>();
            rule.variables.forEach((key, variable) -> captures.put(key, new Capture(variable.depth)));
            if (match(rule.pattern, input, List.of(), captures, use))
                return template(rule.template, List.of(), captures, new Introductions());
        }
        fail("No syntax-rules pattern matched", input); return null;
    }
    private void tick(Datum d) {
        Compiler.checkCancelled(definition,d.span);
        if (++work > 100_000) throw new Source.Error("restriction", "Syntax-rules work limit exceeded", d.span);
    }
    private void collect(Datum pattern, int depth, Map<Object, Capture> variables) {
        tick(pattern);
        if (depth > 128) fail("Pattern nesting limit exceeded", pattern);
        if (auxiliary(pattern,"_")) return;
        if (pattern.value instanceof Datum.Symbol) {
            Datum.Symbol symbol = (Datum.Symbol) pattern.value;
            if (auxiliary(pattern,"...")) fail("Misplaced pattern ellipsis", pattern);
            if (literal(symbol, pattern) != null) return;
            if (variables.put(symbol.boundKey, new Capture(depth)) != null) fail("Repeated pattern variable", pattern);
        } else if (pattern.value instanceof Datum.Form || pattern.value instanceof Datum.Vector) {
            List<Datum> parts = elements(pattern); boolean repeated = false;
            for (int i = 0; i < parts.size(); i++) {
                boolean repeat = i + 1 < parts.size() && auxiliary(parts.get(i + 1), "...");
                if (repeat && repeated) fail("Only one repeated subpattern is permitted in a sequence", pattern);
                collect(parts.get(i), depth + (repeat ? 1 : 0), variables);
                if (repeat) { repeated = true; i++; }
            }
            if (pattern.value instanceof Datum.Form && ((Datum.Form) pattern.value).tail != null)
                collect(((Datum.Form) pattern.value).tail, depth, variables);
        }
    }
    private boolean match(Datum pattern, Datum input, List<Integer> path, Map<Object, Capture> captures, Compiler.Code use) {
        tick(input);
        if (auxiliary(pattern,"_")) return true;
        if (pattern.value instanceof Datum.Symbol) {
            Datum.Symbol symbol = (Datum.Symbol) pattern.value;
            Datum.Symbol literal = literal(symbol, pattern);
            if (literal != null) return input.value instanceof Datum.Symbol
                && Compiler.bindingIdentity(definition, literal).equals(Compiler.bindingIdentity(use, (Datum.Symbol) input.value));
            Capture capture = captures.get(symbol.boundKey);
            ResourceBudget.allocate(64); ResourceBudget.array(path.size(),8);
            capture.values.put(List.copyOf(path), input); return true;
        }
        if (pattern.value instanceof Datum.Form) {
            if (!(input.value instanceof Datum.Form)) return false;
            Datum.Form p = (Datum.Form) pattern.value, in = (Datum.Form) input.value;
            return sequence(p.elements, p.tail, in.elements, in.tail, path, captures, use, input);
        }
        if (pattern.value instanceof Datum.Vector) {
            if (!(input.value instanceof Datum.Vector)) return false;
            return sequence(elements(pattern), null, elements(input), null, path, captures, use, input);
        }
        if (input.value instanceof Datum.Symbol || input.value instanceof Datum.Form || input.value instanceof Datum.Vector) return false;
        return Primitives.equal(Value.fromJava(pattern.value), Value.fromJava(input.value));
    }
    private boolean sequence(List<Datum> pattern, Datum tail, List<Datum> input, Datum inputTail, List<Integer> path,
            Map<Object, Capture> captures, Compiler.Code use, Datum location) {
        int repeat = -1;
        for (int i = 0; i + 1 < pattern.size(); i++) if (auxiliary(pattern.get(i + 1), "...")) { repeat = i; break; }
        if (repeat < 0) {
            if (input.size() < pattern.size()) return false;
            for (int i = 0; i < pattern.size(); i++) if (!match(pattern.get(i), input.get(i), path, captures, use)) return false;
            Datum remainder = remainder(input, pattern.size(), inputTail, location.span);
            return tail == null ? isEmpty(remainder) : match(tail, remainder, path, captures, use);
        }
        int suffix = pattern.size() - repeat - 2;
        if (input.size() < repeat + suffix) return false;
        for (int i = 0; i < repeat; i++) if (!match(pattern.get(i), input.get(i), path, captures, use)) return false;
        int count = input.size() - repeat - suffix;
        setCounts(pattern.get(repeat), path, count, captures);
        for (int i = 0; i < count; i++)
            if (!match(pattern.get(repeat), input.get(repeat + i), extend(path, i), captures, use)) return false;
        for (int i = 0; i < suffix; i++)
            if (!match(pattern.get(repeat + 2 + i), input.get(repeat + count + i), path, captures, use)) return false;
        return tail == null ? inputTail == null
            : match(tail, remainder(input, input.size(), inputTail, location.span), path, captures, use);
    }
    private void setCounts(Datum pattern, List<Integer> path, int count, Map<Object, Capture> captures) {
        tick(pattern);
        if (pattern.value instanceof Datum.Symbol) {
            Capture capture = captures.get(((Datum.Symbol) pattern.value).boundKey);
            if (capture != null) {
                ResourceBudget.allocate(64); ResourceBudget.array(path.size(),8);
                capture.counts.put(List.copyOf(path), count);
            }
        } else if (pattern.value instanceof Datum.Form || pattern.value instanceof Datum.Vector) {
            for (Datum element : elements(pattern)) setCounts(element, path, count, captures);
            if (pattern.value instanceof Datum.Form && ((Datum.Form) pattern.value).tail != null)
                setCounts(((Datum.Form) pattern.value).tail, path, count, captures);
        }
    }
    private Datum template(Datum datum, List<Integer> path, Map<Object, Capture> captures, Introductions introduced) {
        return template(datum, path, captures, introduced, true);
    }
    private Datum template(Datum datum, List<Integer> path, Map<Object, Capture> captures,
            Introductions introduced, boolean ellipses) {
        tick(datum);
        if (path.size() > 128) fail("Template nesting limit exceeded", datum);
        if (datum.value instanceof Datum.Symbol) {
            Datum.Symbol symbol = (Datum.Symbol) datum.value; Capture capture = captures.get(symbol.boundKey);
            if (capture != null) {
                if (path.size() < capture.depth) fail("Pattern variable requires more ellipses", datum);
                Datum value = capture.values.get(path.subList(path.size() - capture.depth, path.size()));
                if (value == null) fail("Missing pattern capture", datum);
                return value;
            }
            if (ellipses && auxiliary(datum,"...")) fail("Misplaced template ellipsis", datum);
            return new Datum(introduced.computeIfAbsent(symbol.key, key -> Datum.Symbol.introduced(symbol, definition,introduced.mark)), datum.span);
        }
        if (datum.value instanceof Datum.Form || datum.value instanceof Datum.Vector) {
            List<Datum> parts = elements(datum), result = new ArrayList<>();
            if (ellipses && datum.value instanceof Datum.Form && !parts.isEmpty() && auxiliary(parts.get(0), "...")) {
                if (parts.size() != 2 || ((Datum.Form) datum.value).tail != null) fail("Ellipsis escape requires one template", datum);
                return template(parts.get(1), path, captures, introduced, false);
            }
            for (int i = 0; i < parts.size(); i++) {
                int repeats = followingEllipses(parts, i, ellipses);
                if (repeats > 0) repeatTemplate(parts.get(i), repeats, path, captures, introduced, result);
                else result.add(template(parts.get(i), path, captures, introduced, ellipses));
                i += repeats;
            }
            if (datum.value instanceof Datum.Vector) return new Datum(new Datum.Vector(result), datum.span);
            Datum tail = ((Datum.Form) datum.value).tail;
            if (tail != null) {
                tail = template(tail, path, captures, introduced, ellipses);
                if (result.isEmpty()) return tail;
            }
            return new Datum(new Datum.Form(result, tail), datum.span);
        }
        return datum;
    }
    private int followingEllipses(List<Datum> parts, int index, boolean enabled) {
        int next = index + 1;
        while (enabled && next < parts.size() && auxiliary(parts.get(next), "...")) next++;
        return next - index - 1;
    }
    private void repeatTemplate(Datum datum, int dimensions, List<Integer> path, Map<Object, Capture> captures,
            Introductions introduced, List<Datum> output) {
        tick(datum);
        if (path.size() > 128) fail("Template nesting limit exceeded", datum);
        if (dimensions == 0) { output.add(template(datum, path, captures, introduced)); return; }
        int count = repetitionCount(datum, path, path.size() + dimensions, true, captures, -1);
        if (count < 0) fail("Template ellipsis has no controlling variable", datum);
        for (int j = 0; j < count; j++) repeatTemplate(datum, dimensions - 1, extend(path, j), captures, introduced, output);
    }
    private int repetitionCount(Datum datum, List<Integer> path, int level, boolean ellipses,
            Map<Object, Capture> captures, int count) {
        tick(datum);
        if (datum.value instanceof Datum.Symbol) {
            Capture capture = captures.get(((Datum.Symbol) datum.value).boundKey);
            if (capture == null) return count;
            int firstDimension = level - capture.depth;
            if (firstDimension >= 0 && firstDimension <= path.size() && path.size() < level) {
                Integer length = capture.counts.get(path.subList(firstDimension, path.size()));
                if (length == null) fail("Missing repetition dimension", datum);
                if (count >= 0 && count != length) fail("Inconsistent template repetition lengths", datum);
                return length;
            }
        } else if (datum.value instanceof Datum.Form || datum.value instanceof Datum.Vector) {
            List<Datum> parts = elements(datum);
            if (ellipses && datum.value instanceof Datum.Form && !parts.isEmpty() && auxiliary(parts.get(0), "..."))
                return repetitionCount(parts.get(1), path, level, false, captures, count);
            for (int i = 0; i < parts.size(); i++) {
                int repeats = followingEllipses(parts, i, ellipses);
                count = repetitionCount(parts.get(i), path, level + repeats, ellipses, captures, count);
                i += repeats;
            }
            if (datum.value instanceof Datum.Form && ((Datum.Form) datum.value).tail != null)
                count = repetitionCount(((Datum.Form) datum.value).tail, path, level, ellipses, captures, count);
        }
        return count;
    }
    private static List<Integer> extend(List<Integer> path, int index) {
        ResourceBudget.array(path.size()+1,16); RuntimeChecks.work(path.size()+1);
        List<Integer> next = new ArrayList<>(path); next.add(index); return next;
    }
    private static Datum remainder(List<Datum> input, int start, Datum tail, Source.Span span) {
        return start == input.size() && tail != null ? tail : new Datum(new Datum.Form(input.subList(start, input.size()), tail), span);
    }
    private static boolean isEmpty(Datum datum) { return datum.value instanceof Datum.Form && ((Datum.Form) datum.value).elements.isEmpty() && ((Datum.Form) datum.value).tail == null; }
    private boolean auxiliary(Datum datum, String name) {
        boolean matches=Compiler.coreHead(definition,datum).equals(name);
        if(matches)Compiler.expansionUse(definition,datum);
        return matches;
    }
    private Datum.Symbol literal(Datum.Symbol symbol, Datum location) {
        // Literal membership uses marks; matching its input later uses lexical binding identity.
        for (Datum.Symbol literal : literals) {
            tick(location);
            if (symbol.name.equals(literal.name) && Datum.Symbol.sameMarks(symbol, literal)) return literal;
        }
        return null;
    }
    private static List<Datum> elements(Datum datum) { return datum.value instanceof Datum.Form ? ((Datum.Form) datum.value).elements : ((Datum.Vector) datum.value).elements; }
    private static List<Datum> proper(Datum datum) {
        if (!(datum.value instanceof Datum.Form) || ((Datum.Form) datum.value).tail != null) fail("Expected proper transformer list", datum);
        return ((Datum.Form) datum.value).elements;
    }
    private static void fail(String message, Datum datum) { throw new Source.Error("syntax", message, datum.span); }
}
