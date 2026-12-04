package parrot.lang.scheme;

import java.util.IdentityHashMap;

/** Bounded structural inspection for cyclic data; never invokes Scheme accessors. */
final class Inspector {
    private final StringBuilder output=new StringBuilder();
    private final IdentityHashMap<Value,Integer> seen=new IdentityHashMap<>();
    private int nodes;
    static String describe(Value value) { Inspector inspector=new Inspector(); inspector.visit(value,"value",0); return inspector.output.toString(); }
    private void visit(Value value,String label,int depth) {
        if(++nodes>128 || output.length()>32768)return;
        output.append("  ".repeat(depth)).append(label).append(": ");
        Integer existing=seen.get(value);
        if(existing!=null) { output.append("#ref ").append(existing).append('\n'); return; }
        int identity=seen.size()+1; seen.put(value,identity);
        output.append('#').append(identity).append(' ').append(value.getClass().getSimpleName());
        if(depth>=5) { output.append(" ...\n"); return; }
        if(value instanceof Value.Pair) {
            Value.Pair pair=(Value.Pair)value; output.append('\n'); visit(pair.car(),"car",depth+1); visit(pair.cdr(),"cdr",depth+1);
        } else if(value instanceof Value.Vec) {
            Value.Vec vector=(Value.Vec)value; output.append(" length=").append(vector.length()).append('\n');
            for(int i=0;i<Math.min(vector.length(),32);i++)visit(vector.ref(i),"["+i+"]",depth+1);
        } else if(value instanceof Records.Instance) {
            Records.Instance record=(Records.Instance)value;
            output.append(" type=").append(record.type.name.name).append(" opaque=").append(record.type.opaque).append('\n');
            for(int i=0;i<Math.min(record.fields.length,32);i++)visit(record.fields[i],"field["+i+"]",depth+1);
        } else if(value instanceof Hashtables.Table) {
            Hashtables.Table table=(Hashtables.Table)value;
            output.append(" size=").append(table.size).append(" mutable=").append(table.mutable).append(" revision=").append(table.revision).append('\n');
            java.util.List<Value> entries=Hashtables.debugEntries(table,32);
            for(int i=0;i<entries.size();i+=2) {
                visit(entries.get(i),"key["+(i/2)+"]",depth+1);
                visit(entries.get(i+1),"value["+(i/2)+"]",depth+1);
            }
        } else if(value instanceof Ports.Port) {
            Ports.Port port=(Ports.Port)value;
            output.append(" input=").append(port.input).append(" output=").append(port.output)
                .append(" textual=").append(port.textual).append(" closed=").append(port.closed).append('\n');
        } else output.append(' ').append(Debugger.render(value)).append('\n');
    }
}
