package p.studio.compiler.backend.bytecode;

import p.studio.utilities.structures.ReadOnlyList;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Objects;
import p.studio.compiler.models.IRRomAsset;

public record BytecodeModule(
        int version,
        ReadOnlyList<ConstantPoolEntry> constPool,
        ReadOnlyList<FunctionMeta> functions,
        byte[] code,
        DebugInfo debugInfo,
        ReadOnlyList<Export> exports,
        ReadOnlyList<SyscallDecl> syscalls,
        p.studio.compiler.models.registry.IRRegistry registry,
        ReadOnlyList<IntrinsicSignature> intrinsicSignatures,
        ReadOnlyList<IRRomAsset> romAssets) {
    public BytecodeModule(
        int version,
        ReadOnlyList<ConstantPoolEntry> constPool,
        ReadOnlyList<FunctionMeta> functions,
        byte[] code,
        DebugInfo debugInfo,
        ReadOnlyList<Export> exports,
        ReadOnlyList<SyscallDecl> syscalls,
        p.studio.compiler.models.registry.IRRegistry registry,
        ReadOnlyList<IntrinsicSignature> intrinsicSignatures) {
        this(version, constPool, functions, code, debugInfo, exports, syscalls, registry, intrinsicSignatures, ReadOnlyList.empty());
    }

    public BytecodeModule withRomAssets(ReadOnlyList<IRRomAsset> assets) {
        return new BytecodeModule(version, constPool, functions, code, debugInfo, exports, syscalls, registry, intrinsicSignatures, assets);
    }

    public BytecodeModule(
        int version,
        ReadOnlyList<ConstantPoolEntry> constPool,
        ReadOnlyList<FunctionMeta> functions,
        byte[] code,
        DebugInfo debugInfo,
        ReadOnlyList<Export> exports,
        ReadOnlyList<SyscallDecl> syscalls,
        p.studio.compiler.models.registry.IRRegistry registry) {
        this(version, constPool, functions, code, debugInfo, exports, syscalls, registry, ReadOnlyList.empty());
    }

    public BytecodeModule(
        int version,
        ReadOnlyList<ConstantPoolEntry> constPool,
        ReadOnlyList<FunctionMeta> functions,
        byte[] code,
        DebugInfo debugInfo,
        ReadOnlyList<Export> exports,
        ReadOnlyList<SyscallDecl> syscalls) {
        this(version, constPool, functions, code, debugInfo, exports, syscalls, p.studio.compiler.models.registry.IRRegistry.empty());
    }


    public record IntrinsicSignature(int id, int argumentSlots, int resultSlots) {}

    public BytecodeModule {
        romAssets = romAssets == null ? ReadOnlyList.empty() : ReadOnlyList.wrap(romAssets.asList());
        intrinsicSignatures = intrinsicSignatures == null ? ReadOnlyList.empty() : ReadOnlyList.wrap(intrinsicSignatures.asList());
        registry = registry == null ? p.studio.compiler.models.registry.IRRegistry.empty() : registry;
        constPool = constPool == null ? ReadOnlyList.empty() : constPool;
        if (romAssets.stream().anyMatch(asset -> !asset.stringFields().isEmpty())) {
            var pool = new ArrayList<>(constPool.asList());
            var indices = new HashMap<String, Integer>();
            for (int i = 0; i < pool.size(); i++) {
                if (pool.get(i) instanceof StringConstant text) indices.putIfAbsent(text.value(), i);
            }
            var linked = new ArrayList<IRRomAsset>();
            for (var asset : romAssets) {
                if (asset.stringFields().isEmpty()) {
                    linked.add(asset);
                    continue;
                }
                var bytes = ByteBuffer.wrap(asset.bytes()).order(ByteOrder.LITTLE_ENDIAN);
                for (var field : asset.stringFields()) {
                    int index = indices.computeIfAbsent(field.text(), value -> {
                        pool.add(new StringConstant(value));
                        return pool.size() - 1;
                    });
                    bytes.putInt(field.offset(), index);
                }
                linked.add(new IRRomAsset(asset.assetId(), bytes.array()));
            }
            constPool = ReadOnlyList.wrap(pool);
            romAssets = ReadOnlyList.wrap(linked);
        }
        functions = functions == null ? ReadOnlyList.empty() : functions;
        code = code == null ? new byte[0] : code.clone();
        exports = exports == null ? ReadOnlyList.empty() : exports;
        syscalls = syscalls == null ? ReadOnlyList.empty() : syscalls;
    }

    public static BytecodeModule empty() {
        return new BytecodeModule(
                0,
                ReadOnlyList.empty(),
                ReadOnlyList.empty(),
                new byte[0],
                null,
                ReadOnlyList.empty(),
                ReadOnlyList.empty());
    }

    public byte[] serialize() {
        return PbxRegistryWriter.write(this);
    }

    public sealed interface ConstantPoolEntry permits NullConstant, Int64Constant, Float64Constant, BooleanConstant, StringConstant, Int32Constant {
    }

    public record NullConstant() implements ConstantPoolEntry {
    }

    public record Int64Constant(
            long value) implements ConstantPoolEntry {
    }

    public record Float64Constant(
            double value) implements ConstantPoolEntry {
    }

    public record BooleanConstant(
            boolean value) implements ConstantPoolEntry {
    }

    public record StringConstant(
            String value) implements ConstantPoolEntry {
        public StringConstant {
            Objects.requireNonNull(value, "value");
            if (value.length() > Integer.MAX_VALUE / 4) {
                throw new BytecodeMarshalingException(
                        BytecodeMarshalingErrorCode.MARSHAL_FORMAT_STRING_TOO_LONG,
                        "constant string is too large");
            }
        }

        public byte[] utf8() {
            return value.getBytes(StandardCharsets.UTF_8);
        }
    }

    public record Int32Constant(
            int value) implements ConstantPoolEntry {
    }

    public record FunctionMeta(
            int codeOffset,
            int codeLen,
            int paramSlots,
            int localSlots,
            int returnSlots,
            int maxStackSlots,
        p.studio.compiler.models.registry.IRRegistry.FunctionMetadata metadata) {
    public FunctionMeta(
            int codeOffset,
            int codeLen,
            int paramSlots,
            int localSlots,
            int returnSlots,
            int maxStackSlots) {
        this(codeOffset, codeLen, paramSlots, localSlots, returnSlots, maxStackSlots, paramSlots == 0 && returnSlots == 0 ? p.studio.compiler.models.registry.IRRegistry.FunctionMetadata.empty() : null);
    }

    }

    public record SourceSpan(
            int fileId,
            int start,
            int end) {
    }

    public record PcToSpan(
            int pc,
            SourceSpan span) {
    }

    public record FunctionName(
            int funcIdx,
            String name) {
        public FunctionName {
            Objects.requireNonNull(name, "name");
        }

        public byte[] utf8Name() {
            return name.getBytes(StandardCharsets.UTF_8);
        }
    }

    public record DebugInfo(
            ReadOnlyList<PcToSpan> pcToSpan,
            ReadOnlyList<FunctionName> functionNames) {
        public DebugInfo {
            pcToSpan = pcToSpan == null ? ReadOnlyList.empty() : pcToSpan;
            functionNames = functionNames == null ? ReadOnlyList.empty() : functionNames;
        }
    }

    public record Export(
            String symbol,
            int funcIdx) {
        public Export {
            Objects.requireNonNull(symbol, "symbol");
        }

        public byte[] utf8Symbol() {
            return symbol.getBytes(StandardCharsets.UTF_8);
        }
    }

    public record SyscallDecl(
            String module,
            String name,
            int version,
            int argSlots,
            int retSlots) {
        public SyscallDecl {
            Objects.requireNonNull(module, "module");
            Objects.requireNonNull(name, "name");
        }

        public byte[] utf8Module() {
            return module.getBytes(StandardCharsets.UTF_8);
        }

        public byte[] utf8Name() {
            return name.getBytes(StandardCharsets.UTF_8);
        }
    }
}
