package p.studio.compiler.backend.registry;

import org.junit.jupiter.api.Test;
import p.studio.compiler.backend.bytecode.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.*;
import p.studio.utilities.structures.ReadOnlyList;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PbxRegistryConformanceTest {
    private static byte[] instructions(int[]... instructions) {
        var out=new java.io.ByteArrayOutputStream();
        for(var instruction:instructions) {
            out.write(instruction[0]);out.write(instruction[0]>>>8);
            for(int n=1;n<instruction.length;n++)for(int b=0;b<4;b++)out.write(instruction[n]>>>(8*b));
        }
        return out.toByteArray();
    }
    private static int[] op(int... values) { return values; }
    private static final BytecodePreloadVerifierService VERIFIER = new BytecodePreloadVerifierService();
    private static IRRegistry registry(int builtin) {
        return new IRRegistry(ReadOnlyList.from(new TypeDeclaration(TypeRef.builtin(builtin), null, new Builtin(builtin))), null);
    }
    private static byte[] hex(String value) { return HexFormat.of().parseHex(value.replaceAll("\\s", "")); }
    private static BytecodeModule module(IRRegistry registry, byte[] code, int parameters, int results, int max, FunctionMetadata metadata) {
        return new BytecodeModule(0, null, ReadOnlyList.from(new BytecodeModule.FunctionMeta(0, code.length, parameters, 0, results, max, metadata)), code, null, null, null, registry);
    }
    private static BytecodeModule emptyFunction(byte[] code, int max) {
        return module(registry(0x13), code, 0, 0, max, FunctionMetadata.empty());
    }
    private static void fixture(String name, BytecodeModule module) throws Exception {
        Path directory=Path.of("build/registry-conformance"); Files.createDirectories(directory);
        Files.write(directory.resolve(name+".pbx"), module.serialize());
    }
    private static byte[] section(byte[] bytes, int kind) {
        var b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<b.getInt(8);i++) {int at=32+12*i; if(b.getInt(at)==kind)return Arrays.copyOfRange(bytes,b.getInt(at+4),b.getInt(at+4)+b.getInt(at+8));}
        throw new AssertionError("missing section "+kind);
    }
    @Test void matchesIndependent194ByteOracle() throws Exception {
        var module=emptyFunction(hex("01 00"),0);
        String source=Files.readString(Path.of("src/test/resources/registry/minimal-runtime-v0.hex"));
        byte[] expected=hex(source.substring(source.indexOf('\n')+1));
        assertEquals(194, expected.length);
        assertArrayEquals(expected,module.serialize());
        VERIFIER.verify(module);fixture("minimal",module);
    }
    @Test void vec2SignatureHasLogicalArityAndNoWireWidthCaches() throws Exception {
        var type=TypeRef.builtin(2);
        var metadata=FunctionMetadata.ordinary(new Signature(ReadOnlyList.from(new NamedType(type,null)),ReadOnlyList.from(type)));
        var module=module(registry(2),hex("42 00 00 00 00 00 42 00 01 00 00 00 51 00"),2,2,2,metadata);
        assertArrayEquals(hex("01 00 00 00 00 00 01 00 00 00 00 00 00 00 00 01 00 00 00 00 00 00 00 00 00 00 00 0e 00 00 00 00 00 00 00 02 00 00 00"),section(module.serialize(),1));
        VERIFIER.verify(module);fixture("vec2-signature",module);
        assertThrows(BytecodeMarshalingException.class,()->module(registry(2),module.code(),1,1,2,metadata).serialize());
    }
    @Test void absoluteJumpToFunctionEndAndUnreachableOperands() throws Exception {
        var module=emptyFunction(hex("02 00 08 00 00 00 00 00"),0);
        VERIFIER.verify(module);fixture("jump-end",module);
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(emptyFunction(hex("02 00 03 00 00 00 01 00"),0)));
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(emptyFunction(hex("01 00 50 00 ff ff ff ff"),0)));
        for(int op:new int[]{0x54,0x55,0x56,0x70})assertThrows(RuntimeException.class,()->VERIFIER.verify(emptyFunction(new byte[]{1,0,(byte)op,0,0,0,0,0},0)));
    }
    @Test void retiredStorageOpcodesRejectEvenAfterHaltAndDataBytesRemainData() throws Exception {
        for(int opcode:new int[]{0xa7,0xa8,0xaa,0xab}) {
            var retired=emptyFunction(instructions(op(1),op(opcode,0,0,0,0)),0);
            assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(retired));
            fixture("retired-storage-"+Integer.toHexString(opcode),retired);
            // The same value inside an Int32 immediate is not an instruction.
            var data=emptyFunction(instructions(op(0x17,opcode),op(0x11),op(1)),1);
            VERIFIER.verify(data);fixture("storage-immediate-"+Integer.toHexString(opcode),data);
        }
    }
    @Test void literalZeroAndExactReturnHeight() {
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(emptyFunction(hex("17 00 00 00 00 00 11 00 51 00"),0)));
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(emptyFunction(hex("17 00 00 00 00 00 51 00"),1)));
        assertDoesNotThrow(()->VERIFIER.verify(emptyFunction(hex("17 00 00 00 00 00 11 00 51 00"),1)));
    }
    @Test void nonfiniteUnreachableImmediateAndConstantReject() {
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(emptyFunction(hex("01 00 15 00 00 00 00 00 00 00 f0 7f"),0)));
        var m=emptyFunction(hex("01 00"),0);
        var bad=new BytecodeModule(0,ReadOnlyList.from(new BytecodeModule.Float64Constant(Double.NaN)),m.functions(),m.code(),null,null,null,m.registry());
        assertThrows(BytecodeMarshalingException.class,bad::serialize);
    }
    @Test void signatureNamesAreIndependentFromDebugAndStrictUtf8() {
        var metadata=new FunctionMetadata(Signature.empty(),null,Role.NONE,"");
        var module=module(registry(0x13),hex("01 00"),0,0,0,metadata);
        byte[] function=section(module.serialize(),1);
        assertEquals(1,function[5]);assertEquals(34,function.length);
        var bad=new FunctionMetadata(Signature.empty(),null,Role.NONE,"\uD800");
        assertThrows(BytecodeMarshalingException.class,()->module(registry(0x13),hex("01 00"),0,0,0,bad).serialize());
    }
    @Test void unusedAndConflictingNativeDeclarationsRejectWithoutBindingFallback() {
        var m=emptyFunction(hex("01 00"),0);
        var declaration=new BytecodeModule.SyscallDecl("test","native",0,0,0);
        var unused=new BytecodeModule(0,null,m.functions(),m.code(),null,null,ReadOnlyList.from(declaration),m.registry());
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(unused));
        var duplicate=new BytecodeModule(0,null,m.functions(),m.code(),null,null,ReadOnlyList.from(declaration,declaration),m.registry());
        assertThrows(BytecodeMarshalingException.class,duplicate::serialize);
    }
    @Test void closuresCarryExplicitEnvironmentAndExactFnIdentity() throws Exception {
        var integer=TypeRef.builtin(0x10);var fn=new TypeRef("fixture:fn");
        var signature=new Signature(null,ReadOnlyList.from(integer));
        var registry=new IRRegistry(ReadOnlyList.from(new TypeDeclaration(integer,null,new Builtin(0x10)),new TypeDeclaration(fn,null,new Fn(signature))),null);
        int fnId=LinkedRegistry.link(registry).id(fn).index();
        byte[] boot=instructions(op(0x17,42),op(0x52,1,fnId),op(0x53,fnId),op(1));
        byte[] body=instructions(op(0x57,0),op(0x51));
        var bytes=new java.io.ByteArrayOutputStream();bytes.writeBytes(boot);bytes.writeBytes(body);
        var functions=ReadOnlyList.from(new BytecodeModule.FunctionMeta(0,boot.length,0,0,0,1,FunctionMetadata.empty()),
            new BytecodeModule.FunctionMeta(boot.length,body.length,0,0,1,1,new FunctionMetadata(signature,ReadOnlyList.from(integer),Role.NONE)));
        var m=new BytecodeModule(0,null,functions,bytes.toByteArray(),null,null,null,registry);
        VERIFIER.verify(m);fixture("closure-capture",m);
        byte[] direct=m.code().clone();direct[6]=0x50;
        var invalid=new BytecodeModule(0,null,functions,direct,null,null,null,registry);
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(invalid));
    }
    @Test void traitImplementationUsesConcreteReceiverAndOrderedMethods() throws Exception {
        var integer=TypeRef.builtin(0x10);var owner=new TypeRef("fixture:owner");var trait=new TypeRef("fixture:trait");
        var result=new Signature(null,ReadOnlyList.from(integer));
        var registry=new IRRegistry(ReadOnlyList.from(new TypeDeclaration(integer,null,new Builtin(0x10)),
            new TypeDeclaration(owner,null,new Struct(null)),new TypeDeclaration(trait,null,new Trait(ReadOnlyList.from(new Method("answer",result))))),
            ReadOnlyList.from(new Implementation("fixture:impl",owner,trait,ReadOnlyList.from(new p.studio.compiler.source.identifiers.CallableId(1)))));
        var linked=LinkedRegistry.link(registry);int ownerId=linked.id(owner).index(),traitId=linked.id(trait).index();
        byte[] boot=instructions(op(0xa0,ownerId),op(0x95,ownerId,traitId),op(0x58,traitId,0),op(1));
        byte[] body=instructions(op(0x17,42),op(0x51));
        var bytes=new java.io.ByteArrayOutputStream();bytes.writeBytes(boot);bytes.writeBytes(body);
        var implementation=FunctionMetadata.ordinary(new Signature(ReadOnlyList.from(new NamedType(owner,"self")),ReadOnlyList.from(integer)));
        var m=new BytecodeModule(0,null,ReadOnlyList.from(new BytecodeModule.FunctionMeta(0,boot.length,0,0,0,2,FunctionMetadata.empty()),
            new BytecodeModule.FunctionMeta(boot.length,body.length,1,0,1,1,implementation)),bytes.toByteArray(),null,null,null,registry);
        VERIFIER.verify(m);fixture("trait-call",m);
    }
    @Test void arrayAndDynamicOperationsUseRegistryOperands() throws Exception {
        var integer=TypeRef.builtin(0x10);var array=new TypeRef("fixture:array");
        var registry=new IRRegistry(ReadOnlyList.from(new TypeDeclaration(integer,null,new Builtin(0x10)),new TypeDeclaration(array,null,new Array(integer))),null);
        var linked=LinkedRegistry.link(registry);int arrayId=linked.id(array).index(),intId=linked.id(integer).index();
        byte[] code=instructions(op(0x14,1,0),op(0xa3,arrayId),op(0x14,0,0),op(0xa5,arrayId),op(0x90,intId),op(0x91,intId),op(1));
        var m=module(registry,code,0,0,2,FunctionMetadata.empty());
        VERIFIER.verify(m);fixture("array-dynamic",m);
    }
    @Test void bindingFixturesKeepExactCanonicalIdentityAndAbi() throws Exception {
        var m=emptyFunction(instructions(op(0x71,0),op(0x11),op(1)),1);
        for(String name:List.of("native", "unknown-native", "native-abi", "unused-native", "retired-native")) {
            var declaration=new BytecodeModule.SyscallDecl("system",name.equals("unknown-native")?"missing":name.equals("retired-native")?"has_cart":"play_register",1,name.equals("native-abi")?1:0,1);
            byte[] code=name.equals("unused-native")?instructions(op(1)):m.code();
            var functions=ReadOnlyList.from(new BytecodeModule.FunctionMeta(0,code.length,0,0,0,1,FunctionMetadata.empty()));
            var module=new BytecodeModule(0,null,functions,code,null,null,ReadOnlyList.from(declaration),m.registry());
            fixture(name,module);
            if(name.equals("native"))VERIFIER.verify(module);
        }
    }
    @Test void rolesStayMetadataAndValidateSignatureAndUniqueness() throws Exception {
        var pause=new FunctionMetadata(Signature.empty(),null,Role.BEFORE_PAUSE);
        var resume=new FunctionMetadata(Signature.empty(),null,Role.BEFORE_RESUME);
        var functions=ReadOnlyList.from(new BytecodeModule.FunctionMeta(0,2,0,0,0,0,FunctionMetadata.empty()),
            new BytecodeModule.FunctionMeta(2,2,0,0,0,0,pause),new BytecodeModule.FunctionMeta(4,2,0,0,0,0,resume));
        var m=new BytecodeModule(0,null,functions,instructions(op(1),op(0x51),op(0x51)),null,null,null,IRRegistry.empty());
        VERIFIER.verify(m);fixture("roles",m);
        assertThrows(BytecodeMarshalingException.class,()->module(IRRegistry.empty(),instructions(op(1)),0,0,0,pause).serialize());
        var duplicated=ReadOnlyList.from(functions.get(0),functions.get(1),new BytecodeModule.FunctionMeta(4,2,0,0,0,0,pause));
        assertThrows(BytecodeMarshalingException.class,()->new BytecodeModule(0,null,duplicated,m.code(),null,null,null,m.registry()).serialize());
    }
    @Test void pauseAndResumeRejectTypedParametersResultsAndCaptures() {
        var integer = TypeRef.builtin(0x10);
        for (var role : List.of(Role.BEFORE_PAUSE, Role.BEFORE_RESUME)) {
            var signatures = List.of(
                    new Signature(ReadOnlyList.from(new NamedType(integer,"unexpected")),null),
                    new Signature(null,ReadOnlyList.from(integer)), Signature.empty());
            for (int n=0;n<signatures.size();n++) {
                var metadata=new FunctionMetadata(signatures.get(n),n==2?ReadOnlyList.from(integer):null,role);
                var functions=ReadOnlyList.from(
                        new BytecodeModule.FunctionMeta(0,2,0,0,0,0,FunctionMetadata.empty()),
                        new BytecodeModule.FunctionMeta(2,2,n==0?1:0,0,n==1?1:0,1,metadata));
                var invalid=new BytecodeModule(0,null,functions,instructions(op(0x51),op(0x51)),null,null,null,registry(0x10));
                var failure=assertThrows(BytecodeMarshalingException.class,invalid::serialize);
                assertTrue(failure.getMessage().contains(n==2?"invalid lifecycle target":"pause/resume signature"),failure.getMessage());
            }
        }
    }
    @Test void joinsWidenFactsAndLoopsReachFixedPoint() throws Exception {
        // bool; branch to alternate scalar; equal-height join becomes Unknown, then POP.
        byte[] code=instructions(op(0x10,0),op(0x03,24),op(0x17,1),op(0x02,30),op(0x10,1),op(0x11),op(1));
        var base=emptyFunction(code,1);
        var m=new BytecodeModule(0,ReadOnlyList.from(new BytecodeModule.BooleanConstant(false),new BytecodeModule.StringConstant("alternate")),base.functions(),code,null,null,null,base.registry());
        VERIFIER.verify(m);fixture("join",m);
        byte[] loop=instructions(op(0x40,0),op(0x03,18),op(0x02,0),op(1));
        assertDoesNotThrow(()->VERIFIER.verify(emptyFunction(loop,1)));
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(emptyFunction(hex("16 00 01 16 00 00 20 00 01 00"),2)));
    }
    @Test void memcardRoleHasExactTypedSignatureWithoutLanguagePolicy() throws Exception {
        var input=TypeRef.builtin(0x11);var output=TypeRef.builtin(0x10);
        var registry=new IRRegistry(ReadOnlyList.from(new TypeDeclaration(input,null,new Builtin(0x11)),new TypeDeclaration(output,null,new Builtin(0x10))),null);
        var metadata=new FunctionMetadata(new Signature(ReadOnlyList.from(new NamedType(input,"status")),ReadOnlyList.from(output)),null,Role.MEMCARD_BOOT);
        var code=instructions(op(1),op(0x17,0),op(0x51));
        var functions=ReadOnlyList.from(new BytecodeModule.FunctionMeta(0,2,0,0,0,0,FunctionMetadata.empty()),new BytecodeModule.FunctionMeta(2,8,1,0,1,1,metadata));
        var module=new BytecodeModule(0,null,functions,code,null,null,null,registry);
        VERIFIER.verify(module);fixture("memcard-role",module);
    }
    @Test void knownSemanticGroupsCannotSilentlyChangeType() {
        var color=TypeRef.builtin(1);var integer=TypeRef.builtin(0x11);
        var registry=new IRRegistry(ReadOnlyList.from(new TypeDeclaration(color,null,new Builtin(1)),new TypeDeclaration(integer,null,new Builtin(0x11))),null);
        var metadata=FunctionMetadata.ordinary(new Signature(ReadOnlyList.from(new NamedType(color,null)),ReadOnlyList.from(integer)));
        var module=module(registry,instructions(op(0x42,0),op(0x51)),1,1,1,metadata);
        assertThrows(BytecodeMarshalingException.class,()->VERIFIER.verify(module));
    }
    @Test void intrinsicFixtureUsesExplicitAbiAndKeepsNativeBindingSeparate() throws Exception {
        // Runtime vec2.dot@1 (0x1000): four Float carriers -> one Float.
        byte[] code=instructions(op(0x15,0,0x3ff00000),op(0x15,0,0x40000000),
            op(0x15,0,0x40080000),op(0x15,0,0x40100000),op(0x72,0x1000),op(1));
        var base=emptyFunction(code,4);
        var module=new BytecodeModule(0,null,base.functions(),code,null,null,null,base.registry(),ReadOnlyList.from(new BytecodeModule.IntrinsicSignature(0x1000,4,1)));
        VERIFIER.verify(module);fixture("intrinsic-dot",module);
    }
}
