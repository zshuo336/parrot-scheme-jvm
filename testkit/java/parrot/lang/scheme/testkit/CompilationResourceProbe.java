package parrot.lang.scheme.testkit;

import java.util.*;
import parrot.lang.scheme.*;

public final class CompilationResourceProbe {
    private static void require(boolean value,String message) { if(!value)throw new AssertionError(message); }
    private static Engine engine(long work) {
        return new Engine(text->{},Map.of(),List.of(),new ResourceLimits(8L<<20,1L<<20,1L<<20,work));
    }
    private static void resource(Engine engine,String source,String kind) {
        try { engine.evaluate("compile-resource.ss",source); throw new AssertionError("budget bypassed"); }
        catch(Source.Error caughtProblem) { require(caughtProblem.code.equals("resource")&&caughtProblem.detail.contains(kind),"wrong resource failure"); }
        require(Engine.write(engine.evaluate("reuse.ss","42").value).equals("42"),"engine not reusable");
    }
    public static String[] verify() {
        List<String> checks=new ArrayList<>();
        String prefix="a".repeat(60000);
        try(Engine engine=engine(1000000000)) {
            resource(engine,"(import (prefix (prefix (rnrs) "+prefix+") "+prefix+")) 42","Allocation");
            checks.add("prefix-before-copy-and-reuse");
        }
        try(Engine engine=engine(100000)) {
            resource(engine,"(import (prefix (rnrs) "+"p".repeat(1000)+")) 42","Work");
            checks.add("prefix-work-and-reuse");
            require(Engine.write(engine.evaluate("ordinary.ss","(import (prefix (rnrs) p:)) (p:+ 20 22)").value).equals("42"),"ordinary import changed");
            checks.add("ordinary-prefix-binding");
        }
        StringBuilder source=new StringBuilder("(import (for (rnrs) run expand");
        for(int i=2;i<202;i++)source.append(" (meta ").append(i).append(')');
        source.append(")) 42");
        try(Engine engine=engine(1000000000)) {
            resource(engine,source.toString(),"Allocation"); checks.add("phase-product-before-copy-and-reuse");
        }
        return checks.toArray(new String[0]);
    }
    public static void main(String[] args) { System.out.println("compilation-resource-probe: "+verify().length+" passed"); }
}
