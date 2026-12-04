package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.List;

/** Identifier templates share syntax-rules hygiene and bounded pattern matching. */
final class IdentifierSyntax implements Transformer {
    private final SyntaxRules reference,assignment;
    private final boolean namedReference;
    private final Source.Span source;
    IdentifierSyntax(Datum expression,Compiler.Code definition) {
        source=expression.span;
        List<Datum> parts=proper(expression);
        if(parts.size()==2) {
            namedReference=false;
            reference=rule(expression,List.of(),parts.get(1),definition); assignment=null;
        } else if(parts.size()==3) {
            namedReference=true;
            List<Datum> getter=proper(parts.get(1)),setter=proper(parts.get(2));
            if(getter.size()!=2||!(getter.get(0).value instanceof Datum.Symbol)||setter.size()!=2)
                throw error("Malformed identifier-syntax clauses",expression);
            List<Datum> pattern=proper(setter.get(0));
            if(pattern.size()!=3||!Compiler.coreHead(definition,pattern.get(0)).equals("set!")
                    ||!(pattern.get(1).value instanceof Datum.Symbol))
                throw error("Expected set! identifier and pattern",setter.get(0));
            reference=rule(expression,List.of(getter.get(0)),getter.get(1),definition);
            assignment=rule(expression,List.of(pattern.get(1),pattern.get(2)),setter.get(1),definition);
        } else throw error("Expected one template or reference/assignment clauses",expression);
    }
    public Source.Span definition() { return source; }
    public boolean identifierUses() { return true; }
    public Datum expand(Datum input,Compiler.Code use) {
        Datum keyword=input.value instanceof Datum.Symbol ? input : ((Datum.Form)input.value).elements.get(0);
        Datum template=reference.expand(form(input,namedReference ? List.of(core(input,"_"),keyword) : List.of(core(input,"_"))),use);
        if(input.value instanceof Datum.Symbol)return template;
        Datum.Form application=(Datum.Form)input.value;
        List<Datum> parts=new ArrayList<>(application.elements); parts.set(0,template);
        return new Datum(new Datum.Form(parts,application.tail),input.span);
    }
    public Datum assign(Datum input,Compiler.Code use) {
        if(assignment==null)throw error("Identifier-syntax binding is read-only",input);
        List<Datum> parts=proper(input);
        if(parts.size()!=3)throw error("Malformed identifier assignment",input);
        return assignment.expand(form(input,List.of(core(input,"_"),parts.get(1),parts.get(2))),use);
    }
    private static SyntaxRules rule(Datum origin,List<Datum> patterns,Datum template,Compiler.Code definition) {
        List<Datum> pattern=new ArrayList<>(); pattern.add(core(origin,"_")); pattern.addAll(patterns);
        Datum transformer=form(origin,List.of(core(origin,"syntax-rules"),form(origin,List.of()),
            form(origin,List.of(form(origin,pattern),template))));
        return new SyntaxRules(transformer,definition);
    }
    private static Datum core(Datum origin,String name) { return new Datum(new Datum.Core(name),origin.span); }
    private static Datum form(Datum origin,List<Datum> parts) { return new Datum(new Datum.Form(parts),origin.span); }
    private static List<Datum> proper(Datum datum) {
        if(!(datum.value instanceof Datum.Form)||((Datum.Form)datum.value).tail!=null)throw error("Expected proper syntax list",datum);
        return ((Datum.Form)datum.value).elements;
    }
    private static Source.Error error(String message,Datum datum) { return new Source.Error("compile",message,datum.span); }
}
