package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsQuickFixCollector {
    static final String REMOVE_DUPLICATE_TITLE = "Remove duplicate reserved attribute";
    static final String REMOVE_INIT_ALLOWED_ARGUMENTS_TITLE = "Remove InitAllowed arguments";
    private static final String INIT_ALLOWED_REPLACEMENT = "[InitAllowed]";

    private PbsQuickFixCollector() {}

    public static List<PbsQuickFix> collect(final PbsAst.File ast, final boolean interfaceModule) {
        return collect(ast, interfaceModule, () -> {});
    }

    public static List<PbsQuickFix> collect(
            final PbsAst.File ast, final boolean interfaceModule, final Runnable check) {
        if (ast == null) {
            return List.of();
        }
        final ArrayList<PbsQuickFix> repairs = new ArrayList<>();
        for (final PbsAst.TopDecl topDecl : ast.topDecls()) {
            check.run();
            switch (topDecl) {
                case PbsAst.FunctionDecl functionDecl ->
                        duplicateDoc(functionDecl.attributes(), repairs);
                case PbsAst.StructDecl structDecl -> {
                    duplicateDoc(structDecl.attributes(), repairs);
                    for (final PbsAst.FunctionDecl method : structDecl.methods()) {
                        check.run();
                        duplicateDoc(method.attributes(), repairs);
                    }
                }
                case PbsAst.ServiceDecl serviceDecl -> {
                    duplicateDoc(serviceDecl.attributes(), repairs);
                    for (final PbsAst.FunctionDecl method : serviceDecl.methods()) {
                        check.run();
                        duplicateDoc(method.attributes(), repairs);
                    }
                }
                case PbsAst.ContractDecl contractDecl -> {
                    duplicateDoc(contractDecl.attributes(), repairs);
                    if (interfaceModule) {
                        for (final PbsAst.FunctionSignature signature : contractDecl.signatures()) {
                            check.run();
                            duplicateDoc(signature.attributes(), repairs);
                        }
                    }
                }
                case PbsAst.HostDecl hostDecl -> {
                    duplicateDoc(hostDecl.attributes(), repairs);
                    if (interfaceModule) {
                        for (final PbsAst.FunctionSignature signature : hostDecl.signatures()) {
                            check.run();
                            collectHostSignature(signature, repairs);
                        }
                    }
                }
                case PbsAst.BuiltinTypeDecl builtinTypeDecl -> {
                    if (interfaceModule) {
                        duplicateDoc(builtinTypeDecl.attributes(), repairs);
                        duplicateNamed(builtinTypeDecl.attributes(), "BuiltinType", repairs);
                        for (final PbsAst.FunctionSignature signature :
                                builtinTypeDecl.signatures()) {
                            check.run();
                            duplicateDoc(signature.attributes(), repairs);
                            duplicateNamed(signature.attributes(), "IntrinsicCall", repairs);
                        }
                    }
                }
                case PbsAst.ErrorDecl errorDecl -> duplicateDoc(errorDecl.attributes(), repairs);
                case PbsAst.EnumDecl enumDecl -> duplicateDoc(enumDecl.attributes(), repairs);

                case PbsAst.ConstDecl constDecl -> {
                    duplicateDoc(constDecl.attributes(), repairs);
                    duplicateNamed(constDecl.attributes(), "BuiltinConst", repairs);
                }
                default -> {}
            }
        }
        repairs.sort(
                Comparator.comparingInt(PbsQuickFix::startOffset)
                        .thenComparingInt(PbsQuickFix::endOffset)
                        .thenComparing(PbsQuickFix::diagnosticCode));
        return List.copyOf(repairs);
    }

    private static void collectHostSignature(
            final PbsAst.FunctionSignature signature, final List<PbsQuickFix> repairs) {
        duplicateDoc(signature.attributes(), repairs);
        duplicateNamed(signature.attributes(), "Host", repairs);
        duplicateNamed(signature.attributes(), "InitAllowed", repairs);
        duplicateNamed(signature.attributes(), "AssetLowering", repairs);
        final List<PbsAst.Attribute> initAllowed = named(signature.attributes(), "InitAllowed");
        if (!initAllowed.isEmpty() && !initAllowed.getFirst().arguments().isEmpty()) {
            add(
                    repairs,
                    initAllowed.getFirst(),
                    PbsSemanticsErrors.E_SEM_MALFORMED_RESERVED_ATTRIBUTE.name(),
                    INIT_ALLOWED_REPLACEMENT,
                    REMOVE_INIT_ALLOWED_ARGUMENTS_TITLE);
        }
    }

    private static void duplicateDoc(
            final ReadOnlyList<PbsAst.Attribute> attributes, final List<PbsQuickFix> repairs) {
        duplicateNamed(attributes, "Doc", repairs);
    }

    private static void duplicateNamed(
            final ReadOnlyList<PbsAst.Attribute> attributes,
            final String name,
            final List<PbsQuickFix> repairs) {
        final List<PbsAst.Attribute> matches = named(attributes, name);
        for (int index = 1; index < matches.size(); index++) {
            add(
                    repairs,
                    matches.get(index),
                    PbsSemanticsErrors.E_SEM_DUPLICATE_RESERVED_ATTRIBUTE.name(),
                    "",
                    REMOVE_DUPLICATE_TITLE);
        }
    }

    private static List<PbsAst.Attribute> named(
            final ReadOnlyList<PbsAst.Attribute> attributes, final String name) {
        final ArrayList<PbsAst.Attribute> matches = new ArrayList<>();
        if (attributes == null) {
            return matches;
        }
        for (final PbsAst.Attribute attribute : attributes) {
            if (name.equals(attribute.name())) {
                matches.add(attribute);
            }
        }
        return matches;
    }

    private static void add(
            final List<PbsQuickFix> repairs,
            final PbsAst.Attribute attribute,
            final String code,
            final String newText,
            final String title) {
        if (attribute == null || attribute.span() == null || attribute.span().isNone()) {
            return;
        }
        final Span span = attribute.span();
        final long start = span.getStart();
        final long end = span.getEnd();
        if (start < 0 || end < start || end > Integer.MAX_VALUE) {
            return;
        }
        repairs.add(new PbsQuickFix(code, (int) start, (int) end, newText, title));
    }
}
