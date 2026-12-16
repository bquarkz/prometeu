package p.studio.compiler.irbackend.protobuf;

import static p.studio.compiler.irbackend.protobuf.WireSupport.*;

import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.IRBackendExecutableFunction.*;
import p.studio.compiler.models.registry.IRRegistry;
import p.studio.compiler.models.registry.IRRegistryInstruction;
import p.studio.compiler.source.identifiers.*;

final class InstructionCodec {
    private InstructionCodec() {}

    private static final java.util.Set<InstructionKind> SIMPLE =
            java.util.EnumSet.of(
                    InstructionKind.PUSH_NULL,
                    InstructionKind.POP,
                    InstructionKind.ADD,
                    InstructionKind.SUB,
                    InstructionKind.MUL,
                    InstructionKind.DIV,
                    InstructionKind.MOD,
                    InstructionKind.EQ,
                    InstructionKind.NEQ,
                    InstructionKind.LT,
                    InstructionKind.LTE,
                    InstructionKind.GT,
                    InstructionKind.GTE,
                    InstructionKind.AND,
                    InstructionKind.OR,
                    InstructionKind.NOT,
                    InstructionKind.NEG,
                    InstructionKind.HALT,
                    InstructionKind.TRAP,
                    InstructionKind.RET,
                    InstructionKind.ROM_ARRAY_LEN,
                    InstructionKind.ROM_ARRAY_GET_I32,
                    InstructionKind.ROM_ARRAY_GET_REF,
                    InstructionKind.ROM_MAP_FIND_I32,
                    InstructionKind.ROM_MAP_FIND_REF);
    private static final java.util.Set<InstructionKind> INDEXED =
            java.util.EnumSet.of(
                    InstructionKind.GET_LOCAL,
                    InstructionKind.SET_LOCAL,
                    InstructionKind.GET_GLOBAL,
                    InstructionKind.SET_GLOBAL,
                    InstructionKind.TRAP_CAUSE,
                    InstructionKind.ROM_ASSET,
                    InstructionKind.ROM_READ_I32,
                    InstructionKind.ROM_READ_STR,
                    InstructionKind.ROM_READ_REF,
                    InstructionKind.ROM_ARRAY_I32,
                    InstructionKind.ROM_ARRAY_REF,
                    InstructionKind.ROM_MAP_STR_I32,
                    InstructionKind.ROM_MAP_STR_REF);
    private static final java.util.Set<InstructionKind> BRANCH =
            java.util.EnumSet.of(
                    InstructionKind.LABEL,
                    InstructionKind.JMP,
                    InstructionKind.JMP_IF_TRUE,
                    InstructionKind.JMP_IF_FALSE);

    static IRBackendWire.HostCall host(HostCallMetadata h) {
        return IRBackendWire.HostCall.newBuilder()
                .setModule(h.module())
                .setName(h.name())
                .setVersion(h.version())
                .setArgSlots(h.argSlots())
                .setRetSlots(h.retSlots())
                .build();
    }

    static HostCallMetadata host(IRBackendWire.HostCall h) {
        require(
                h.hasVersion()
                        && h.hasArgSlots()
                        && h.hasRetSlots()
                        && h.getVersion() >= 0
                        && h.getArgSlots() >= 0
                        && h.getRetSlots() >= 0,
                "invalid host call");
        return new HostCallMetadata(
                h.getModule(), h.getName(), h.getVersion(), h.getArgSlots(), h.getRetSlots());
    }

