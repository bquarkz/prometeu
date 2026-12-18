package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class PbsIdentityHashingTest {
    static String sdk() throws Exception {
        try (var stream =
                PbsIdentityHashingTest.class.getResourceAsStream(
                        "/game/stdlib/1/sdk/hash/main.pbs")) {
            assertNotNull(stream);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static void compile(String name, String source) throws Exception {
        compile(name, source, "");
    }

    static void compile(String name, String source, String extraSdk) throws Exception {
        var matcher =
                Pattern.compile("declare service Probe\\s*\\{fn main\\(\\)->(int|long)")
                        .matcher(source);
        assertTrue(matcher.find(), name);
        String result = matcher.group(1);
        String executable = matcher.replaceFirst("fn _hashProbe()->" + result);
        executable = executable.substring(0, executable.lastIndexOf('}'));
        executable += "declare service Probe {fn main()->" + result + " {return _hashProbe();}}";
        for (var suffix : new String[] {""})
            PbsRuntimeAlignmentTest.compile("hash-" + name + suffix, sdk() + extraSdk + executable);
    }

    @Test
    void scalarWrappersMatchIndependentProviderOracle() throws Exception {
        String corpus;
        try (var stream = getClass().getResourceAsStream("/hash/hash-conformance.tsv")) {
            assertNotNull(stream);
            corpus = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        int count = 0;
        var manifest = new StringBuilder();
        for (var row : corpus.lines().skip(1).toList()) {
            var parts = row.split("\t", -1);
            String expression;
            int id;
            int bytes = 0;
            switch (parts[0]) {
                case "i64" -> {
                    expression = "hash.i64(" + parts[1] + ")";
                    id = 0x4100;
                }
                case "float" -> {
                    long bits = Long.parseUnsignedLong(parts[1], 16);
                    String value =
                            bits == Long.MIN_VALUE
                                    ? "-0.0"
                                    : BigDecimal.valueOf(Double.longBitsToDouble(bits))
                                            .toPlainString();
                    if (!value.contains(".")) value += ".0";
                    expression = "hash.f64(" + value + ")";
                    id = 0x4101;
                }
                case "string" -> {
                    var content = HexFormat.of().parseHex(parts[1]);
                    bytes = content.length;
                    String value =
                            new String(content, StandardCharsets.UTF_8)
                                    .replace("\\", "\\\\")
                                    .replace("\"", "\\\"")
                                    .replace("\n", "\\n")
                                    .replace("\r", "\\r")
                                    .replace("\t", "\\t");
                    expression = "hash.text(\"" + value + "\")";
                    id = 0x4102;
                }
                default -> {
                    continue;
                }
            }
            String name = "vector-" + count++;
            compile(name, "declare service Probe {fn main()->long {return " + expression + ";}}");
            for (var suffix : new String[] {""})
                manifest.append("pbs-hash-")
                        .append(name)
                        .append(suffix)
                        .append('\t')
                        .append(parts[2])
                        .append('\t')
                        .append(id)
                        .append('\t')
                        .append(8 + bytes)
                        .append('\n');
        }
        assertEquals(30, count);
        Files.writeString(
                Path.of(System.getProperty("pbs.registryConformanceDirectory"))
                        .resolve("hash-vectors.tsv"),
                manifest);
    }

    @Test
    void instanceQueriesCoverMutableObjectsViewsArraysFunctionsAndGenerators() throws Exception {
        compile(
                "object",
                """
                declare struct Item(pub mut value:int);
                declare service Probe {fn main()->int {
                    let item=new Item(20);let other=new Item(20);let saved=referenceHash<Item>(item);
                    item.value=42;
                    if saved!=referenceHash<Item>(item) {return 0;}
                    if referenceEquals<Item>(item,item)==false or referenceEquals<Item>(item,other) {return 0;}
                    return 42;
                }}
                """);
        compile(
                "contract",
                """
                declare contract Read {fn read()->int;}
                declare struct Item(pub mut value:int);
                implements Read for Item using item {fn read()->int {return item.value;}}
                declare service Probe {fn main()->int {
                    let item=new Item(20);let other=new Item(20);let left:Read=item;let right:Read=item;
                    if referenceHash<Read>(left)!=referenceHash<Item>(item) {return 0;}
                    if referenceEquals<Read>(left,right)==false {return 0;}
                    if referenceEquals<Read>(left,other as Read) {return 0;}
                    item.value=42;return right.read();
                }}
                """);
        compile(
                "array",
                """
                declare service Probe {fn main()->int {
                    let a:array<int>=[1];let b:array<int>=[1];let h=referenceHash<array<int>>(a);a[0]=42;
                    if h!=referenceHash<array<int>>(a) or referenceEquals<array<int>>(a,b) {return 0;}
                    if referenceEquals<array<int>>(a,a)==false {return 0;}return a[0] else 0;
                }}
                """);
        compile(
                "function",
                """
                fn make()->Fn()->int {return fn []()->int{return 42;};}
                declare service Probe {fn main()->int {
                    let a=make();let b=make();let alias=a;
                    if referenceHash<Fn()->int>(a)!=referenceHash<Fn()->int>(alias) {return 0;}
                    if referenceEquals<Fn()->int>(a,alias)==false or referenceEquals<Fn()->int>(a,b) {return 0;}
                    return alias();
                }}
                """);
        String random;
        try (var stream = getClass().getResourceAsStream("/game/stdlib/1/sdk/random/main.pbs")) {
            assertNotNull(stream);
            random = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        compile(
                "random",
                """
                declare service Probe {fn main()->int {
                    let a=random.new(42);let b=random.new(42);let h=referenceHash<Random>(a);random.next(a);
                    if h!=referenceHash<Random>(a) or referenceEquals<Random>(a,b) {return 0;}
                    if referenceEquals<Random>(a,a)==false {return 0;}return 42;
                }}
                """,
                random);
        compile(
                "discard",
                "declare service Probe {fn main()->int {hash.text(\"hello\");hash.i64(-1);return 42;}}");
        compile(
                "discard-reference",
                """
                declare struct Item(pub value:int);
                declare service Probe {fn main()->int{
                    let item=new Item(1);let other=new Item(1);
                    referenceHash<Item>(item);referenceEquals<Item>(item,other);return 42;
                }}
                """);
    }
}
