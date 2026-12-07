package parrot.lang.scheme;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StandardExportTest {
    @Test void ioLibrariesShareSectionEightConditionBindings() {
        Map<String, Binding> ports = StandardLibraries.find("rnrs io ports");
        for (String library : Set.of("rnrs io simple", "rnrs files")) {
            Map<String, Binding> exports = StandardLibraries.find(library);
            for (String name : ports.keySet()) {
                if (!(name.startsWith("&i/o") || name.startsWith("i/o-") || name.startsWith("make-i/o-"))) {
                    continue;
                }
                if (name.contains("encoding") || name.contains("decoding")) {
                    assertFalse(exports.containsKey(name), library + " " + name);
                } else {
                    assertSame(ports.get(name), exports.get(name), library + " " + name);
                }
            }
        }
    }

    @Test void everyStandardValueExportResolvesOrAppearsInTheExplicitMissingSet() throws Exception {
        Properties properties=new Properties();
        try(InputStreamReader input=new InputStreamReader(StandardLibraries.class.getResourceAsStream("libraries.properties"),StandardCharsets.UTF_8)) {
            properties.load(input);
        }
        Map<String,String> sourceByName=new TreeMap<>();
        for(String key:properties.stringPropertyNames())if(key.endsWith(".values")) {
            String library="rnrs "+key.substring(0,key.length()-7).replace('.',' ');
            for(String name:properties.getProperty(key).split(" +"))if(!name.isEmpty())sourceByName.putIfAbsent(name,
                "(import (only ("+library+") "+name+")) "+name);
        }
        Set<String> missing=new TreeSet<>();
        Engine engine=new Engine();
        for(Map.Entry<String,String> entry:sourceByName.entrySet()) {
            try { assertTrue(engine.evaluate("export.ss",entry.getValue()).value instanceof Value.Procedure,entry.getKey()); }
            catch(Source.Error failure) {
                assertEquals("unsupported",failure.code,entry.getKey()+": "+failure.getMessage()); missing.add(entry.getKey());
            }
        }
        Set<String> expected=Set.of();
        assertEquals(new TreeSet<>(expected),missing,"Standard value exports changed; verify implementations and update the documented gaps");
    }
}
