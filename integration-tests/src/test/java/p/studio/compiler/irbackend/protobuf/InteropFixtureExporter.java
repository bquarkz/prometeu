package p.studio.compiler.irbackend.protobuf;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistry.Array;
import p.studio.compiler.models.registry.IRRegistry.Builtin;
import p.studio.compiler.models.registry.IRRegistry.Fn;
import p.studio.compiler.models.registry.IRRegistry.FunctionMetadata;
import p.studio.compiler.models.registry.IRRegistry.Implementation;
import p.studio.compiler.models.registry.IRRegistry.Method;
import p.studio.compiler.models.registry.IRRegistry.NamedType;
import p.studio.compiler.models.registry.IRRegistry.Signature;
import p.studio.compiler.models.registry.IRRegistry.Struct;
import p.studio.compiler.models.registry.IRRegistry.Trait;
import p.studio.compiler.models.registry.IRRegistry.TypeDeclaration;
import p.studio.compiler.models.registry.IRRegistry.TypeRef;
import p.studio.compiler.models.registry.IRRegistryInstruction;
import p.studio.compiler.models.registry.IRRegistryInstruction.Kind;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.IntrinsicReference;
import p.studio.utilities.structures.ReadOnlyList;

/** Deterministic Java-produced fixture for independent decoders. */
public final class InteropFixtureExporter {
    private InteropFixtureExporter() {}

    private static IRBackendExecutableFunction.Instruction immediate(
            IRBackendExecutableFunction.InstructionKind kind, String value, Span span) {
        return new IRBackendExecutableFunction.Instruction(
                kind, ModuleId.none(), "", null, null, null, value, "", null, null, span);
    }

    private static IRBackendExecutableFunction.Instruction registry(IRRegistryInstruction operand) {
        return new IRBackendExecutableFunction.Instruction(
                IRBackendExecutableFunction.InstructionKind.REGISTRY,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                operand);
    }

