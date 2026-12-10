package parrot.lang.scheme.akka.runtime;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Immutable, bounded codec registry. Registration happens before a runtime starts. */
public final class CodecRegistry {
    private static final int MAX_CODECS = 256;
    private final Map<String, SchemeMessageCodec<?>> codecs;

    public CodecRegistry(Iterable<? extends SchemeMessageCodec<?>> source) {
        Map<String, SchemeMessageCodec<?>> checked = new LinkedHashMap<>();
        for (SchemeMessageCodec<?> codec : source) {
            Objects.requireNonNull(codec, "codec");
            String key = parrot.lang.scheme.akka.SchemeMessage.checkTypeKey(codec.typeKey());
            if (checked.put(key, codec) != null)
                throw new IllegalArgumentException("duplicate codec type key: " + key);
            if (checked.size() > MAX_CODECS)
                throw new IllegalArgumentException("codec registry limit exceeded");
        }
        this.codecs = Map.copyOf(checked);
    }

    public static CodecRegistry empty() { return new CodecRegistry(java.util.List.of()); }

    public Optional<SchemeMessageCodec<?>> find(String typeKey) { return Optional.ofNullable(codecs.get(typeKey)); }
    public int size() { return codecs.size(); }
}
