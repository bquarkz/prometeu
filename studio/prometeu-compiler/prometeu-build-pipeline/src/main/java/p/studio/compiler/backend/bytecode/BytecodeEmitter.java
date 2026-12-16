package p.studio.compiler.backend.bytecode;

import p.studio.compiler.source.diagnostics.SourceAttribution;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Objects;

public class BytecodeEmitter {
    private static final int OP_HALT = 0x01;
    private static final int OP_RET = 0x51;
    private static final int OP_CALL = 0x50;
    private static final int OP_JMP = 0x02;
    private static final int OP_JMP_IF_FALSE = 0x03;
    private static final int OP_JMP_IF_TRUE = 0x04;
    private static final int OP_PUSH_CONST = 0x10;
    private static final int OP_POP = 0x11;
    private static final int OP_PUSH_BOOL = 0x16;
    private static final int OP_ADD = 0x20;
    private static final int OP_SUB = 0x21;
    private static final int OP_MUL = 0x22;
    private static final int OP_DIV = 0x23;
    private static final int OP_MOD = 0x24;
    private static final int OP_EQ = 0x30;
    private static final int OP_NEQ = 0x31;
    private static final int OP_LT = 0x32;
    private static final int OP_GT = 0x33;
    private static final int OP_AND = 0x34;
    private static final int OP_OR = 0x35;
    private static final int OP_NOT = 0x36;
    private static final int OP_LTE = 0x3C;
    private static final int OP_GTE = 0x3D;
    private static final int OP_NEG = 0x3E;
    private static final int OP_GET_GLOBAL = 0x40;
    private static final int OP_SET_GLOBAL = 0x41;
    private static final int OP_GET_LOCAL = 0x42;
    private static final int OP_SET_LOCAL = 0x43;
    private static final int OP_PUSH_I32 = 0x17;
    private static final int OP_HOSTCALL = 0x71;
    private static final int OP_SYSCALL = 0x70;
    private static final int OP_INTRINSIC = 0x72;

