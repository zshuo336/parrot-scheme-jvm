package parrot.lang.scheme;

import java.util.ArrayList;
import java.util.List;
import static parrot.lang.scheme.NativeSteps.*;

/** Explicit parser states survive callbacks; completed tokens share Reader validation. */
final class CallbackDatumReader {
    private final Ports.Port port;
    private final Source.Span operation;
    private int bytes,line=1,column=1,previous=-1;
    CallbackDatumReader(Ports.Port port,Source.Span operation) { this.port=port; this.operation=operation; }
    Step next() {
        return skip(0).then(ignored->peek(0).then(cp-> {
            if(unit(cp)>=0)return read(0);
            port.consumePeekedEof();
            return done(Value.EOF);
        }));
    }
    private static int unit(Value value) { return ((Value.Int)value).intValueExact(); }
    private Source.Span span() { return new Source.Span("<input-port>",bytes,bytes,line,column); }
    private Source.Error failure(String message) {
        Value condition=new Value.Condition(List.of(Conditions.simple("&lexical",List.of()),Conditions.simple("&i/o-read",List.of()),
            Conditions.simple("&i/o-port",List.of(port)),Conditions.simple("&message",List.of(new Value.Str(message,false)))));
        return new Source.Error("reader",message,span(),condition);
    }
    private void depth(int depth) {
        if(depth>128)throw new Source.Error("restriction","Datum or comment nesting limit exceeded",span());
    }
    private Step peek(int offset) { return port.peekStep(offset,operation); }
    private Step take() {
        return port.takeStep(operation).then(value-> {
            int cp=unit(value);
            if(cp>=0) {
                bytes+=cp<0x80 ? 1 : cp<0x800 ? 2 : cp<0x10000 ? 3 : 4;
                if(bytes>Ports.LIMIT)throw new Source.Error("restriction","Source exceeds byte limit",span());
                if(Reader.lineEnding(cp)) { if(!(previous=='\r'&&(cp=='\n'||cp==0x85)))line++; column=1; }
                else column++;
                previous=cp;
            }
            return done(value);
        });
    }
    private Step advance(int count) {
        return count==0 ? done(Value.UNSPECIFIED) : take().then(ignored->defer(()->advance(count-1)));
    }
    private Step match(String text,int offset) {
        if(offset==text.length())return done(Value.TRUE);
        return peek(offset).then(value->unit(value)!=text.charAt(offset) ? done(Value.FALSE) : defer(()->match(text,offset+1)));
    }
    private Step skip(int nesting) {
        depth(nesting);
        return peek(0).then(value-> {
            int cp=unit(value);
            if(cp<0)return done(Value.UNSPECIFIED);
            if(Reader.space(cp))return take().then(ignored->defer(()->skip(nesting)));
            if(cp==';')return lineComment().then(ignored->defer(()->skip(nesting)));
            if(cp!='#')return done(Value.UNSPECIFIED);
            return peek(1).then(next-> {
                if(unit(next)==';')return advance(2).then(ignored->read(nesting+1)).then(ignored->defer(()->skip(nesting)));
                if(unit(next)=='|')return advance(2).then(ignored->blockComment(1)).then(ignored->defer(()->skip(nesting)));
                if(unit(next)=='!')return match("#!r6rs",0).then(matches-> {
                    if(matches==Value.FALSE)return done(Value.UNSPECIFIED);
                    return advance(6).then(ignored->defer(()->skip(nesting)));
                });
                return done(Value.UNSPECIFIED);
            });
        });
    }
    private Step lineComment() {
        return peek(0).then(value->unit(value)<0||Reader.lineEnding(unit(value))||unit(value)==0x2029
            ? done(Value.UNSPECIFIED) : take().then(ignored->defer(this::lineComment)));
    }
    private Step blockComment(int nesting) {
        depth(nesting);
        return take().then(value-> {
            int cp=unit(value); if(cp<0)throw failure("Unclosed block comment");
            if(cp!='#'&&cp!='|')return defer(()->blockComment(nesting));
            return peek(0).then(next-> {
                if(cp=='#'&&unit(next)=='|')return take().then(ignored->defer(()->blockComment(nesting+1)));
                if(cp=='|'&&unit(next)=='#')return take().then(ignored->nesting==1 ? done(Value.UNSPECIFIED) : defer(()->blockComment(nesting-1)));
                return defer(()->blockComment(nesting));
            });
        });
    }
    private Step read(int nesting) {
        depth(nesting);
        return skip(nesting).then(ignored->take().then(value-> {
            int cp=unit(value); if(cp<0)throw failure("Expected datum");
            if(cp=='('||cp=='[')return sequence(cp=='(' ? ')' : ']',nesting,new ArrayList<>(),0);
            if(cp==')'||cp==']')throw failure("Unexpected closing bracket");
            if(cp=='\''||cp=='`'||cp==',')return abbreviation(cp,nesting,false);
            if(cp=='"')return string(new StringBuilder("\""),false);
            if(cp=='#')return dispatch(nesting);
            return token(new StringBuilder().appendCodePoint(cp),false,true,cp=='\\');
        }));
    }
    private Step dispatch(int nesting) {
        return peek(0).then(value-> {
            int cp=unit(value);
            if(cp=='\\')return take().then(ignored->take().then(first-> {
                if(unit(first)<0)throw failure("Missing character");
                StringBuilder text=new StringBuilder("#\\").appendCodePoint(unit(first));
                if(Reader.delimiter(unit(first)))return peek(0).then(after-> {
                    if(unit(after)>=0&&!Reader.delimiter(unit(after)))throw failure("Character must be delimited");
                    return done(atom(text));
                });
                return token(text,false,false,false);
            }));
            if(cp=='(')return take().then(ignored->sequence(')',nesting,new ArrayList<>(),1));
            if(cp=='v')return match("vu8(",0).then(matches->matches==Value.TRUE
                ? advance(4).then(ignored->sequence(')',nesting,new ArrayList<>(),2))
                : token(new StringBuilder("#"),true,true,false));
            if(cp=='\''||cp=='`'||cp==',')return take().then(ignored->abbreviation(cp,nesting,true));
            return token(new StringBuilder("#"),true,true,false);
        });
    }
    private Step abbreviation(int cp,int nesting,boolean syntax) {
        String name=syntax ? cp=='\'' ? "syntax" : cp=='`' ? "quasisyntax" : "unsyntax"
            : cp=='\'' ? "quote" : cp=='`' ? "quasiquote" : "unquote";
        if(cp!=',')return read(nesting+1).then(value->done(Value.list(List.of(new Value.Sym(name),value),true)));
        return peek(0).then(next-> {
            if(unit(next)=='@')return take().then(ignored->read(nesting+1)).then(value->done(Value.list(List.of(new Value.Sym(name+"-splicing"),value),true)));
            return read(nesting+1).then(value->done(Value.list(List.of(new Value.Sym(name),value),true)));
        });
    }
    private Step sequence(int closing,int nesting,List<Value> items,int kind) {
        return skip(nesting+1).then(ignored->peek(0).then(value-> {
            int cp=unit(value); if(cp<0)throw failure("Unclosed list");
            if(cp==closing)return take().then(done->NativeSteps.done(sequenceValue(items,Value.NIL,kind)));
            if(cp==')'||cp==']')throw failure("Mismatched brackets");
            if(cp=='.')return peek(1).then(after-> {
                if(unit(after)<0||Reader.delimiter(unit(after))) {
                    if(kind!=0)throw failure("Dot is not allowed in a vector or bytevector");
                    if(items.isEmpty())throw failure("Dot requires preceding element");
                    return take().then(dot->read(nesting+1)).then(tail->skip(nesting+1).then(space->take().then(close-> {
                        if(unit(close)!=closing)throw failure("Expected closing bracket after dotted tail");
                        return done(sequenceValue(items,tail,kind));
                    })));
                }
                return element(closing,nesting,items,kind);
            });
            return element(closing,nesting,items,kind);
        }));
    }
    private Step element(int closing,int nesting,List<Value> items,int kind) {
        return read(nesting+1).then(value-> { items.add(value); return defer(()->sequence(closing,nesting,items,kind)); });
    }
    private Value sequenceValue(List<Value> items,Value tail,int kind) {
        if(kind==1)return new Value.Vec(items,true);
        if(kind==2) {
            byte[] bytes=new byte[ResourceBudget.array(items.size(),1)];
            for(int i=0;i<bytes.length;i++) {
                Value value=items.get(i);
                if(!(value instanceof Value.Int)||((Value.Int)value).value.signum()<0||((Value.Int)value).value.bitLength()>8)
                    throw failure("Bytevector literal requires exact octets");
                bytes[i]=((Value.Int)value).value.byteValue();
            }
            return new Value.Bytes(bytes,true);
        }
        Value result=tail; for(int i=items.size()-1;i>=0;i--)result=new Value.Pair(items.get(i),result,true); return result;
    }
    private Step string(StringBuilder text,boolean escaped) {
        return take().then(value-> {
            int cp=unit(value); if(cp<0)throw failure(escaped ? "Unclosed string escape" : "Unclosed string");
            text.appendCodePoint(cp);
            if(cp=='"'&&!escaped)return done(atom(text));
            if (escaped) {
                if (cp == 'x')
                    return hexEscape(text, new Reader.HexScalar(), false).then(ignored->defer(()->string(text,false)));
                if (Reader.intraline(cp)) return defer(()->stringContinuation(text));
                if (!Reader.lineEnding(cp) && Reader.simpleStringEscape(cp) < 0)
                    throw failure("Unknown string escape");
            }
            return defer(()->string(text,cp=='\\'&&!escaped));
        });
    }
    private Step stringContinuation(StringBuilder text) {
        return take().then(value -> {
            int cp = unit(value);
            if (cp < 0) throw failure("Expected continuation line ending");
            text.appendCodePoint(cp);
            if (Reader.intraline(cp)) return defer(() -> stringContinuation(text));
            if (!Reader.lineEnding(cp)) throw failure("Expected continuation line ending");
            return defer(() -> string(text, false));
        });
    }
    private Step token(StringBuilder text,boolean numericPrefix,boolean escapes,boolean escape) {
        if(Reader.oversizedToken(text))throw new Source.Error("restriction","Token exceeds length limit",span());
        if(escape)return take().then(value-> {
            if(unit(value)!='x')throw failure("Expected inline identifier hex escape");
            text.append('x');
            return hexEscape(text, new Reader.HexScalar(), true).then(ignored->defer(()->token(text,false,escapes,false)));
        });
        return peek(0).then(value-> {
            int cp=unit(value);
            if(cp<0||Reader.delimiter(cp)&&!(cp=='#'&&numericPrefix&&(text.length()&1)==0))return done(atom(text));
            return take().then(next-> {
                text.appendCodePoint(cp);
                boolean prefix=numericPrefix&&((text.length()&1)==0 ? "eEiIbBoOdDxX".indexOf(cp)>=0 : cp=='#');
                return defer(()->token(text,prefix,escapes,cp=='\\'&&escapes));
            });
        });
    }
    private Step hexEscape(StringBuilder text, Reader.HexScalar scalar, boolean identifier) {
        return take().then(value-> {
            int cp=unit(value);
            if(cp<0)throw failure("Unclosed inline hex escape");
            text.appendCodePoint(cp);
            if(identifier && text.length()>65536)throw new Source.Error("restriction","Token exceeds length limit",span());
            if (cp==';') {
                if (!scalar.complete()) throw failure("Invalid Unicode scalar");
                return done(Value.UNSPECIFIED);
            }
            if (!scalar.append(cp)) throw failure("Invalid Unicode escape");
            return defer(()->hexEscape(text,scalar,identifier));
        });
    }
    private Value atom(StringBuilder text) {
        try { return new Reader("<input-token>",text.toString()).readNext().orElseThrow().toValue(true); }
        catch(Source.Error error) {
            if(error.code.equals("reader"))throw failure(error.getMessage());
            throw new Source.Error(error.code,error.getMessage(),span());
        }
    }
}