    static IRBackendWire.Instruction encode(Instruction i) {
        var b = IRBackendWire.Instruction.newBuilder().setSpan(span(i.span()));
        var k = i.kind();
        if (SIMPLE.contains(k))
            b.setSimple(
                    IRBackendWire.SimpleOp.newBuilder()
                            .setOperation(IRBackendWire.Operation.valueOf(k.name())));
        else if (INDEXED.contains(k)) {
            int index =
                    switch (k) {
                        case GET_LOCAL, SET_LOCAL, GET_GLOBAL, SET_GLOBAL -> i.expectedArgSlots();
                        default -> Integer.parseInt(i.label());
                    };
            b.setIndexed(
                    IRBackendWire.IndexedOp.newBuilder()
                            .setOperation(IRBackendWire.Operation.valueOf(k.name()))
                            .setIndex(index));
        } else if (BRANCH.contains(k))
            b.setBranch(
                    IRBackendWire.Branch.newBuilder()
                            .setOperation(IRBackendWire.Operation.valueOf(k.name()))
                            .setLabel(k == InstructionKind.LABEL ? i.label() : i.targetLabel()));
        else
            switch (k) {
                case PUSH_I32 ->
                        b.setPushI32(
                                IRBackendWire.Integer32.newBuilder()
                                        .setValue(Integer.parseInt(i.label())));
                case PUSH_I64 ->
                        b.setPushI64(
                                IRBackendWire.Integer64.newBuilder()
                                        .setValue(Long.parseLong(i.label())));
                case PUSH_F64 ->
                        b.setPushF64(
                                IRBackendWire.Float64.newBuilder()
                                        .setBits(
                                                Double.doubleToRawLongBits(
                                                        Double.parseDouble(i.label()))));
                case PUSH_BOOL ->
                        b.setPushBool(
                                IRBackendWire.Boolean.newBuilder()
                                        .setValue(
                                                i.label().trim().equalsIgnoreCase("true")
                                                        || i.label().trim().equals("1")));
                case PUSH_CONST ->
                        b.setPushConst(IRBackendWire.Text.newBuilder().setValue(i.label()));
                case BUILTIN_CONST ->
                        b.setBuiltinConst(
                                IRBackendWire.BuiltinConstant.newBuilder()
                                        .setTarget(i.label())
                                        .setRetSlots(i.expectedRetSlots()));
                case CALL_FUNC -> {
                    var x =
                            IRBackendWire.FunctionCall.newBuilder()
                                    .setCallableId(i.calleeCallableId().getIndex());
                    if (!i.calleeModuleId().isNone()) x.setModuleId(i.calleeModuleId().getIndex());
                    if (!i.calleeCallableName().isEmpty()) x.setName(i.calleeCallableName());
                    if (i.expectedArgSlots() != null) x.setArgSlots(i.expectedArgSlots());
                    if (i.expectedRetSlots() != null) x.setRetSlots(i.expectedRetSlots());
                    b.setCallFunction(x);
                }
                case CALL_HOST -> {
                    var x = IRBackendWire.HostInvocation.newBuilder().setTarget(host(i.hostCall()));
                    if (i.expectedArgSlots() != null) x.setArgSlots(i.expectedArgSlots());
                    if (i.expectedRetSlots() != null) x.setRetSlots(i.expectedRetSlots());
                    b.setCallHost(x);
                }
                case CALL_INTRINSIC -> {
                    var h = i.intrinsicCall();
                    var x =
                            IRBackendWire.IntrinsicCall.newBuilder()
                                    .setName(h.canonicalName())
                                    .setVersion(h.canonicalVersion())
                                    .setId(h.intrinsicId().getIndex());
                    if (i.expectedArgSlots() != null) x.setArgSlots(i.expectedArgSlots());
                    if (i.expectedRetSlots() != null) x.setRetSlots(i.expectedRetSlots());
                    b.setCallIntrinsic(x);
                }
                case REGISTRY -> {
                    var r = i.registryInstruction();
                    var x =
                            IRBackendWire.RegistryOp.newBuilder()
                                    .setOperation(
                                            IRBackendWire.RegistryOperation.valueOf(
                                                    r.kind().name()))
                                    .setMember(r.member());
                    if (r.type() != null) x.setType(r.type().declarationKey());
                    if (r.targetType() != null) x.setTargetType(r.targetType().declarationKey());
                    if (r.function() != null) x.setFunctionId(r.function().getIndex());
                    if (i.expectedArgSlots() != null) x.setArgSlots(i.expectedArgSlots());
                    if (i.expectedRetSlots() != null) x.setRetSlots(i.expectedRetSlots());
                    b.setRegistry(x);
                }
                default -> throw new IllegalArgumentException("unsupported instruction " + k);
            }
        return b.build();
    }

