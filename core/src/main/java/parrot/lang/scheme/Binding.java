package parrot.lang.scheme;

/** Identity is shared by aliases; access permissions belong to the importing scope. */
final class Binding {
    final String name;
    final String primitive;
    final String syntax;
    final Compiler.Code owner;
    Transformer transformer;
    Source.Span assignment;
    RecordSyntax record;

    Binding(String name, String primitive, String syntax, Compiler.Code owner) {
        this.name = name; this.primitive = primitive; this.syntax = syntax; this.owner = owner;
    }
    @Override public String toString() { return name; }
}
