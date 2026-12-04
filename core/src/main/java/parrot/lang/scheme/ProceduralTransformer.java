package parrot.lang.scheme;

/** Transformer expressions and applications execute on the same bytecode VM as runtime Scheme. */
final class ProceduralTransformer implements Transformer {
    private final Engine.Expansion vm;
    private final Value.Procedure procedure;
    private final boolean variable;
    private final Source.Span source;
    ProceduralTransformer(Datum expression,Compiler.Code definition) {
        source=expression.span;
        Compiler.Code code=new Compiler().compileTransformer(expression,definition);
        Libraries libraries=definition.root().libraries;
        Value value;
        if(libraries==null) {
            vm=new Engine.Expansion(code);
            definition.root().expansionVMs.add(vm);
            value=vm.initialize();
        } else {
            vm=libraries.expansion();
            value=vm.evaluate(code,libraries.unitsFor(code));
        }
        variable=value instanceof SyntaxObjects.VariableTransformer;
        if(variable)value=((SyntaxObjects.VariableTransformer)value).procedure;
        if(!(value instanceof Value.Procedure))throw new Source.Error("syntax","Transformer expression must return a procedure or variable transformer",expression.span);
        procedure=(Value.Procedure)value;
    }
    @Override public Source.Span definition() { return source; }
    @Override public boolean identifierUses() { return true; }
    @Override public Datum expand(Datum input,Compiler.Code use) {
        Object origin=new Object();
        Value output=vm.apply(procedure,new SyntaxObjects.Wrapped(input,use,origin),input.span);
        return SyntaxObjects.expansion(output,origin,use,input.span);
    }
    @Override public Datum assign(Datum input,Compiler.Code use) {
        return variable?expand(input,use):Transformer.super.assign(input,use);
    }
}
