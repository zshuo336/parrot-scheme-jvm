package parrot.lang.scheme;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Verifies that a {@link Value} contains only pure, acyclic, serializable Scheme data (no
 * procedures, closures, host references, or ports).
 */
public final class DatumVerifier {
    private DatumVerifier() {}

    public static void requirePureData(Value value, int maxDepth, Source.Span span) {
        Set<Object> active = Collections.newSetFromMap(new IdentityHashMap<>());
        check(value, 0, maxDepth, active, span);
    }

    public static boolean isPureData(Value value, int maxDepth) {
        try {
            requirePureData(value, maxDepth, null);
            return true;
        } catch (Source.Error error) {
            return false;
        }
    }

    private static void check(Value value, int depth, int maxDepth, Set<Object> active, Source.Span span) {
        if (depth > maxDepth) {
            throw new Source.Error("security:non-data-result",
                    "Result nesting depth exceeds limit " + maxDepth, span);
        }
        if (value == null || value == Value.NIL || value == Value.UNSPECIFIED
                || value instanceof Value.Bool
                || value instanceof Value.Int
                || value instanceof Value.Rat
                || value instanceof Value.Real
                || value instanceof Value.Cpx
                || value instanceof Value.Chr
                || value instanceof Value.Str
                || value instanceof Value.Sym
                || value instanceof Value.Bytes) {
            return;
        }
        if (value instanceof Value.Pair) {
            if (!active.add(value)) {
                throw new Source.Error("security:non-data-result",
                        "Cyclic pair structure is not allowed in pure data result", span);
            }
            try {
                Value.Pair pair = (Value.Pair) value;
                check(pair.car(), depth + 1, maxDepth, active, span);
                check(pair.cdr(), depth + 1, maxDepth, active, span);
            } finally {
                active.remove(value);
            }
            return;
        }
        if (value instanceof Value.Vec) {
            if (!active.add(value)) {
                throw new Source.Error("security:non-data-result",
                        "Cyclic vector structure is not allowed in pure data result", span);
            }
            try {
                Value.Vec vec = (Value.Vec) value;
                for (int i = 0; i < vec.length(); i++) {
                    check(vec.ref(i), depth + 1, maxDepth, active, span);
                }
            } finally {
                active.remove(value);
            }
            return;
        }
        throw new Source.Error("security:non-data-result",
                "Non-data value of type " + value.getClass().getSimpleName() + " cannot cross restricted boundary", span);
    }
}
