import parrot.lang.scheme.Engine;

public final class EmbeddingExample {
    public static void main(String[] args) {
        try(Engine engine=new Engine(System.out::print)) {
            Engine.Result result=engine.evaluate("embedded.ss", "(import (rnrs)) "
                +"(list (+ 40 2) (string-foldcase \"Stra\\xDF;e\") (complex? (sin 1+2i)))");
            System.out.println(Engine.write(result.value));
        }
    }
}
