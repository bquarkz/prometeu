package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsGenericStructsTest {
    @Test
    void nominalApplicationsStayInvariantInExpectedValueContexts() {
        rejects(
                BOX + "fn main(){let value:Box<long>=new Box<int>(42);}",
                "E_SEM_GENERIC_TYPE_MISMATCH");
        rejects(
                BOX + "fn main(){let value:Box<long>=new Box(42);value=new Box<int>(42);}",
                "E_SEM_GENERIC_TYPE_MISMATCH");
        rejects(
                BOX + "fn main()->Box<long>{return new Box<int>(42);}",
                "E_SEM_GENERIC_TYPE_MISMATCH");
        accepts(BOX + "fn main(){let value:Box<long>=new Box<long>(42);value=new Box(43);}");
    }

    @Test
    void optionalGenericStrategiesAndEveryConcreteOwnerFamilyKeepLogicalScope() {
        accepts(
                """
                declare contract Policy<T>{fn same(a:T,b:T)->bool;}
                declare struct Compared<T>(policy:optional Policy<T>){
                    fn same(a:T,b:T)->bool{if let policy=this.policy{return policy.same(a,b);}return false;}
                }
                declare contract Read<T>{fn read()->T;}
                declare struct Cell<T>(pub mut value:T){fn replace(value:T){this.value=value;}}
                implements<T> Read<T> for Cell<T> using cell {fn read()->T{return cell.value;}}
                fn main()->int{
                    let a=new Cell<int>(20);let b=new Cell<long>(22);let viewA:Read<int>=a;let viewB:Read<long>=b;
                    a.replace(20);b.replace(22);return viewA.read()+(viewB.read() as int);
                }
                """);
        rejects(
                """
                declare struct Broken<T>(value:optional T){
                    fn invalid()->optional T{if let value=this.value{return some(value+value);}return none;}
                }
                """,
                "E_SEM_GENERIC_CAPABILITY");
        accepts(
                """
                declare struct set<T>(value:T){fn get()->T{return this.value;}}
                fn main()->int{let userSet=new set<optional int>(some(42));return userSet.get() else 0;}
                """);
    }

    @Test
    void recursiveOptionalBindingsAndContractViewsKeepTheirDefinitionShapes() {
        accepts(
                """
                declare contract Reader<T> {fn read()->optional T;}
                declare struct Node<T>(pub value:T,pub next:optional Node<T>);
                declare struct Holder<T>(node:optional Node<T>) {
                    fn read()->optional T {if let node=this.node {return some(node.value);}return none;}
                    fn view()->Reader<T> {return this as Reader<T>;}
                }
                implements<T> Reader<T> for Holder<T> using owner {fn read()->optional T {return owner.read();}}
                fn main()->int {
                    let value=new Holder<int>(some(new Node<int>(42,none)));
                    return value.view().read() else 0;
                }
                """);
        accepts(
                """
                declare struct Cell<T>(values:array<T>) {
                    fn set(value:T) {this.values[0]=value;}
                    fn get()->optional T {return this.values[0];}
                }
                fn main()->int {let cell=new Cell<int>([0]);cell.set(42);return cell.get() else 0;}
                """);
    }

    private static final String BOX =
            """
            declare struct Box<T>(value: T) {
                fn get() -> T { return this.value; }
                fn set(value: T) { this.value = value; }
            }
            """;

    private DiagnosticSink compile(String source) {
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler().compileFile(new FileId(0), source, diagnostics);
        return diagnostics;
    }

    private void accepts(String source) {
        var diagnostics = compile(source);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d ->
                                        d.getCode()
                                                + ": "
                                                + d.getMessage()
                                                + " at "
                                                + d.getSpan().getStart()
                                                + ":"
                                                + d.getSpan().getEnd())
                                .toList()
                                .toString());
    }

    private void rejects(String source, String code) {
        var diagnostics = compile(source);
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().equals(code)),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ": " + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void specializesStateMethodsAndContextualConstructions() {
        accepts(
                BOX
                        + """
                        fn main() -> int {
                            let a = new Box<int>(40);
                            let b: Box<int> = new Box<>(41);
                            let c: Box<int> = new Box(42);
                            a.set(c.get()); return a.get();
                        }
                        """);
    }

    @Test
    void explicitFreeFunctionsBecomeFnValuesAndComposeWithGenericDispatch() {
        accepts(
                BOX
                        + """
                        declare contract Reader<T> { fn read() -> T; }
                        implements<T> Reader<T> for Box<T> using box { fn read() -> T { return box.get(); } }
                        fn read<T>(reader: Reader<T>) -> T { return reader.read(); }
                        fn main() -> int {
                            let box = new Box<int>(42);
                            let reader: Reader<int> = box;
                            let invoke: Fn(Reader<int>) -> int = read<int>;
                            return invoke(reader);
                        }
                        """);
    }

    @Test
    void rejectsUnjustifiedCapabilitiesEvenWhenTemplateIsUnused() {
        rejects(
                "fn double<T>(value: T) -> T { return value + value; }",
                "E_SEM_GENERIC_CAPABILITY");
        rejects(BOX + "fn main() { let x = new Box(42); }", "E_SEM_GENERIC_CONTEXT");
        rejects(
                "fn identity<T>(value: T) -> T { return value; } fn main() { let x = identity(42); }",
                "E_SEM_GENERIC_FUNCTION_ARGUMENTS");
    }

    @Test
    void rejectsOverlappingRulesWithoutRequestingTheConflictingApplication() {
        rejects(
                BOX
                        + """
                        declare contract Reader<T> { fn read() -> T; }
                        implements<T> Reader<T> for Box<T> using box { fn read() -> T { return box.get(); } }
                        implements Reader<int> for Box<int> using box { fn read() -> int { return box.get(); } }
                        """,
                "E_SEM_GENERIC_OVERLAP");
    }

    @Test
    void substitutesNestedBodiesAndSnapshotCaptures() {
        accepts(
                BOX
                        + """
                        fn box<U>(value: U) -> Box<U> { return new Box<U>(value); }
                        fn wrap<T>(value: T) -> Fn() -> T {
                            let owner: Box<T> = box<T>(value);
                            return fn [owner]() -> T { return owner.get(); };
                        }
                        fn main() -> int { let read = wrap<int>(42); return read(); }
                        """);
    }

    @Test
    void composesOptionalTupleArrayAndFunctionFields() {
        accepts(
                BOX
                        + """
                        fn add(value: int) -> int { return value + 2; }
                        fn main() -> int {
                            let option = new Box<optional int>(some(40));
                            let pair = new Box<(left: int, right: int)>((left: 20, right: 22));
                            let array = new Box<array<int>>([40]);
                            let function = new Box<Fn(int) -> int>(add);
                            let values = pair.get();
                            let call = function.get();
                            return call(array.get()[0] else 0);
                        }
                        """);
    }

    @Test
    void checksUnusedMethodsAndRejectsCollapsingOverloads() {
        rejects(
                """
                declare struct Container<T>(value: T) {
                    fn unused() { let values: array<T> = new array(1); }
                }
                fn main() { let c = new Container<optional int>(none); }
                """,
                "E_SEM_ARRAY_ELEMENT_TYPE");
        rejects(
                """
                declare struct Overload<T>(value: T) {
                    fn set(value: T) { this.value = value; }
                    fn set(value: int) { }
                }
                fn main() { let c = new Overload<int>(42); }
                """,
                "E_SEM_GENERIC_COLLISION");
    }

    @Test
    void supportsNominalRecursionAndBoundsExpansionThroughUnusedBodies() {
        accepts(
                """
                declare struct Node<T>(value: T, next: optional Node<T>) {
                    fn get() -> T { return this.value; }
                }
                fn main() -> int { let node = new Node<int>(42, none); return node.get(); }
                """);
        rejects(
                """
                declare struct Growing<T>(value: T) {
                    fn unused() { let larger = new Growing<array<T>>([this.value]); }
                }
                fn main() { let c = new Growing<int>(42); }
                """,
                "E_SEM_GENERIC_EXPANSION");
    }

    @Test
    void acceptsNamedConstructorsAppliedSelfAndDifferentContractTargets() {
        accepts(
                """
                declare struct Box<T>(value: T) {
                    ctor make(value: T) { this.value = value; }
                    fn same() -> Self { return this; }
                    fn get() -> T { return this.value; }
                }
                fn main() -> int { let b = new Box<int>.make(42); return b.same().get(); }
                """);
    }

    @Test
    void preservesNominalArgumentsAndResolvesEveryExpectedConstructionPosition() {
        accepts(
                BOX
                        + """
                        declare struct Enemy(pub hp: int);
                        fn take(value: Box<Enemy>) -> Box<Enemy> { return value; }
                        fn make() -> Box<Enemy> { return new Box(new Enemy(42)); }
                        fn main() -> int {
                            let box = make();
                            box = new Box<>(new Enemy(42));
                            let selected = take(new Box(new Enemy(42)));
                            return selected.get().hp;
                        }
                        """);
    }

    @Test
    void unusedTemplatesStillObeyOrdinaryFlowAndConstructorRules() {
        rejects("fn unfinished<T>(value: T) -> T {}", "E_SEM_POSSIBLE_FALLTHROUGH_NON_UNIT");
        rejects("fn wrong<T>(value: T) -> int { return true; }", "E_SEM_RETURN_TYPE_MISMATCH");
        var diagnostics = compile("declare struct Uninitialized<T>(value: T) { ctor make() {} }");
        assertTrue(
                diagnostics.hasErrors(),
                "An unused generic constructor must initialize its fields");
    }

    @Test
    void constructorsRequireInitializationAcrossBranchesAndLoopExits() {
        accepts(
                """
                declare struct Box<T>(value: T) {
                    ctor choose(flag: bool, a: T, b: T) {
                        if flag { this.value = a; } else { this.value = b; }
                    }
                    ctor once(value: T) { while true { this.value = value; break; } }
                }
                fn main() { let value = new Box<int>.choose(true, 40, 42); }
                """);
        rejects(
                "declare struct Box(value: int) { ctor choose(flag: bool) { if flag { this.value = 42; } } }",
                "E_SEM_CTOR_FIELD_UNINITIALIZED");
        rejects(
                "declare struct Box<T>(value: T) { ctor loop(value: T) { for i: int from 0 until 1 { this.value = value; } } }",
                "E_SEM_CTOR_FIELD_UNINITIALIZED");
        rejects(
                "declare struct Box(value: int) { ctor loop(flag: bool) { while true { if flag { break; } this.value = 42; break; } } }",
                "E_SEM_CTOR_FIELD_UNINITIALIZED");
        rejects(
                "declare struct Box(value: int) { ctor choose(flag: bool) { let ignored = flag and { this.value = 42; true }; } }",
                "E_SEM_CTOR_FIELD_UNINITIALIZED");
    }

    @Test
    void preservesCallableFieldsAndLexicalApplicationScope() {
        accepts(
                """
                declare struct Callback<T>(transform: Fn(T) -> T) {
                    fn invoke(value: T) -> T { return this.transform(value); }
                }
                fn identity<T>(value: T) -> T { return value; }
                fn main() -> int { let transform = new Callback<int>(identity<int>); return transform.invoke(42); }
                """);
        rejects(
                "fn id<T>(value: T) -> T { return value; } fn main() { let id = id<int>; id<int>(42); }",
                "E_SEM_GENERIC_FUNCTION_ARGUMENTS");
        rejects(
                "declare struct Marker<T>(); fn main() { let marker = new Marker<Self>(); }",
                "E_SEM_INVALID_SELF_CONTEXT");
    }

    @Test
    void filtersExplicitOverloadsAndPreservesComparisonsAndNestedClosers() {
        accepts(
                """
                declare struct Box<T>(value: T);
                fn identity(value: bool) -> bool { return value; }
                fn identity<T>(value: T) -> T { return value; }
                fn main() -> int {
                    let nested = identity<Box<array<int>>>(new Box<array<int>>([42]));
                    let a = 1; let b = 2; let c = 3;
                    if a < b && c >= b && identity(true) { return 42; }
                    return identity<int>(0);
                }
                """);
        rejects(
                "fn duplicate<T>(value: T) -> T { return value; } fn duplicate<U>(value: U) -> U { return value; }",
                "E_SEM_GENERIC_DUPLICATE");
        accepts(
                "fn recurse<T>(value: T, stop: bool) -> T { if stop { return value; } return recurse<T>(value, true); } fn main() -> int { return recurse<int>(42, false); }");
        rejects(
                "fn grow<T>(value: T) { grow<array<T>>([value]); } fn main() { grow<int>(42); }",
                "E_SEM_GENERIC_EXPANSION");
    }

    @Test
    void concreteErrorsRetainDefinitionAndRequestingUse() {
        String source =
                "declare struct Storage<T>(values: array<T>); fn main() { let value = new Storage<optional int>([]); }";
        var diagnostics = compile(source);
        var error =
                diagnostics.stream()
                        .filter(d -> d.getCode().equals("E_SEM_ARRAY_ELEMENT_TYPE"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(error.getMessage().contains("Storage<optional int>"), error.getMessage());
        assertFalse(error.getMessage().contains("$generic$"), error.getMessage());
        assertTrue(error.getRelated().stream().anyMatch(r -> r.getSpan().getStart() == 0));
        assertTrue(
                error.getRelated().stream()
                        .anyMatch(r -> r.getSpan().getStart() >= source.indexOf("new Storage")));
    }
}