    private static IRBackend closureFixture() {
        var integer = IRRegistry.TypeRef.builtin(0x10);
        var fn = new TypeRef("synthetic:fn");
        var signature = new Signature(null, ReadOnlyList.from(integer));
        var declarations =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(integer, null, new Builtin(0x10)),
                                new TypeDeclaration(fn, null, new Fn(signature))),
                        null);
        var capture = new CallableId(71);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(91),
                        0,
                        0,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                                        "42",
                                        Span.none()),
                                registry(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.MAKE_CLOSURE,
                                                fn,
                                                null,
                                                capture,
                                                0)),
                                registry(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.CALL_CLOSURE,
                                                fn,
                                                null,
                                                null,
                                                0)),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.POP,
                                        "",
                                        Span.none()),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        Span.none())),
                        null,
                        IRRegistry.FunctionMetadata.empty());
        var body =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "captured",
                        capture,
                        0,
                        0,
                        0,
                        0,
                        1,
                        1,
                        ReadOnlyList.from(
                                registry(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.GET_CAPTURE,
                                                null,
                                                null,
                                                null,
                                                0)),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        Span.none())),
                        null,
                        new FunctionMetadata(
                                signature, ReadOnlyList.from(integer), IRRegistry.Role.NONE));
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .registry(declarations)
                .executableFunctions(ReadOnlyList.from(body, main))
                .build();
    }

    // Derived from ArrayCopyPipelineTest, including its validated fault-order variant.
    private static IRBackend arrayCopyFixture(boolean faultOrder) {
        var element = IRRegistry.TypeRef.builtin(0x10);
        var array = new TypeRef("copy:array");
        var holder = new TypeRef("copy:holder");
        var declarations =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(element, null, new Builtin(0x10)),
                                new TypeDeclaration(array, "CopyArray", new Array(element)),
                                new TypeDeclaration(
                                        holder,
                                        "CopyHolder",
                                        new Struct(
                                                ReadOnlyList.from(new NamedType(array, "empty"))))),
                        null);
        var code = new ArrayList<IRBackendExecutableFunction.Instruction>();
        class Emit {
            void plain(IRBackendExecutableFunction.InstructionKind kind, String value) {
                code.add(immediate(kind, value, Span.none()));
            }

            void number(long value) {
                plain(IRBackendExecutableFunction.InstructionKind.PUSH_I64, Long.toString(value));
            }

            void local(IRBackendExecutableFunction.InstructionKind kind) {
                code.add(
                        new IRBackendExecutableFunction.Instruction(
                                kind, null, null, null, null, null, null, null, 0, null, null));
            }

            void typed(Kind kind, TypeRef type) {
                code.add(registry(new IRRegistryInstruction(kind, type, null, null, 0)));
            }
        }
        var e = new Emit();
        e.number(12);
        e.typed(IRRegistryInstruction.Kind.ARRAY_NEW, array);
        e.local(IRBackendExecutableFunction.InstructionKind.SET_LOCAL);
        for (int i = 0; i < 12; i++) {
            e.local(IRBackendExecutableFunction.InstructionKind.GET_LOCAL);
            e.number(i);
            e.plain(IRBackendExecutableFunction.InstructionKind.PUSH_I32, Integer.toString(i + 1));
            e.typed(IRRegistryInstruction.Kind.ARRAY_SET, array);
        }
        if (faultOrder) {
            e.typed(IRRegistryInstruction.Kind.STRUCT_NEW, holder);
            e.typed(IRRegistryInstruction.Kind.STRUCT_GET, holder);
        } else e.local(IRBackendExecutableFunction.InstructionKind.GET_LOCAL);
        e.number(0);
        e.local(IRBackendExecutableFunction.InstructionKind.GET_LOCAL);
        e.number(2);
        e.number(faultOrder ? -1 : 10);
        e.typed(IRRegistryInstruction.Kind.ARRAY_COPY, array);
        e.plain(IRBackendExecutableFunction.InstructionKind.HALT, "");
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        1,
                        0,
                        5,
                        ReadOnlyList.wrap(code),
                        null,
                        IRRegistry.FunctionMetadata.empty());
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .registry(declarations)
                .executableFunctions(ReadOnlyList.from(f))
                .build();
    }

    // Derived from IdentityHashingPipelineTest's verified neutral frontend graph.
    private static IRBackend identityFixture() {
        var longType = IRRegistry.TypeRef.builtin(0x11);
        var boolType = IRRegistry.TypeRef.builtin(0x13);
        var owner = new TypeRef("neutral:object");
        var view = new TypeRef("neutral:view");
        var declarations =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(longType, null, new Builtin(0x11)),
                                new TypeDeclaration(boolType, null, new Builtin(0x13)),
                                new TypeDeclaration(
                                        owner,
                                        "Object",
                                        new Struct(
                                                ReadOnlyList.from(
                                                        new NamedType(longType, "value")))),
                                new TypeDeclaration(view, "View", new Trait(null))),
                        ReadOnlyList.from(
                                new Implementation("neutral:implementation", owner, view, null)));
        var code = new ArrayList<IRBackendExecutableFunction.Instruction>();
        class Emit {
            void plain(
                    IRBackendExecutableFunction.InstructionKind kind, String text, Integer slot) {
                code.add(
                        new IRBackendExecutableFunction.Instruction(
                                kind, null, null, null, null, null, text, null, slot, null, null));
            }

            void typed(Kind kind, TypeRef left, TypeRef right) {
                code.add(registry(new IRRegistryInstruction(kind, left, right, null, 0)));
            }
        }
        var e = new Emit();
        e.typed(IRRegistryInstruction.Kind.STRUCT_NEW, owner, null);
        e.typed(IRRegistryInstruction.Kind.REF_IS_EXACT, owner, owner);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, null, null);
        e.typed(IRRegistryInstruction.Kind.STRUCT_NEW, owner, null);
        e.typed(IRRegistryInstruction.Kind.REF_IMPLEMENTS, owner, view);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, null, null);
        e.typed(IRRegistryInstruction.Kind.STRUCT_NEW, owner, null);
        e.typed(IRRegistryInstruction.Kind.REF_CAST, owner, owner);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, null, null);
        e.typed(IRRegistryInstruction.Kind.STRUCT_NEW, owner, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.SET_LOCAL, null, 0);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 0);
        e.typed(IRRegistryInstruction.Kind.REF_IDENTITY_HASH, owner, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.SET_LOCAL, null, 1);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 0);
        e.plain(IRBackendExecutableFunction.InstructionKind.PUSH_I64, "42", null);
        e.typed(IRRegistryInstruction.Kind.STRUCT_SET, owner, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 0);
        e.typed(IRRegistryInstruction.Kind.REF_TO_TRAIT, owner, view);
        e.typed(IRRegistryInstruction.Kind.REF_IDENTITY_HASH, view, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 1);
        e.plain(IRBackendExecutableFunction.InstructionKind.EQ, null, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 0);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 0);
        e.typed(IRRegistryInstruction.Kind.REF_TO_TRAIT, owner, view);
        e.typed(IRRegistryInstruction.Kind.REF_IDENTITY_EQ, owner, view);
        e.plain(IRBackendExecutableFunction.InstructionKind.AND, null, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.GET_LOCAL, null, 0);
        e.typed(IRRegistryInstruction.Kind.STRUCT_NEW, owner, null);
        e.typed(IRRegistryInstruction.Kind.REF_IDENTITY_EQ, owner, owner);
        e.plain(IRBackendExecutableFunction.InstructionKind.NOT, null, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.AND, null, null);
        e.plain(IRBackendExecutableFunction.InstructionKind.RET, null, null);
        var signature = new Signature(null, ReadOnlyList.from(boolType));
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        2,
                        1,
                        5,
                        ReadOnlyList.wrap(code),
                        null,
                        IRRegistry.FunctionMetadata.ordinary(signature));
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .registry(declarations)
                .executableFunctions(ReadOnlyList.from(f))
                .build();
    }

    private static IRBackend dynamicArrayFixture() {
        var integer = IRRegistry.TypeRef.builtin(0x10);
        var array = new TypeRef("example:Array");
        var types =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(integer, null, new Builtin(0x10)),
                                new TypeDeclaration(array, "Array", new Array(integer))),
                        null);
        var code = new ArrayList<IRBackendExecutableFunction.Instruction>();
        class Emit {
            void plain(IRBackendExecutableFunction.InstructionKind k, String v) {
                code.add(immediate(k, v, Span.none()));
            }

            void local(IRBackendExecutableFunction.InstructionKind k) {
                code.add(
                        new IRBackendExecutableFunction.Instruction(
                                k, null, null, null, null, null, null, null, 0, null, null));
            }

            void typed(Kind k, TypeRef t) {
                code.add(registry(new IRRegistryInstruction(k, t, null, null, 0)));
            }
        }
        var e = new Emit();
        e.plain(IRBackendExecutableFunction.InstructionKind.PUSH_I32, "42");
        e.typed(IRRegistryInstruction.Kind.DYN_PACK, integer);
        e.typed(IRRegistryInstruction.Kind.DYN_UNPACK, integer);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, "");
        e.plain(IRBackendExecutableFunction.InstructionKind.PUSH_I32, "42");
        e.typed(IRRegistryInstruction.Kind.DYN_PACK, integer);
        e.typed(IRRegistryInstruction.Kind.DYN_CAN_UNPACK, integer);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, "");
        e.plain(IRBackendExecutableFunction.InstructionKind.PUSH_I64, "1");
        e.typed(IRRegistryInstruction.Kind.ARRAY_NEW, array);
        e.local(IRBackendExecutableFunction.InstructionKind.SET_LOCAL);
        e.local(IRBackendExecutableFunction.InstructionKind.GET_LOCAL);
        e.typed(IRRegistryInstruction.Kind.ARRAY_LEN, array);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, "");
        e.local(IRBackendExecutableFunction.InstructionKind.GET_LOCAL);
        e.plain(IRBackendExecutableFunction.InstructionKind.PUSH_I64, "0");
        e.typed(IRRegistryInstruction.Kind.ARRAY_GET, array);
        e.plain(IRBackendExecutableFunction.InstructionKind.POP, "");
        e.plain(IRBackendExecutableFunction.InstructionKind.RET, "");
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        1,
                        0,
                        3,
                        ReadOnlyList.wrap(code),
                        null,
                        IRRegistry.FunctionMetadata.empty());
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .registry(types)
                .executableFunctions(ReadOnlyList.from(f))
                .build();
    }

    private static IRBackend traitCallFixture() {
        var owner = new TypeRef("example:owner");
        var view = new TypeRef("example:trait");
        var empty = IRRegistry.Signature.empty();
        var receiver = new Signature(ReadOnlyList.from(new NamedType(owner, "self")), null);
        var typeRegistry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(owner, "Owner", new Struct(null)),
                                new TypeDeclaration(
                                        view,
                                        "Trait",
                                        new Trait(ReadOnlyList.from(new Method("run", empty))))),
                        ReadOnlyList.from(
                                new Implementation(
                                        "impl",
                                        owner,
                                        view,
                                        ReadOnlyList.from(new CallableId(1)))));
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        0,
                        0,
                        2,
                        ReadOnlyList.from(
                                registry(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.STRUCT_NEW,
                                                owner,
                                                null,
                                                null,
                                                0)),
                                registry(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.REF_TO_TRAIT,
                                                owner,
                                                view,
                                                null,
                                                0)),
                                registry(
                                        new IRRegistryInstruction(
                                                IRRegistryInstruction.Kind.CALL_TRAIT,
                                                view,
                                                null,
                                                null,
                                                0)),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        Span.none())),
                        null,
                        IRRegistry.FunctionMetadata.empty());
        var method =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "run",
                        new CallableId(1),
                        0,
                        0,
                        1,
                        1,
                        0,
                        0,
                        ReadOnlyList.from(
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.RET,
                                        "",
                                        Span.none())),
                        null,
                        IRRegistry.FunctionMetadata.ordinary(receiver));
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .registry(typeRegistry)
                .executableFunctions(ReadOnlyList.from(main, method))
                .build();
    }

    private static IRBackend arithmeticFixture() {
        var code = new ArrayList<IRBackendExecutableFunction.Instruction>();
        for (var k :
                new IRBackendExecutableFunction.InstructionKind[] {
                    IRBackendExecutableFunction.InstructionKind.SUB,
                    IRBackendExecutableFunction.InstructionKind.MUL,
                    IRBackendExecutableFunction.InstructionKind.MOD,
                    IRBackendExecutableFunction.InstructionKind.LT,
                    IRBackendExecutableFunction.InstructionKind.LTE,
                    IRBackendExecutableFunction.InstructionKind.GT,
                    IRBackendExecutableFunction.InstructionKind.GTE
                }) {
            code.add(
                    immediate(
                            IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                            "6",
                            Span.none()));
            code.add(
                    immediate(
                            IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                            "2",
                            Span.none()));
            code.add(immediate(k, "", Span.none()));
            code.add(immediate(IRBackendExecutableFunction.InstructionKind.POP, "", Span.none()));
        }
        code.add(immediate(IRBackendExecutableFunction.InstructionKind.PUSH_I32, "3", Span.none()));
        code.add(immediate(IRBackendExecutableFunction.InstructionKind.NEG, "", Span.none()));
        code.add(immediate(IRBackendExecutableFunction.InstructionKind.POP, "", Span.none()));
        code.add(immediate(IRBackendExecutableFunction.InstructionKind.RET, "", Span.none()));
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        0,
                        0,
                        2,
                        ReadOnlyList.wrap(code),
                        null,
                        IRRegistry.FunctionMetadata.empty());
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .executableFunctions(ReadOnlyList.from(f))
                .build();
    }

    private static IRBackend romFixture() {
        var code = new ArrayList<IRBackendExecutableFunction.Instruction>();
        class Emit {
            void op(IRBackendExecutableFunction.InstructionKind k, String v) {
                code.add(immediate(k, v, Span.none()));
            }

            void asset() {
                op(IRBackendExecutableFunction.InstructionKind.ROM_ASSET, "7");
            }

            void pop() {
                op(IRBackendExecutableFunction.InstructionKind.POP, "");
            }
        }
        var e = new Emit();
        for (var k :
                new IRBackendExecutableFunction.InstructionKind[] {
                    IRBackendExecutableFunction.InstructionKind.ROM_READ_I32,
                    IRBackendExecutableFunction.InstructionKind.ROM_READ_STR,
                    IRBackendExecutableFunction.InstructionKind.ROM_READ_REF,
                    IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_I32,
                    IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_REF,
                    IRBackendExecutableFunction.InstructionKind.ROM_MAP_STR_I32,
                    IRBackendExecutableFunction.InstructionKind.ROM_MAP_STR_REF
                }) {
            e.asset();
            e.op(k, "0");
            e.pop();
        }
        e.asset();
        e.op(IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_I32, "0");
        e.op(IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_LEN, "");
        e.pop();
        for (var k :
                new IRBackendExecutableFunction.InstructionKind[] {
                    IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_GET_I32,
                    IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_GET_REF
                }) {
            e.asset();
            e.op(
                    k == IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_GET_I32
                            ? IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_I32
                            : IRBackendExecutableFunction.InstructionKind.ROM_ARRAY_REF,
                    "0");
            e.op(IRBackendExecutableFunction.InstructionKind.PUSH_I64, "0");
            e.op(k, "");
            e.pop();
        }
        for (var k :
                new IRBackendExecutableFunction.InstructionKind[] {
                    IRBackendExecutableFunction.InstructionKind.ROM_MAP_FIND_I32,
                    IRBackendExecutableFunction.InstructionKind.ROM_MAP_FIND_REF
                }) {
            e.asset();
            e.op(
                    k == IRBackendExecutableFunction.InstructionKind.ROM_MAP_FIND_I32
                            ? IRBackendExecutableFunction.InstructionKind.ROM_MAP_STR_I32
                            : IRBackendExecutableFunction.InstructionKind.ROM_MAP_STR_REF,
                    "0");
            e.op(IRBackendExecutableFunction.InstructionKind.PUSH_CONST, "key");
            e.op(k, "");
            e.pop();
            e.pop();
        }
        e.op(IRBackendExecutableFunction.InstructionKind.RET, "");
        var f =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        0,
                        0,
                        2,
                        ReadOnlyList.wrap(code),
                        null,
                        IRRegistry.FunctionMetadata.empty());
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .executableFunctions(ReadOnlyList.from(f))
                .romAssets(ReadOnlyList.from(new IRRomAsset(7, new byte[64])))
                .build();
    }

    private static IRBackend callsAndTrapsFixture() {
        var span = Span.none();
        var host =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_HOST,
                        "",
                        new IRBackendExecutableFunction.HostCallMetadata(
                                "gfx2d", "draw_pixel", 1, 0, 0),
                        null,
                        span);
        var intrinsic =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.CALL_INTRINSIC,
                        "",
                        null,
                        new IRBackendExecutableFunction.IntrinsicCallMetadata(
                                "input.pad.a.down", 1, new IntrinsicId(0)),
                        0,
                        1,
                        span);
        var constant =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.BUILTIN_CONST,
                        ModuleId.none(),
                        "",
                        null,
                        null,
                        null,
                        "color.black@1",
                        "",
                        null,
                        1,
                        span);
        var main =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(0),
                        0,
                        0,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(
                                host,
                                intrinsic,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.POP, "", span),
                                constant,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.POP, "", span),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_NULL,
                                        "",
                                        span),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.POP, "", span),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.RET, "", span)),
                        span,
                        IRRegistry.FunctionMetadata.empty());
        var trap =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "trap",
                        new CallableId(1),
                        0,
                        0,
                        0,
                        0,
                        0,
                        0,
                        ReadOnlyList.from(
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.TRAP,
                                        "",
                                        span)),
                        span,
                        IRRegistry.FunctionMetadata.empty());
        var cause =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "cause",
                        new CallableId(2),
                        0,
                        0,
                        0,
                        0,
                        0,
                        0,
                        ReadOnlyList.from(
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.TRAP_CAUSE,
                                        "1",
                                        span)),
                        span,
                        IRRegistry.FunctionMetadata.empty());
        return IRBackend.builder()
                .entryPointModuleId(new ModuleId(0))
                .intrinsicPool(ReadOnlyList.from(new IntrinsicReference("input.pad.a.down", 1)))
                .executableFunctions(ReadOnlyList.from(main, trap, cause))
                .build();
    }

    public static void main(String[] args) throws Exception {
        var span = new Span(new FileId(0), 2, 4);
        var ret =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.RET, "", null, null, span);
        var f64 =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.PUSH_F64,
                        ModuleId.none(),
                        "",
                        null,
                        null,
                        null,
                        "-0.0",
                        "",
                        null,
                        null,
                        span);
        var pop =
                new IRBackendExecutableFunction.Instruction(
                        IRBackendExecutableFunction.InstructionKind.POP, "", null, null, span);
        var facts = new LinkedHashMap<String, Object>();
        facts.put("debugLocals", List.of(Map.of("name", "local", "slot", 0)));
        facts.put("missing", null);
        facts.put("largeInteger", new BigInteger("123456789012345678901234567890"));
        facts.put("decimal", new BigDecimal("-0.0012300"));
        facts.put("floatBits", Float.intBitsToFloat(0x7fc01234));
        facts.put("doubleBits", Double.longBitsToDouble(0x8000000000000000L));
        var wrapper =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "main",
                        new CallableId(19),
                        0,
                        4,
                        0,
                        0,
                        0,
                        2,
                        ReadOnlyList.from(
                                f64,
                                pop,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                                        "-2147483648",
                                        span),
                                pop,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_I64,
                                        "9223372036854775807",
                                        span),
                                pop,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_CONST,
                                        "",
                                        span),
                                pop,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_BOOL,
                                        "true",
                                        span),
                                pop,
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                                        "1",
                                        span),
                                immediate(
                                        IRBackendExecutableFunction.InstructionKind.PUSH_I32,
                                        "2",
                                        span),
                                new IRBackendExecutableFunction.Instruction(
                                        IRBackendExecutableFunction.InstructionKind.ADD,
                                        "",
                                        null,
                                        null,
                                        span),
                                pop,
                                ret),
                        span,
                        IRRegistry.FunctionMetadata.empty(),
                        facts);
        var frame =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "frame",
                        new CallableId(20),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span);
        var fileInit =
                new IRBackendExecutableFunction(
                        new FileId(0),
                        new ModuleId(0),
                        "init",
                        new CallableId(21),
                        0,
                        4,
                        0,
                        0,
                        0,
                        1,
                        ReadOnlyList.from(ret),
                        span);
        var frameRef =
                new IRLifecycleCallableReference(
                        new ModuleId(0),
                        new FileId(0),
                        new CallableId(20),
                        IRLifecycleCallableRole.FRAME_ROOT,
                        span);
        var initRef =
                new IRLifecycleCallableReference(
                        new ModuleId(0),
                        new FileId(0),
                        new CallableId(21),
                        IRLifecycleCallableRole.FILE_INIT_FRAGMENT,
                        span);
        var lifecycle =
                new IRLifecycleDeclaration(
                        ReadOnlyList.from(
                                new IRLifecycleModuleDeclaration(
                                        new ModuleId(0), ReadOnlyList.from(initRef))),
                        null,
                        frameRef);
        var global =
                new IRGlobal(
                        new FileId(0),
                        new ModuleId(0),
                        "boot",
                        "bool",
                        0,
                        IRGlobalVisibility.MODULE,
                        true,
                        IRHiddenGlobalKind.BOOT_GUARD,
                        new IRGlobalOrigin(new FileId(0), new ModuleId(0), "frame", span, "boot"),
                        span);
        var synthetic =
                new IRSyntheticFunction(
                        new ModuleId(0),
                        "main",
                        IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER,
                        new IRSyntheticOrigin(new FileId(0), "frame", span));
        var asset =
                new IRRomAsset(
                        7, new byte[8], ReadOnlyList.from(new IRRomAsset.StringField(0, "hello")));
        var intType = IRRegistry.TypeRef.builtin(0x10);
        var structType = new TypeRef("example.Struct");
        var arrayType = new TypeRef("example.Array");
        var functionType = new TypeRef("example.Fn");
        var traitType = new TypeRef("example.Trait");
        var registry =
                new IRRegistry(
                        ReadOnlyList.from(
                                new TypeDeclaration(intType, null, new Builtin(0x10)),
                                new TypeDeclaration(
                                        structType,
                                        "Struct",
                                        new Struct(
                                                ReadOnlyList.from(
                                                        new NamedType(intType, "field")))),
                                new TypeDeclaration(arrayType, "Array", new Array(structType)),
                                new TypeDeclaration(
                                        functionType, "Fn", new Fn(IRRegistry.Signature.empty())),
                                new TypeDeclaration(
                                        traitType, "Trait", new Trait(ReadOnlyList.empty()))),
                        ReadOnlyList.empty());
        var original =
                IRBackend.builder()
                        .registry(registry)
                        .entryPointModuleId(new ModuleId(0))
                        .globals(ReadOnlyList.from(global))
                        .syntheticFunctions(ReadOnlyList.from(synthetic))
                        .executableFunctions(ReadOnlyList.from(wrapper, frame, fileInit))
                        .lifecycleDeclaration(lifecycle)
                        .romAssets(ReadOnlyList.from(asset))
                        .build();
        var dir = Path.of(args[0]);
        Files.createDirectories(dir);
        Files.write(
                dir.resolve("assembled.pb"),
                new IRBackendProtobufCodec().encode(original, "core-v1"));
        var calls = callsAndTrapsFixture();
        Files.write(
                dir.resolve("calls-traps.pb"),
                new IRBackendProtobufCodec().encode(calls, "core-v1"));
        Files.writeString(
                dir.resolve("calls-traps.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","function_ids":[0,1,2],"host":{"module":"gfx2d","name":"draw_pixel","version":1,"arg_slots":0,"ret_slots":0},"intrinsic":{"name":"input.pad.a.down","version":1,"id":0,"arg_slots":0,"ret_slots":1},"builtin":"color.black@1","trap_cause":1,"has_null":true}
                """);
        var rom = romFixture();
        Files.write(
                dir.resolve("rom-operations.pb"),
                new IRBackendProtobufCodec().encode(rom, "core-v1"));
        Files.writeString(
                dir.resolve("rom-operations.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","asset_id":7,"payload_bytes":64,"offset":0,"array_index":0,"map_key":"key","note":"preload-valid graph; zero payload may trap at runtime on reads or indexed access"}
                """);
        var arithmetic = arithmeticFixture();
        Files.write(
                dir.resolve("arithmetic.pb"),
                new IRBackendProtobufCodec().encode(arithmetic, "core-v1"));
        Files.writeString(
                dir.resolve("arithmetic.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","binary_operands":[6,2],"binary_operations":["SUB","MUL","MOD","LT","LTE","GT","GTE"],"unary_operation":"NEG","unary_operand":3}
                """);
        var traitCall = traitCallFixture();
        Files.write(
                dir.resolve("trait-call.pb"),
                new IRBackendProtobufCodec().encode(traitCall, "core-v1"));
        Files.writeString(
                dir.resolve("trait-call.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","function_ids":[0,1],"registry_operations":["STRUCT_NEW","REF_TO_TRAIT","CALL_TRAIT"],"owner":"example:owner","trait":"example:trait","method_index":0,"implementation_callable":1}
                """);
        var dynamic = dynamicArrayFixture();
        Files.write(
                dir.resolve("dynamic-array.pb"),
                new IRBackendProtobufCodec().encode(dynamic, "core-v1"));
        Files.writeString(
                dir.resolve("dynamic-array.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","registry_operations":["DYN_PACK","DYN_UNPACK","DYN_CAN_UNPACK","ARRAY_NEW","ARRAY_LEN","ARRAY_GET"],"type":"builtin:16","array":"example:Array","value":42,"array_length":1,"array_index":0}
                """);
        var identity = identityFixture();
        Files.write(
                dir.resolve("identity.pb"),
                new IRBackendProtobufCodec().encode(identity, "core-v1"));
        Files.writeString(
                dir.resolve("identity.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","return_type":"builtin:19","registry_operations":["REF_IS_EXACT","REF_IMPLEMENTS","REF_CAST","STRUCT_NEW","REF_IDENTITY_HASH","STRUCT_SET","REF_TO_TRAIT","REF_IDENTITY_EQ"],"owner":"neutral:object","trait":"neutral:view","implementation":"neutral:implementation","stored_i64":42}
                """);
        Files.write(
                dir.resolve("array-copy.pb"),
                new IRBackendProtobufCodec().encode(arrayCopyFixture(false), "core-v1"));
        Files.write(
                dir.resolve("array-copy-fault.pb"),
                new IRBackendProtobufCodec().encode(arrayCopyFixture(true), "core-v1"));
        Files.writeString(
                dir.resolve("array-copy.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","registry_type_keys":["builtin:16","copy:array","copy:holder"],"operations":["ARRAY_NEW","ARRAY_SET","ARRAY_COPY"],"fault_variant_adds":["STRUCT_NEW","STRUCT_GET"],"array_length":12,"copy_source":0,"copy_destination":2,"copy_count":10,"fault_count":-1}
                """);
        Files.write(
                dir.resolve("closure.pb"),
                new IRBackendProtobufCodec().encode(closureFixture(), "core-v1"));
        Files.writeString(
                dir.resolve("closure.oracle.json"),
                """
                {"profile":"core-v1","entry_name":"main","function_ids":[71,91],"registry_operations":["GET_CAPTURE","MAKE_CLOSURE","CALL_CLOSURE"],"captured_callable":71,"captured_type":"builtin:16","capture_index":0,"literal_i32":42}
                """);
        Files.writeString(
                dir.resolve("assembled.oracle.json"),
                """
                {"profile":"core-v1","entry_module":0,"entry_name":"main","function_ids":[19,20,21],"first_instruction":"PUSH_F64","f64_bits_hex":"8000000000000000","instruction_kinds":["PUSH_F64","POP","PUSH_I32","POP","PUSH_I64","POP","PUSH_CONST","POP","PUSH_BOOL","POP","PUSH_I32","PUSH_I32","ADD","POP","RET"],"i32_min":-2147483648,"i64_max_decimal":"9223372036854775807","empty_string_present":true,"registry_type_keys":["builtin:16","example.Struct","example.Array","example.Fn","example.Trait"],"frame_id":20,"file_initializer_ids":[21],"synthetic_origin":"frame","span":{"file":0,"start":2,"end":4},"rom":{"id":7,"bytes_hex":"0000000000000000","relocations":[{"offset":0,"text":"hello"}]},"facts":{"debugLocals":[{"name":"local","slot":0}],"missing":null}}
                """);
    }
}
