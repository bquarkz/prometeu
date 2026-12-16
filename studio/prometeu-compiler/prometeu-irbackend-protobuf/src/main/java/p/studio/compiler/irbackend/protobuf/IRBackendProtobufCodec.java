package p.studio.compiler.irbackend.protobuf;

import static p.studio.compiler.irbackend.protobuf.WireSupport.require;

import com.google.protobuf.ByteString;
import com.google.protobuf.Message;

import p.studio.compiler.irbackend.protobuf.wire.IRBackendWire;
import p.studio.compiler.models.IRBackend;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Properties;

/** Structural wire codec; executable semantics must be admitted by the backend.
 * No serialized contract is promised stable. */
public final class IRBackendProtobufCodec {
    private static final int MAX_BYTES = 64 * 1024 * 1024;
    private static final String CATALOG = "/runtime-catalog/compiler/";

    public byte[] encode(IRBackend backend, String vmProfile) {
        require(vmProfile != null && !vmProfile.isBlank(), "explicit VM profile required");
        return encodeStructural(backend, vmProfile);
    }

    /** Encode the graph without running the Java backend. */
    public byte[] encodeStructural(IRBackend backend, String vmProfile) {
        require(vmProfile != null && !vmProfile.isBlank(), "explicit VM profile required");
        var envelope =
                IRBackendWire.Envelope.newBuilder()
                        .setCompatibility(compatibility(vmProfile))
                        .setBackend(GraphCodec.encode(backend))
                        .build();
        rejectUnknown(envelope);
        // Never publish an envelope that our own strict reader cannot reconstruct.
        GraphCodec.decode(envelope.getBackend());
        byte[] bytes = envelope.toByteArray();
        require(bytes.length <= MAX_BYTES, "interchange size limit");
        return bytes;
    }

    public IRBackend decode(byte[] wire, String expectedVmProfile) {
        require(wire != null && wire.length <= MAX_BYTES, "invalid interchange size");
        require(
                expectedVmProfile != null && !expectedVmProfile.isBlank(),
                "explicit VM profile required");
        try {
            var envelope = IRBackendWire.Envelope.parseFrom(wire);
            rejectUnknown(envelope);
            require(
                    envelope.hasCompatibility() && envelope.hasBackend(),
                    "missing envelope fields");
            var c = envelope.getCompatibility();
            require(
                    c.hasSchemaVersion()
                            && c.getSchemaVersion() == 1
                            && c.hasPbxVersion()
                            && c.getPbxVersion() == 0
                            && c.hasVmProfile()
                            && c.getVmProfile().equals(expectedVmProfile),
                    "incompatible schema, PBX or VM profile");
            require(
                    c.getIntrinsicsSha256().size() == 32 && c.getConstantsSha256().size() == 32,
                    "missing catalog fingerprints");
            var expected = compatibility(expectedVmProfile);
            require(
                    c.getIntrinsicsSha256().equals(expected.getIntrinsicsSha256())
                            && c.getConstantsSha256().equals(expected.getConstantsSha256()),
                    "catalog fingerprint mismatch");
            var graph = GraphCodec.decode(envelope.getBackend());
            return graph;
        } catch (com.google.protobuf.InvalidProtocolBufferException e) {
            throw new IllegalArgumentException("malformed protobuf envelope", e);
        }
    }

    private static IRBackendWire.Compatibility compatibility(String profile) {
        try {
            var properties = new Properties();
            try (var input =
                    IRBackendProtobufCodec.class.getResourceAsStream(
                            CATALOG + "runtime-catalog.properties")) {
                if (input == null)
                    throw new IllegalStateException("missing packaged catalog identity");
                properties.load(input);
            }
            var intrinsic = digestCatalog(properties, "INTRINSICS.csv");
            var constants = digestCatalog(properties, "BUILTIN_CONSTANTS.csv");
            return IRBackendWire.Compatibility.newBuilder()
                    .setSchemaVersion(1)
                    .setVmProfile(profile)
                    .setPbxVersion(0)
                    .setIntrinsicsSha256(ByteString.copyFrom(intrinsic))
                    .setConstantsSha256(ByteString.copyFrom(constants))
                    .build();
        } catch (IOException | NoSuchAlgorithmException | IllegalArgumentException failure) {
            throw new IllegalStateException("invalid packaged catalog identity", failure);
        }
    }

    private static byte[] digestCatalog(Properties properties, String name)
            throws IOException, NoSuchAlgorithmException {
        byte[] bytes;
        try (var stream = IRBackendProtobufCodec.class.getResourceAsStream(CATALOG + name)) {
            if (stream == null)
                throw new IllegalStateException("missing packaged catalog: " + name);
            bytes = stream.readAllBytes();
        }
        var digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        require(
                HexFormat.of().formatHex(digest).equals(properties.getProperty(name + ".sha256")),
                "packaged catalog digest mismatch");
        return digest;
    }

    private static void rejectUnknown(Message message) {
        require(message.getUnknownFields().asMap().isEmpty(), "unknown protobuf fields");
        for (var entry : message.getAllFields().entrySet()) {
            if (entry.getKey().getJavaType()
                    == com.google.protobuf.Descriptors.FieldDescriptor.JavaType.STRING) {
                if (entry.getKey().isRepeated())
                    for (var value : (java.util.List<?>) entry.getValue())
                        validString((String) value);
                else validString((String) entry.getValue());
            }
            if (entry.getKey().getJavaType()
                    == com.google.protobuf.Descriptors.FieldDescriptor.JavaType.MESSAGE) {
                if (entry.getKey().isRepeated())
                    for (var item : (java.util.List<?>) entry.getValue())
                        rejectUnknown((Message) item);
                else rejectUnknown((Message) entry.getValue());
            }
        }
    }

    private static void validString(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                require(
                        i + 1 < value.length() && Character.isLowSurrogate(value.charAt(++i)),
                        "invalid UTF-16 string");
            } else require(!Character.isLowSurrogate(c), "invalid UTF-16 string");
        }
    }
}
