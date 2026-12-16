package p.studio.compiler.backend.irvm;

import p.studio.compiler.backend.bytecode.BytecodeModule;
import p.studio.utilities.structures.ReadOnlyList;

import java.util.List;
import java.util.Optional;

/** Runtime constants are ordered value groups, independent of intrinsic identities. */
public enum IRVMBuiltinConstantDefinition {
    COLOR_BLACK("color", "black", 1, Slot.integer(255)),
    COLOR_BLUE("color", "blue", 1, Slot.integer(65535)),
    COLOR_CYAN("color", "cyan", 1, Slot.integer(16777215)),
    COLOR_GRAY("color", "gray", 1, Slot.integer(2155905279L)),
    COLOR_GREEN("color", "green", 1, Slot.integer(16711935)),
    COLOR_INDIGO("color", "indigo", 1, Slot.integer(1258324735)),
    COLOR_MAGENTA("color", "magenta", 1, Slot.integer(4278255615L)),
    COLOR_ORANGE("color", "orange", 1, Slot.integer(4286578943L)),
    COLOR_RED("color", "red", 1, Slot.integer(4278190335L)),
    COLOR_TRANSPARENT("color", "transparent", 1, Slot.integer(0)),
    COLOR_WHITE("color", "white", 1, Slot.integer(4294967295L)),
    COLOR_YELLOW("color", "yellow", 1, Slot.integer(4294902015L)),
    MATHF_PI("mathf", "pi", 1, Slot.floating(0x400921FB54442D18L)),
    MATHF_TAU("mathf", "tau", 1, Slot.floating(0x401921FB54442D18L)),
    VEC2_ZERO("vec2", "zero", 1, Slot.floating(0), Slot.floating(0));

    private final String target;
    private final String constantName;
    private final long version;
    private final List<Slot> slots;

    IRVMBuiltinConstantDefinition(String target, String name, long version, Slot... slots) {
        this.target = target;
        this.constantName = name;
        this.version = version;
        this.slots = List.of(slots);
    }

    public String target() { return target; }
    public String constantName() { return constantName; }
    public long version() { return version; }
    public List<Slot> slots() { return slots; }

    public static Optional<IRVMBuiltinConstantDefinition> resolve(String target, String name, long version) {
        for (var definition : values()) {
            if (definition.target.equals(target) && definition.constantName.equals(name) && definition.version == version) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    public ReadOnlyList<BytecodeModule.ConstantPoolEntry> materialize() {
        return ReadOnlyList.wrap(slots.stream().map(Slot::materialize).toList());
    }

    public record Slot(IRVMIntrinsicDefinition.Carrier carrier, long bitsOrValue) {
        public Slot {
            if (carrier != IRVMIntrinsicDefinition.Carrier.INT64 && carrier != IRVMIntrinsicDefinition.Carrier.FLOAT) {
                throw new IllegalArgumentException("unsupported canonical constant carrier: " + carrier);
            }
            if (carrier == IRVMIntrinsicDefinition.Carrier.FLOAT && !Double.isFinite(Double.longBitsToDouble(bitsOrValue))) {
                throw new IllegalArgumentException("nonfinite canonical constant");
            }
        }
        static Slot integer(long value) { return new Slot(IRVMIntrinsicDefinition.Carrier.INT64, value); }
        static Slot floating(long bits) { return new Slot(IRVMIntrinsicDefinition.Carrier.FLOAT, bits); }
        public BytecodeModule.ConstantPoolEntry materialize() {
            return carrier == IRVMIntrinsicDefinition.Carrier.FLOAT
                    ? new BytecodeModule.Float64Constant(Double.longBitsToDouble(bitsOrValue))
                    : new BytecodeModule.Int64Constant(bitsOrValue);
        }
    }
}