    static Instruction decode(IRBackendWire.Instruction w) {
        require(w.hasSpan(), "missing instruction span");
        var span = decodeSpan(w.getSpan());
        InstructionKind k;
        String label = "", target = "", name = "";
        ModuleId module = ModuleId.none();
        CallableId callee = null;
        HostCallMetadata host = null;
        IntrinsicCallMetadata intrinsic = null;
        Integer args = null, ret = null;
        IRRegistryInstruction registry = null;
        switch (w.getOperationCase()) {
            case SIMPLE -> {
                k = kind(w.getSimple().getOperation());
                require(SIMPLE.contains(k), "invalid simple operation");
            }
            case INDEXED -> {
                var x = w.getIndexed();
                k = kind(x.getOperation());
                require(INDEXED.contains(k) && x.hasIndex(), "invalid indexed operation");
                if (k == InstructionKind.GET_LOCAL
                        || k == InstructionKind.SET_LOCAL
                        || k == InstructionKind.GET_GLOBAL
                        || k == InstructionKind.SET_GLOBAL) args = x.getIndex();
                else label = Integer.toString(x.getIndex());
            }
            case BRANCH -> {
                var x = w.getBranch();
                k = kind(x.getOperation());
                require(BRANCH.contains(k) && !x.getLabel().isBlank(), "invalid branch operation");
                if (k == InstructionKind.LABEL) label = x.getLabel();
                else target = x.getLabel();
            }
            case PUSH_I32 -> {
                require(w.getPushI32().hasValue(), "missing i32");
                k = InstructionKind.PUSH_I32;
                label = Integer.toString(w.getPushI32().getValue());
            }
            case PUSH_I64 -> {
                require(w.getPushI64().hasValue(), "missing i64");
                k = InstructionKind.PUSH_I64;
                label = Long.toString(w.getPushI64().getValue());
            }
            case PUSH_F64 -> {
                require(w.getPushF64().hasBits(), "missing f64");
                var value = Double.longBitsToDouble(w.getPushF64().getBits());
                require(Double.isFinite(value), "non-finite f64");
                k = InstructionKind.PUSH_F64;
                label = Double.toString(value);
            }
            case PUSH_BOOL -> {
                require(w.getPushBool().hasValue(), "missing bool");
                k = InstructionKind.PUSH_BOOL;
                label = Boolean.toString(w.getPushBool().getValue());
            }
            case PUSH_CONST -> {
                require(w.getPushConst().hasValue(), "missing string");
                k = InstructionKind.PUSH_CONST;
                label = w.getPushConst().getValue();
            }
            case BUILTIN_CONST -> {
                var x = w.getBuiltinConst();
                require(x.hasRetSlots() && x.getRetSlots() > 0, "invalid builtin width");
                k = InstructionKind.BUILTIN_CONST;
                label = x.getTarget();
                ret = x.getRetSlots();
            }
            case CALL_FUNCTION -> {
                var x = w.getCallFunction();
                require(x.hasCallableId() && x.getCallableId() >= 0, "invalid callable id");
                require(!x.hasModuleId() || x.getModuleId() >= 0, "noncanonical absent module");
                require(
                        !x.hasName() || !x.getName().isEmpty(),
                        "noncanonical absent callable name");
                k = InstructionKind.CALL_FUNC;
                callee = new CallableId(x.getCallableId());
                if (x.hasModuleId()) module = module(x.getModuleId());
                if (x.hasName()) name = x.getName();
                args = x.hasArgSlots() ? nonnegative(x.getArgSlots()) : null;
                ret = x.hasRetSlots() ? nonnegative(x.getRetSlots()) : null;
            }
            case CALL_HOST -> {
                var x = w.getCallHost();
                require(x.hasTarget(), "missing host target");
                k = InstructionKind.CALL_HOST;
                host = host(x.getTarget());
                args = x.hasArgSlots() ? nonnegative(x.getArgSlots()) : null;
                ret = x.hasRetSlots() ? nonnegative(x.getRetSlots()) : null;
            }
            case CALL_INTRINSIC -> {
                var x = w.getCallIntrinsic();
                require(
                        x.hasVersion() && x.getVersion() >= 0 && x.hasId() && x.getId() >= 0,
                        "invalid intrinsic id/version");
                k = InstructionKind.CALL_INTRINSIC;
                intrinsic =
                        new IntrinsicCallMetadata(
                                x.getName(), x.getVersion(), new IntrinsicId(x.getId()));
                args = x.hasArgSlots() ? nonnegative(x.getArgSlots()) : null;
                ret = x.hasRetSlots() ? nonnegative(x.getRetSlots()) : null;
            }
            case REGISTRY -> {
                var x = w.getRegistry();
                require(
                        x.getOperation() != IRBackendWire.RegistryOperation.UNRECOGNIZED
                                && x.getOperation()
                                        != IRBackendWire.RegistryOperation
                                                .REGISTRY_OPERATION_UNSPECIFIED
                                && x.hasMember(),
                        "invalid registry operation");
                k = InstructionKind.REGISTRY;
                registry =
                        new IRRegistryInstruction(
                                IRRegistryInstruction.Kind.valueOf(x.getOperation().name()),
                                x.hasType() ? new IRRegistry.TypeRef(x.getType()) : null,
                                x.hasTargetType()
                                        ? new IRRegistry.TypeRef(x.getTargetType())
                                        : null,
                                x.hasFunctionId()
                                        ? new CallableId(nonnegative(x.getFunctionId()))
                                        : null,
                                nonnegative(x.getMember()));
                args = x.hasArgSlots() ? nonnegative(x.getArgSlots()) : null;
                ret = x.hasRetSlots() ? nonnegative(x.getRetSlots()) : null;
            }
            case OPERATION_NOT_SET ->
                    throw new IllegalArgumentException("missing instruction operation");
            default -> throw new IllegalArgumentException("unknown instruction operation");
        }
        return new Instruction(
                k, module, name, callee, host, intrinsic, label, target, args, ret, span, registry);
    }

    private static InstructionKind kind(IRBackendWire.Operation op) {
        require(
                op != IRBackendWire.Operation.UNRECOGNIZED
                        && op != IRBackendWire.Operation.OPERATION_UNSPECIFIED,
                "unknown operation");
        return InstructionKind.valueOf(op.name());
    }

    private static int nonnegative(int n) {
        require(n >= 0, "integer outside supported range");
        return n;
    }
}
