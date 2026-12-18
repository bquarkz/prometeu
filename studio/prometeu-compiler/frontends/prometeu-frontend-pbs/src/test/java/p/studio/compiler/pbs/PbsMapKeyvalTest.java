package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsMapKeyvalTest {
    private DiagnosticSink compile(String source) throws Exception {
        String sdk;
        try (var stream =
                getClass().getResourceAsStream("/game/stdlib/1/sdk/collections/main.pbs")) {
            assertNotNull(stream);
            sdk = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0), sdk + "\n" + source, diagnostics, SourceKind.SDK_INTERFACE);
        return diagnostics;
    }

    private void accepts(String source) throws Exception {
        var diagnostics = compile(source);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
    }

    private void rejects(String source, String code) throws Exception {
        var diagnostics = compile(source);
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().contains(code)),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void keyAndValueApplicationsHaveIndependentRules() throws Exception {
        accepts(
                """
                fn main()->optional int {
                    let a:map<str,optional int>=new map<>();a["a"]=none;
                    let b:map<str,optional int>=new map();b["a"]=some(42);
                    let entry:keyval<str,optional int>=new keyval("a",none);
                    let prior:optional (optional int)=b.put(entry);
                    let detached=new keyval<optional int,optional int>(none,some(42));
                    return detached.value();
                }
                """);
        rejects("fn main(){let m=new map<optional int,int>();}", "MAP_OPTIONAL_KEY");
        rejects("fn main(){let m=new map<(optional int),int>();}", "MAP_OPTIONAL_KEY");
        rejects(
                """
                declare service Policy {}
                implements Identity<optional int> for Policy using p {
                    fn hash(v:optional int)->long{return 0;}fn equals(a:optional int,b:optional int)->bool{return true;}
                }
                fn main(){let m=new map<optional int,int>(Policy);}
                """,
                "MAP_OPTIONAL_KEY");
        rejects("fn main(){let m=new map();}", "GENERIC_CONTEXT");
        rejects("fn main(){let k=new keyval(1,2);}", "GENERIC_CONTEXT");
        rejects("fn main(){let m:map<int,long>=new map<int,int>();}", "GENERIC_TYPE_MISMATCH");
        rejects("fn main(){let m=new map<str,int>();m[0]=42;}", "MAP_KEY_TYPE");
        rejects("fn main(){let m=new map<str,int>();m[\"a\"]=false;}", "ASSIGN_TYPE_MISMATCH");
    }

    @Test
    void strategiesAreNominalAndNeverRequiredForValues() throws Exception {
        accepts(
                """
                declare struct Box<T>(value:T){fn get()->T{return this.value;}}
                fn main(){let m=new map<Box<int>,Box<int>>();m[new Box(20)]=new Box(22);}
                """);
        accepts(
                """
                declare service Policy {}
                implements Identity<(a:int,b:int)> for Policy using p {
                    fn hash(v:(a:int,b:int))->long{return 0;}
                    fn equals(a:(a:int,b:int),b:(a:int,b:int))->bool{return a.a==b.a&&a.b==b.b;}
                }
                fn main(){let m=new map<(a:int,b:int),optional int>(Policy);m[(a:20,b:22)]=none;}
                """);
        accepts("fn main(){let m=new map<int,(a:int,b:int)>();m[1]=(a:20,b:22);}");
        rejects("fn main(){let m=new map<(a:int,b:int),int>();}", "MAP_IDENTITY_REQUIRED");
        rejects("fn main(){let k=new keyval<int,int>(20,22);k.storedKey=42;}", "ACCESS_DENIED");
        rejects(
                "fn main(){let k=new keyval<int,int>(20,22);let hidden=k.storedValue;}",
                "ACCESS_DENIED");
        rejects("fn main(){let m=new map<int,int>();m._at(0);}", "PRIVATE");
        var source =
                "declare struct map<K,V>(pub key:K,pub value:V);fn main(){let m=new map<optional int,optional int>(none,none);}";
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
        assertFalse(diagnostics.hasErrors(), diagnostics.toString());
    }

    @Test
    void reservedMapBindingCannotBeForgedByProjectCode() {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0),
                        "[SdkMap] declare struct map<K,V>(key:K,value:V);",
                        diagnostics);
        assertTrue(diagnostics.hasErrors());
    }
}
