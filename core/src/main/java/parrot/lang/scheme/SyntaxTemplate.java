package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validates ellipsis dimensions at expansion time and constructs syntax in the VM. */
final class SyntaxTemplate {
    final List<Compiler.PatternBinding> bindings=new ArrayList<>();
    private final Map<Compiler.PatternBinding,Integer> slots=new LinkedHashMap<>();
    private final Compiler.Code context;
    private final Node root;
    private int work;
    private static final class Item {
        final Node node;
        final int repetitions;
        Item(Node node,int repetitions) { ResourceBudget.allocate(48); this.node=node; this.repetitions=repetitions; }
    }
    private static final class Node {
        final Datum datum;
        int slot=-1, depth;
        int firstDimension;
        boolean controlsDimension(int dimension) {
            return slot >= 0 && dimension >= firstDimension && dimension < firstDimension + depth;
        }
        boolean variables;
        List<Item> items;
        Node tail;
        Node(Datum datum) { ResourceBudget.allocate(80); this.datum=datum; }
    }
    SyntaxTemplate(Datum template,Compiler.Code context) {
        ResourceBudget.allocate(128);
        this.context=context; root=compile(template,0,true,0);
    }
    private boolean auxiliary(Datum datum,String name) { return Compiler.coreHead(context,datum).equals(name); }
    private Node compile(Datum datum,int level,boolean ellipses,int nesting) {
        Compiler.checkCancelled(context,datum.span);
        if(++work>100_000||nesting>128||level>128)throw new Source.Error("restriction","Syntax template structural limit exceeded",datum.span);
        Node node=new Node(datum);
        if(datum.value instanceof Datum.Symbol) {
            Compiler.PatternBinding binding=Compiler.findPattern(context,(Datum.Symbol)datum.value);
            if(binding!=null) {
                if(level<binding.depth)fail("Pattern variable requires more ellipses",datum);
                Integer slot=slots.get(binding);
                if(slot==null) { ResourceBudget.allocate(96); slot=bindings.size(); slots.put(binding,slot); bindings.add(binding); }
                node.slot=slot; node.depth=binding.depth; node.variables=true;
                // The innermost template ellipses consume the capture's dimensions.
                // Extra outer ellipses repeat the entire capture.
                node.firstDimension = level - binding.depth;
            } else if(ellipses&&auxiliary(datum,"..."))fail("Misplaced syntax template ellipsis",datum);
            return node;
        }
        if(!(datum.value instanceof Datum.Form||datum.value instanceof Datum.Vector))return node;
        List<Datum> parts=SyntaxPattern.elements(datum);
        if(ellipses&&datum.value instanceof Datum.Form&&!parts.isEmpty()&&auxiliary(parts.get(0),"...")) {
            if(parts.size()!=2||((Datum.Form)datum.value).tail!=null)fail("Ellipsis escape requires one template",datum);
            return compile(parts.get(1),level,false,nesting+1);
        }
        node.items=new ArrayList<>();
        ResourceBudget.array(parts.size(),16);
        for(int i=0;i<parts.size();i++) {
            int repetitions=0;
            while(ellipses&&i+repetitions+1<parts.size()&&auxiliary(parts.get(i+repetitions+1),"..."))repetitions++;
            Node child=compile(parts.get(i),level+repetitions,ellipses,nesting+1);
            for(int j=0;j<repetitions;j++)if(!controls(child,level+j))fail("Syntax ellipsis has no controlling pattern variable",parts.get(i));
            node.items.add(new Item(child,repetitions)); node.variables|=child.variables; i+=repetitions;
        }
        if(datum.value instanceof Datum.Form&&((Datum.Form)datum.value).tail!=null) {
            node.tail=compile(((Datum.Form)datum.value).tail,level,ellipses,nesting+1); node.variables|=node.tail.variables;
        }
        if (node.variables && datum.value instanceof Datum.Form && (node.tail == null || !node.tail.variables)) {
            groupLiteralSuffix(node);
        }
        return node;
    }
    // The reader flattens a list spine. Restore its maximal constant cdr so
    // that rendering wraps the whole subtemplate with the definition context.
    private void groupLiteralSuffix(Node list) {
        int end = list.items.size();
        int start = end;
        while (start > 0 && !list.items.get(start - 1).node.variables) start--;
        if (start == end) return;

        Node suffix = new Node(list.datum);
        suffix.items = list.items.subList(start, end);
        suffix.tail = list.tail;
        list.items = list.items.subList(0, start);
        list.tail = suffix;
    }
    private boolean controls(Node node,int level) {
        Compiler.checkCancelled(context,node.datum.span);
        if(node.slot>=0)return node.controlsDimension(level);
        if(node.items!=null)for(Item item:node.items)if(controls(item.node,level))return true;
        return node.tail!=null&&controls(node.tail,level);
    }
    Value render(List<Value> captures,Source.Span span) { return new Render(captures,span).node(root,List.of()); }
    private final class Render {
        final List<Value> captures;
        final Source.Span span;
        final Map<Value,List<Value>> dimensions = new IdentityHashMap<>();
        int work;
        Render(List<Value> captures,Source.Span span) { this.captures=captures; this.span=span; }
        void tick() {
            Compiler.checkCancelled(context,span);
            if(++work>100_000)throw new Source.Error("restriction","Syntax template work limit exceeded",span);
        }
        Value at(Node node,List<Integer> path) {
            Value value=captures.get(node.slot);
            for(int i=node.firstDimension;i<path.size();i++) {
                tick();
                value = dimension(value).get(path.get(i));
            }
            return value;
        }
        // The matcher creates an immutable list for each repetition dimension.
        // Index only those lists visited by this render, never the captured syntax itself.
        List<Value> dimension(Value list) {
            List<Value> indexed = dimensions.get(list);
            if (indexed != null) return indexed;
            ResourceBudget.allocate(96);
            indexed = new ArrayList<>();
            for (Value rest = list; rest instanceof Value.Pair; rest = ((Value.Pair) rest).cdr()) {
                tick();
                ResourceBudget.allocate(16);
                indexed.add(((Value.Pair) rest).car());
            }
            dimensions.put(list, indexed);
            return indexed;
        }
        Value node(Node node,List<Integer> path) {
            tick();
            if(node.slot>=0)return at(node,path);
            if(!node.variables)return new SyntaxObjects.Wrapped(literal(node),context);
            List<Value> parts=new ArrayList<>();
            ResourceBudget.allocate(32);
            for(Item item:node.items)repeat(item.node,item.repetitions,path,parts);
            if(node.datum.value instanceof Datum.Vector)return new Value.Vec(parts,false);
            Value tail=node.tail==null?Value.NIL:node(node.tail,path);
            for(int i=parts.size()-1;i>=0;i--)tail=new Value.Pair(parts.get(i),tail,false);
            return tail;
        }
        Datum literal(Node node) {
            tick();
            if(node.items==null)return node.datum;
            List<Datum> parts=new ArrayList<>();
            for(Item item:node.items)parts.add(literal(item.node));
            return new Datum(node.datum.value instanceof Datum.Vector?new Datum.Vector(parts)
                :new Datum.Form(parts,node.tail==null?null:literal(node.tail)),node.datum.span);
        }
        void repeat(Node node,int dimensions,List<Integer> path,List<Value> result) {
            tick();
            if(dimensions==0) { ResourceBudget.allocate(16); result.add(node(node,path)); return; }
            int count=count(node,path,-1);
            if(count<0)fail("Missing syntax repetition dimension",node.datum);
            for(int i=0;i<count;i++) {
                ResourceBudget.array(path.size()+1,16); RuntimeChecks.work(path.size()+1);
                List<Integer> next=new ArrayList<>(path); next.add(i); repeat(node,dimensions-1,next,result);
            }
        }
        int count(Node node,List<Integer> path,int count) {
            tick();
            if(node.controlsDimension(path.size())) {
                int length = dimension(at(node,path)).size();
                if(count>=0&&count!=length)fail("Inconsistent syntax repetition lengths",node.datum);
                return length;
            }
            if(node.items!=null)for(Item item:node.items)count=count(item.node,path,count);
            return node.tail==null?count:count(node.tail,path,count);
        }
    }
    private static void fail(String message,Datum datum) { throw new Source.Error("syntax",message,datum.span); }
}
