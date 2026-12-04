package parrot.lang.scheme;

interface Transformer {
    Source.Span definition();
    Datum expand(Datum input, Compiler.Code use);
    default boolean identifierUses() { return false; }
    default Datum assign(Datum input,Compiler.Code use) {
        throw new Source.Error("compile","Cannot assign this syntax binding",input.span);
    }
    static Transformer parse(Datum input,Compiler.Code definition) {
        if(input.value instanceof Datum.Form) {
            java.util.List<Datum> parts=((Datum.Form)input.value).elements;
            if(!parts.isEmpty()) {
                String head=Compiler.coreHead(definition,parts.get(0));
                if(head.equals("identifier-syntax")) {
                    Compiler.expansionUse(definition,parts.get(0));
                    return new IdentifierSyntax(input,definition);
                }
                if(head.equals("syntax-rules")) {
                    Compiler.expansionUse(definition,parts.get(0));
                    return new SyntaxRules(input,definition);
                }
            }
        }
        return new ProceduralTransformer(input,definition);
    }
}