    public BytecodeModule emit(
            final EmissionPlan plan) {
        final var inputPlan = plan == null ? EmissionPlan.empty() : plan;
        final var canonicalConstPool = dedupeConstPool(inputPlan.constPool());
        final var constantIndices = new HashMap<BytecodeModule.ConstantPoolEntry, Integer>();
        for (int i=0;i<canonicalConstPool.size();i++) constantIndices.put(canonicalConstPool.get(i),i);
        final var canonicalExports = dedupeExports(inputPlan.exports());
        final var functionFragments = new ArrayList<BytecodeFunctionLayoutBuilder.FunctionFragment>(inputPlan.functions().size());
        final var intrinsicSignatures = new LinkedHashMap<Integer, BytecodeModule.IntrinsicSignature>();
        final var orderedSyscalls = new LinkedHashMap<SyscallIdentity, BytecodeModule.SyscallDecl>();
        final var syscallIndexByIdentity = new LinkedHashMap<SyscallIdentity, Integer>();

        for (final var function : inputPlan.functions()) {
            final var code = new ByteArrayOutputStream();
            final var spans = new ArrayList<BytecodeFunctionLayoutBuilder.InstructionSpan>();
            for (final var op : function.operations()) {
                final var pc = code.size();
                switch (op.kind()) {
                    case REGISTRY -> {
                        var instruction = Objects.requireNonNull(op.registryInstruction());
                        writeOpNoImm(code,instruction.op().opcode());
                        for(var value:new Integer[]{instruction.immediate(),instruction.secondImmediate()})
                            if(value!=null)code.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case HALT -> {
                        writeOpNoImm(code, OP_HALT);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case TRAP -> {
                        writeOpNoImm(code, 0x05);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case TRAP_CAUSE -> {
                        if (op.immediate() < 1 || op.immediate() > 65535) throw new IllegalArgumentException("Invalid trap cause");
                        writeOpNoImm(code, 0x06);
                        code.write(op.immediate() & 255);
                        code.write((op.immediate() >>> 8) & 255);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case RET -> {
                        writeOpNoImm(code, OP_RET);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case CALL_FUNC -> {
                        writeOpU32(code, OP_CALL, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case PUSH_CONST -> {
                        writeOpU32(code, OP_PUSH_CONST, constantIndices.get(inputPlan.constPool().get(op.immediate())));
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case POP -> {
                        writeOpNoImm(code, OP_POP);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case GET_LOCAL -> {
                        writeOpU32(code, OP_GET_LOCAL, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case GET_GLOBAL -> {
                        writeOpU32(code, OP_GET_GLOBAL, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case SET_LOCAL -> {
                        writeOpU32(code, OP_SET_LOCAL, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case SET_GLOBAL -> {
                        writeOpU32(code, OP_SET_GLOBAL, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case PUSH_BOOL -> {
                        writeOpU8(code, OP_PUSH_BOOL, op.immediate() == 0 ? 0 : 1);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case ROM_ASSET -> writeOpU32(code, 0x19, op.immediate());
                    case ROM_READ_I32 -> writeOpU32(code, 0x1A, op.immediate());
                    case ROM_READ_STR -> writeOpU32(code, 0x1B, op.immediate());
                    case ROM_READ_REF -> writeOpU32(code, 0x26, op.immediate());
                    case ROM_ARRAY_I32 -> writeOpU32(code, 0x1C, op.immediate());
                    case ROM_ARRAY_REF -> writeOpU32(code, 0x27, op.immediate());
                    case ROM_MAP_STR_I32 -> writeOpU32(code, 0x1F, op.immediate());
                    case ROM_MAP_STR_REF -> writeOpU32(code, 0x29, op.immediate());
                    case ROM_ARRAY_LEN -> writeOpNoImm(code, 0x1D);
                    case ROM_ARRAY_GET_I32 -> writeOpNoImm(code, 0x1E);
                    case ROM_ARRAY_GET_REF -> writeOpNoImm(code, 0x28);
                    case ROM_MAP_FIND_I32 -> writeOpNoImm(code, 0x25);
                    case ROM_MAP_FIND_REF -> writeOpNoImm(code, 0x2A);
                    case PUSH_I32 -> {
                        writeOpU32(code, OP_PUSH_I32, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case ADD -> {
                        writeOpNoImm(code, OP_ADD);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case SUB -> {
                        writeOpNoImm(code, OP_SUB);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case MUL -> {
                        writeOpNoImm(code, OP_MUL);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case DIV -> {
                        writeOpNoImm(code, OP_DIV);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case MOD -> {
                        writeOpNoImm(code, OP_MOD);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case EQ -> {
                        writeOpNoImm(code, OP_EQ);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case NEQ -> {
                        writeOpNoImm(code, OP_NEQ);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case LT -> {
                        writeOpNoImm(code, OP_LT);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case LTE -> {
                        writeOpNoImm(code, OP_LTE);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case GT -> {
                        writeOpNoImm(code, OP_GT);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case GTE -> {
                        writeOpNoImm(code, OP_GTE);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case AND -> {
                        writeOpNoImm(code, OP_AND);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case OR -> {
                        writeOpNoImm(code, OP_OR);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case NOT -> {
                        writeOpNoImm(code, OP_NOT);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case NEG -> {
                        writeOpNoImm(code, OP_NEG);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case JMP -> {
                        writeOpU32(code, OP_JMP, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case JMP_IF_TRUE -> {
                        writeOpU32(code, OP_JMP_IF_TRUE, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case JMP_IF_FALSE -> {
                        writeOpU32(code, OP_JMP_IF_FALSE, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case INTRINSIC -> {
                        p.studio.compiler.backend.irvm.IRVMIntrinsicRegistry.requireById(op.immediate())
                                .validateSignature(op.expectedArgSlots(), op.expectedRetSlots());
                        var signature = new BytecodeModule.IntrinsicSignature(op.immediate(),op.expectedArgSlots(),op.expectedRetSlots());
                        var previous = intrinsicSignatures.putIfAbsent(op.immediate(),signature);
                        if(previous!=null&&!previous.equals(signature)) throw new IllegalArgumentException("conflicting intrinsic ABI");
                        writeOpU32(code, OP_INTRINSIC, op.immediate());
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case HOSTCALL -> {
                        final var decl = Objects.requireNonNull(op.syscallDecl(), "syscallDecl");
                        if (op.expectedArgSlots() != null && op.expectedArgSlots() != decl.argSlots()) {
                            throw new BytecodeMarshalingException(
                                    BytecodeMarshalingErrorCode.MARSHAL_LINKAGE_HOST_ABI_MISMATCH,
                                    "host arg_slots mismatch for " + decl.module() + "." + decl.name());
                        }
                        if (op.expectedRetSlots() != null && op.expectedRetSlots() != decl.retSlots()) {
                            throw new BytecodeMarshalingException(
                                    BytecodeMarshalingErrorCode.MARSHAL_LINKAGE_HOST_ABI_MISMATCH,
                                    "host ret_slots mismatch for " + decl.module() + "." + decl.name());
                        }

                        final var identity = new SyscallIdentity(decl.module(), decl.name(), decl.version());
                        if (!syscallIndexByIdentity.containsKey(identity)) {
                            syscallIndexByIdentity.put(identity, syscallIndexByIdentity.size());
                            orderedSyscalls.put(identity, decl);
                        }
                        if (!orderedSyscalls.get(identity).equals(decl)) throw new IllegalArgumentException("conflicting HOSTCALL ABI for " + identity);
                        final var index = syscallIndexByIdentity.get(identity);
                        writeOpU32(code, OP_HOSTCALL, index);
                        spans.add(new BytecodeFunctionLayoutBuilder.InstructionSpan(pc, spanOrUnknown(op.span())));
                    }
                    case RAW_SYSCALL -> throw new BytecodeMarshalingException(
                            BytecodeMarshalingErrorCode.MARSHAL_LINKAGE_RAW_SYSCALL_IN_PRELOAD,
                            "raw syscall is forbidden in pre-load artifact");
                }
            }
            functionFragments.add(new BytecodeFunctionLayoutBuilder.FunctionFragment(
                    function.name(),
                    code.toByteArray(),
                    function.paramSlots(),
                    function.localSlots(),
                    function.returnSlots(),
                    function.maxStackSlots(),
                    ReadOnlyList.wrap(spans), function.metadata()));
        }

        final var layout = BytecodeFunctionLayoutBuilder.build(ReadOnlyList.wrap(functionFragments));
        return new BytecodeModule(
                inputPlan.version(),
                canonicalConstPool,
                layout.functions(),
                layout.code(),
                layout.debugInfo(),
                canonicalExports,
                ReadOnlyList.wrap(orderedSyscalls.values()), inputPlan.registry(), ReadOnlyList.wrap(intrinsicSignatures.values()));
    }

    private static void writeOpNoImm(final ByteArrayOutputStream out, final int opcode) {
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) opcode).array());
    }

    private static void writeOpU32(final ByteArrayOutputStream out, final int opcode, final int immediate) {
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) opcode).array());
        out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(immediate).array());
    }

    private static void writeOpU8(final ByteArrayOutputStream out, final int opcode, final int immediate) {
        out.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) opcode).array());
        out.write(immediate & 0xFF);
    }

    private static BytecodeModule.SourceSpan spanOrUnknown(final BytecodeModule.SourceSpan span) {
        if (span == null) {
            return new BytecodeModule.SourceSpan(-1, 0, 0);
        }
        return span;
    }

    private ReadOnlyList<BytecodeModule.ConstantPoolEntry> dedupeConstPool(
            final ReadOnlyList<BytecodeModule.ConstantPoolEntry> input) {
        if (input == null || input.isEmpty()) {
            return ReadOnlyList.empty();
        }
        final var ordered = new LinkedHashSet<BytecodeModule.ConstantPoolEntry>(input.size());
        for (final var constant : input) {
            if (constant != null) {
                ordered.add(constant);
            }
        }
        return ReadOnlyList.wrap(ordered.stream().toList());
    }

    private ReadOnlyList<BytecodeModule.Export> dedupeExports(
            final ReadOnlyList<BytecodeModule.Export> input) {
        if (input == null || input.isEmpty()) {
            return ReadOnlyList.empty();
        }
        final var ordered = new LinkedHashSet<BytecodeModule.Export>(input.size());
        for (final var export : input) {
            if (export != null) {
                ordered.add(export);
            }
        }
        return ReadOnlyList.wrap(ordered.stream().toList());
    }

    private record SyscallIdentity(
            String module,
            String name,
            int version) {
    }

    public record EmissionPlan(
            int version,
            ReadOnlyList<BytecodeModule.ConstantPoolEntry> constPool,
            ReadOnlyList<BytecodeModule.Export> exports,
            ReadOnlyList<FunctionPlan> functions,
        p.studio.compiler.models.registry.IRRegistry registry) {
    public EmissionPlan(
            int version,
            ReadOnlyList<BytecodeModule.ConstantPoolEntry> constPool,
            ReadOnlyList<BytecodeModule.Export> exports,
            ReadOnlyList<FunctionPlan> functions) {
        this(version, constPool, exports, functions, p.studio.compiler.models.registry.IRRegistry.empty());
    }

        public EmissionPlan {
            constPool = constPool == null ? ReadOnlyList.empty() : constPool;
            exports = exports == null ? ReadOnlyList.empty() : exports;
            functions = functions == null ? ReadOnlyList.empty() : functions;
        }

        public static EmissionPlan empty() {
            return new EmissionPlan(0, ReadOnlyList.empty(), ReadOnlyList.empty(), ReadOnlyList.empty());
        }
    }

    public record FunctionPlan(
            String name,
            int paramSlots,
            int localSlots,
            int returnSlots,
            int maxStackSlots,
            ReadOnlyList<Operation> operations,
        p.studio.compiler.models.registry.IRRegistry.FunctionMetadata metadata,
        String moduleName,
        SourceAttribution attribution,
        java.util.Map<String, Object> semanticFacts) {
    public FunctionPlan(String name, int paramSlots, int localSlots, int returnSlots, int maxStackSlots,
                        ReadOnlyList<Operation> operations,
                        p.studio.compiler.models.registry.IRRegistry.FunctionMetadata metadata, String moduleName, SourceAttribution attribution) {
        this(name, paramSlots, localSlots, returnSlots, maxStackSlots, operations, metadata, moduleName, attribution, java.util.Map.of());
    }
    public FunctionPlan(String name, int paramSlots, int localSlots, int returnSlots, int maxStackSlots,
                        ReadOnlyList<Operation> operations,
                        p.studio.compiler.models.registry.IRRegistry.FunctionMetadata metadata) {
        this(name, paramSlots, localSlots, returnSlots, maxStackSlots, operations, metadata, null, null);
    }
    public FunctionPlan(
            String name,
            int paramSlots,
            int localSlots,
            int returnSlots,
            int maxStackSlots,
            ReadOnlyList<Operation> operations) {
        this(name, paramSlots, localSlots, returnSlots, maxStackSlots, operations, paramSlots == 0 && returnSlots == 0 ? p.studio.compiler.models.registry.IRRegistry.FunctionMetadata.empty() : null);
    }

        public FunctionPlan {
            Objects.requireNonNull(name, "name");
            operations = operations == null ? ReadOnlyList.empty() : operations;
            semanticFacts = p.studio.utilities.json.ImmutableJson.object(semanticFacts);
        }
    }

    public enum OperationKind {
        REGISTRY,
        HALT,
        TRAP,
        TRAP_CAUSE,
        RET,
        PUSH_CONST,
        POP,
        GET_LOCAL,
        GET_GLOBAL,
        SET_LOCAL,
        SET_GLOBAL,
        PUSH_BOOL,
        ROM_ASSET, ROM_READ_I32, ROM_READ_STR, ROM_READ_REF, ROM_ARRAY_I32, ROM_ARRAY_REF, ROM_ARRAY_LEN, ROM_ARRAY_GET_I32, ROM_ARRAY_GET_REF, ROM_MAP_STR_I32, ROM_MAP_STR_REF, ROM_MAP_FIND_I32, ROM_MAP_FIND_REF,
        PUSH_I32,
        ADD,
        SUB,
        MUL,
        DIV,
        MOD,
        EQ,
        NEQ,
        LT,
        LTE,
        GT,
        GTE,
        AND,
        OR,
        NOT,
        NEG,
        CALL_FUNC,
        JMP,
        JMP_IF_TRUE,
        JMP_IF_FALSE,
        HOSTCALL,
        RAW_SYSCALL,
        INTRINSIC,
    }

    public record Operation(
            OperationKind kind,
            int immediate,
            BytecodeModule.SyscallDecl syscallDecl,
            Integer expectedArgSlots,
            Integer expectedRetSlots,
            BytecodeModule.SourceSpan span,
            p.studio.compiler.backend.irvm.IRVMInstruction registryInstruction,
            SourceAttribution attribution) {
        public Operation(OperationKind kind, int immediate, BytecodeModule.SyscallDecl syscallDecl,
                         Integer expectedArgSlots, Integer expectedRetSlots, BytecodeModule.SourceSpan span,
                         p.studio.compiler.backend.irvm.IRVMInstruction registryInstruction) {
            this(kind, immediate, syscallDecl, expectedArgSlots, expectedRetSlots, span, registryInstruction,
                    SourceAttribution.source(span == null || span.fileId() < 0 ? null
                            : new Span(new FileId(span.fileId()),
                                    span.start(), span.end())));
        }
        public Operation(
            OperationKind kind,
            int immediate,
            BytecodeModule.SyscallDecl syscallDecl,
            Integer expectedArgSlots,
            Integer expectedRetSlots,
            BytecodeModule.SourceSpan span) {
            this(kind, immediate, syscallDecl, expectedArgSlots, expectedRetSlots, span, null);
        }

        public Operation {
            Objects.requireNonNull(kind, "kind");
            attribution = attribution == null
                    ? SourceAttribution.unknown("no-source-span") : attribution;
        }

        public Operation withAttribution(SourceAttribution origin) {
            return new Operation(kind, immediate, syscallDecl, expectedArgSlots, expectedRetSlots, span, registryInstruction, origin);
        }

        public static Operation halt() {
            return halt(null);
        }

        public static Operation halt(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.HALT, 0, null, null, null, span);
        }

        public static Operation trap() { return trap(null); }

        public static Operation trap(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.TRAP, 0, null, null, null, span);
        }

        public static Operation trapCause(int cause, BytecodeModule.SourceSpan span) {
            if (cause < 1 || cause > 65535) throw new IllegalArgumentException("Invalid trap cause");
            return new Operation(OperationKind.TRAP_CAUSE, cause, null, null, null, span);
        }

        public static Operation ret() {
            return ret(null);
        }

        public static Operation ret(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.RET, 0, null, null, null, span);
        }

        public static Operation intrinsic(final int intrinsicId) {
            return intrinsic(intrinsicId, null);
        }

        public static Operation intrinsic(final int intrinsicId, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.INTRINSIC, intrinsicId, null, null, null, span);
        }

        public static Operation intrinsic(
                final int intrinsicId,
                final Integer expectedArgSlots,
                final Integer expectedRetSlots,
                final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.INTRINSIC, intrinsicId, null, expectedArgSlots, expectedRetSlots, span);
        }

        public static Operation callFunc(final int funcId) {
            return callFunc(funcId, null);
        }

        public static Operation callFunc(final int funcId, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.CALL_FUNC, funcId, null, null, null, span);
        }

        public static Operation pushConst(final int constPoolIndex, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.PUSH_CONST, constPoolIndex, null, null, null, span);
        }

        public static Operation pop(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.POP, 0, null, null, null, span);
        }

        public static Operation getLocal(final int slot, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.GET_LOCAL, slot, null, null, null, span);
        }

        public static Operation getGlobal(final int slot, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.GET_GLOBAL, slot, null, null, null, span);
        }

        public static Operation setLocal(final int slot, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.SET_LOCAL, slot, null, null, null, span);
        }

        public static Operation setGlobal(final int slot, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.SET_GLOBAL, slot, null, null, null, span);
        }

        public static Operation pushBool(final boolean value, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.PUSH_BOOL, value ? 1 : 0, null, null, null, span);
        }

        public static Operation rom(OperationKind kind, int value, BytecodeModule.SourceSpan span) {
            return new Operation(kind,
                    value, null, null, null, span);
        }

        public static Operation pushI32(final int value, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.PUSH_I32, value, null, null, null, span);
        }

        public static Operation add(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.ADD, 0, null, null, null, span);
        }

        public static Operation sub(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.SUB, 0, null, null, null, span);
        }

        public static Operation mul(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.MUL, 0, null, null, null, span);
        }

        public static Operation div(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.DIV, 0, null, null, null, span);
        }

        public static Operation mod(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.MOD, 0, null, null, null, span);
        }

        public static Operation eq(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.EQ, 0, null, null, null, span);
        }

        public static Operation neq(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.NEQ, 0, null, null, null, span);
        }

        public static Operation lt(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.LT, 0, null, null, null, span);
        }

        public static Operation lte(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.LTE, 0, null, null, null, span);
        }

        public static Operation gt(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.GT, 0, null, null, null, span);
        }

        public static Operation gte(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.GTE, 0, null, null, null, span);
        }

        public static Operation and(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.AND, 0, null, null, null, span);
        }

        public static Operation or(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.OR, 0, null, null, null, span);
        }

        public static Operation not(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.NOT, 0, null, null, null, span);
        }

        public static Operation neg(final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.NEG, 0, null, null, null, span);
        }

        public static Operation hostcall(
                final BytecodeModule.SyscallDecl decl,
                final Integer expectedArgSlots,
                final Integer expectedRetSlots) {
            return hostcall(decl, expectedArgSlots, expectedRetSlots, null);
        }

        public static Operation hostcall(
                final BytecodeModule.SyscallDecl decl,
                final Integer expectedArgSlots,
                final Integer expectedRetSlots,
                final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.HOSTCALL, 0, decl, expectedArgSlots, expectedRetSlots, span);
        }

        public static Operation jmp(final int targetPc, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.JMP, targetPc, null, null, null, span);
        }

        public static Operation jmpIfTrue(final int targetPc, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.JMP_IF_TRUE, targetPc, null, null, null, span);
        }

        public static Operation jmpIfFalse(final int targetPc, final BytecodeModule.SourceSpan span) {
            return new Operation(OperationKind.JMP_IF_FALSE, targetPc, null, null, null, span);
        }

        public static Operation rawSyscall(final int syscallId) {
            return new Operation(OperationKind.RAW_SYSCALL, syscallId, null, null, null, null);
        }
    }
}
