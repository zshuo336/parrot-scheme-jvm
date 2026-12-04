package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Alias levels belong to a scope; aliases still point to the original Binding. */
final class ImportScope extends LinkedHashMap<Object,Binding> {
    private static final long serialVersionUID = 1L;
    final Map<Object,Set<BigInteger>> levels = new LinkedHashMap<>();
    final Set<Compiler.Code> runDependencies = new LinkedHashSet<>();

    ImportScope() { ResourceBudget.allocate(192); }

    void include(Object name, Binding binding, Set<BigInteger> imported, Source.Span span) {
        RuntimeChecks.work(1L+imported.size()); ResourceBudget.allocate(128);
        ResourceBudget.array(imported.size(),64);
        Binding previous = putIfAbsent(name,binding);
        if(previous != null && previous != binding)
            throw new Source.Error("library","Conflicting imported identifier: " + name,span);
        levels.computeIfAbsent(name,unused -> new LinkedHashSet<>()).addAll(imported);
    }
    Set<BigInteger> levels(Object name) {
        Set<BigInteger> source=levels.getOrDefault(name,Set.of(BigInteger.ZERO));
        ResourceBudget.array(source.size(),48); return Set.copyOf(source);
    }
    static ImportScope copy(Map<Object,Binding> bindings) {
        RuntimeChecks.work(bindings.size()); ResourceBudget.array(bindings.size(),64);
        ImportScope copy = new ImportScope(); copy.putAll(bindings);
        if(bindings instanceof ImportScope) {
            ImportScope original = (ImportScope)bindings;
            ResourceBudget.array(original.levels.size()+original.runDependencies.size(),64);
            original.levels.forEach((name,levels) -> {
                RuntimeChecks.work(levels.size()); ResourceBudget.array(levels.size(),64);
                copy.levels.put(name,new LinkedHashSet<>(levels));
            });
            copy.runDependencies.addAll(original.runDependencies);
        }
        return copy;
    }
}
