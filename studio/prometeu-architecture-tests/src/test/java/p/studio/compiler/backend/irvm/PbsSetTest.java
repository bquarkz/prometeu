package p.studio.compiler.backend.irvm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.pbs.*;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PbsSetTest {
    static String sdk() throws Exception {
        try(var stream=PbsSetTest.class.getResourceAsStream("/game/stdlib/1/sdk/collections/main.pbs")) {
            assertNotNull(stream);return new String(stream.readAllBytes(),StandardCharsets.UTF_8);
        }
    }

    @Test void optionalMissingDefaultsAndPositionalAccessReject()throws Exception {
        for(var source:new String[]{
                "fn test(){let values=new set<optional int>();}",
                "fn test(){let values=new set<(x:int,y:int)>();}",
                "fn test(){let values=new set<int>();values[0]=42;}",
                "fn test(){let values=new set<int>();values._hash(42);}",
                "fn test(){let values=new set<int>();let hidden=values.buckets;}",
                "fn test(){let values=new set<int>(8);}",
                "fn test(){let values:set<long>=new set<int>();}",
                "fn test(){let values=new set(42);}"}) {
            var diagnostics=DiagnosticSink.empty();var id=new FileId(0);
            var ast=PbsParser.parse(PbsLexer.lex(sdk()+source,id,diagnostics),id,diagnostics,PbsParser.ParseMode.INTERFACE_MODULE);
            new PbsFrontendCompiler().compileParsedFile(id,ast,diagnostics,SourceKind.PROJECT,new p.studio.compiler.source.identifiers.ModuleId(0),
                    p.studio.utilities.structures.ReadOnlyList.empty(),p.studio.compiler.messages.HostAdmissionContext.permissiveDefault(),
                    p.studio.compiler.messages.FESurfaceContext.empty(),new p.studio.compiler.source.tables.NameTable());
            assertTrue(diagnostics.hasErrors(),source);
            if(source.contains("set<optional"))assertTrue(diagnostics.stream().anyMatch(d->d.getCode().equals("E_SEM_GENERIC_SET_OPTIONAL_ELEMENT")));
            if(source.contains("set<(x:"))assertTrue(diagnostics.stream().anyMatch(d->d.getCode().equals("E_SEM_GENERIC_SET_IDENTITY_REQUIRED")));
        }
    }
}
