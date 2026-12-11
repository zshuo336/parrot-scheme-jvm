package parrot.lang.scheme;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Alias levels belong to a scope; aliases still point to the original Binding. */
final class ImportScope extends LinkedHashMap<Object,Binding> {
    private static final long serialVersionUID = 1L;
    private static final Set<BigInteger> PHASE_ZERO = Set.of(BigInteger.ZERO);
    private Map<Object,Set<BigInteger>> levels;
    final Set<Compiler.Code> runDependencies = new LinkedHashSet<>(2);

    ImportScope() { ResourceBudget.allocate(192); }

    void include(Object name, Binding binding, Set<BigInteger> imported, Source.Span span) {
        RuntimeChecks.work(1L+imported.size()); ResourceBudget.allocate(128);
        ResourceBudget.array(imported.size(),64);
        Binding previous = putIfAbsent(name,binding);
        if(previous != null && previous != binding)
            throw new Source.Error("library","Conflicting imported identifier: " + name,span);
        if(previous == null) {
            if(!imported.equals(PHASE_ZERO)) {
                if(levels == null) levels = new HashMap<>(4);
                levels.put(name, Set.copyOf(imported));
            }
            return;
        }
        Set<BigInteger> current = (levels != null && levels.containsKey(name)) ? levels.get(name) : PHASE_ZERO;
        if(current.containsAll(imported)) return;
        Set<BigInteger> merged = new LinkedHashSet<>(current.size() + imported.size());
        merged.addAll(current);
        merged.addAll(imported);
        if(levels == null) levels = new HashMap<>(4);
        levels.put(name, Set.copyOf(merged));
    }
    Set<BigInteger> levels(Object name) {
        Set<BigInteger> source = (levels != null && levels.containsKey(name)) ? levels.get(name) : PHASE_ZERO;
        ResourceBudget.array(source.size(),48); return source;
    }
    static ImportScope copy(Map<Object,Binding> bindings) {
        RuntimeChecks.work(bindings.size()); ResourceBudget.array(bindings.size(),64);
        ImportScope copy = new ImportScope(); copy.putAll(bindings);
        if(bindings instanceof ImportScope) {
            ImportScope original = (ImportScope)bindings;
            int levelCount = original.levels == null ? 0 : original.levels.size();
            ResourceBudget.array(levelCount+original.runDependencies.size(),64);
            if(original.levels != null && !original.levels.isEmpty()) {
                copy.levels = new HashMap<>(original.levels.size() * 2);
                original.levels.forEach((name,set) -> {
                    RuntimeChecks.work(set.size()); ResourceBudget.array(set.size(),64);
                    copy.levels.put(name, set);
                });
            }
            copy.runDependencies.addAll(original.runDependencies);
        }
        return copy;
    }
}
