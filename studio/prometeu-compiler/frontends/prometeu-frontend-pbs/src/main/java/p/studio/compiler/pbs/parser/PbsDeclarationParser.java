package p.studio.compiler.pbs.parser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.diagnostics.RelatedSpan;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsDeclarationParser {
    private static final boolean REQUIRE_SEMICOLON = true;

    @FunctionalInterface
    interface BlockParserDelegate {
        PbsAst.Block parse();
    }

    @FunctionalInterface
    interface DeclarationTerminatorDelegate {
        long consume();
    }

    @FunctionalInterface
    interface TopLevelSynchronizer {
        void synchronize();
    }

    private final PbsParserContext context;
    private final PbsTokenCursor cursor;
    private final PbsExprParser exprParser;
    private final PbsAttributeParser attributeParser;
    private final PbsTypeParser typeParser;
    private final BlockParserDelegate blockParserDelegate;
    private final DeclarationTerminatorDelegate declarationTerminatorDelegate;
    private final TopLevelSynchronizer topLevelSynchronizer;

    PbsDeclarationParser(
            final PbsParserContext context,
            final PbsExprParser exprParser,
            final PbsAttributeParser attributeParser,
            final PbsTypeParser typeParser,
            final BlockParserDelegate blockParserDelegate,
            final DeclarationTerminatorDelegate declarationTerminatorDelegate,
            final TopLevelSynchronizer topLevelSynchronizer) {
        this.context = context;
        this.cursor = context.cursor();
        this.exprParser = exprParser;
        this.attributeParser = attributeParser;
        this.typeParser = typeParser;
        this.blockParserDelegate = blockParserDelegate;
        this.declarationTerminatorDelegate = declarationTerminatorDelegate;
        this.topLevelSynchronizer = topLevelSynchronizer;
    }

    PbsAst.ImportDecl parseImport(final PbsToken importToken) {
        final var items = new ArrayList<PbsAst.ImportItem>();
        if (cursor.match(PbsTokenKind.LEFT_BRACE)) {
            while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
                if (cursor.match(PbsTokenKind.IDENTIFIER)) {
                    final var itemName = cursor.previous();
                    String alias = null;
                    var aliasSpan = (Span) null;
                    if (cursor.match(PbsTokenKind.AS)) {
                        var aliasToken =
                                consume(
                                        PbsTokenKind.IDENTIFIER,
                                        "Expected alias identifier after 'as'");
                        alias = aliasToken.lexeme();
                        aliasSpan = span(aliasToken.start(), aliasToken.end());
                    }
                    items.add(
                            new PbsAst.ImportItem(
                                    itemName.lexeme(),
                                    alias,
                                    span(itemName.start(), cursor.previous().end()),
                                    null,
                                    span(itemName.start(), itemName.end()),
                                    aliasSpan));
                    cursor.match(PbsTokenKind.COMMA);
                    continue;
                }
                report(cursor.peek(), ParseErrors.E_PARSE_UNEXPECTED_TOKEN, "Invalid import item");
                cursor.advance();
            }
            consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' in import list");
            consume(PbsTokenKind.FROM, "Expected 'from' in named import");
        }

        final var moduleRef = parseModuleRef();
        final var semicolon = consume(PbsTokenKind.SEMICOLON, "Expected ';' after import");
        return new PbsAst.ImportDecl(
                ReadOnlyList.wrap(items), moduleRef, span(importToken.start(), semicolon.end()));
    }

    PbsAst.ModuleRef parseModuleRef() {
        final var at = consume(PbsTokenKind.AT, "Expected '@' in module reference");
        final var project =
                cursor.match(PbsTokenKind.STRING_LITERAL)
                        ? cursor.previous()
                        : consume(
                                PbsTokenKind.IDENTIFIER,
                                "Expected project identifier or quoted name in module reference");
        final var projectName =
                project.kind() == PbsTokenKind.STRING_LITERAL
                        ? PbsSourceNames.decodeString(project.lexeme())
                        : project.lexeme();
        if (projectName.isBlank()) {
            report(project, ParseErrors.E_PARSE_EXPECTED_TOKEN, "Project name must not be blank");
        }
        final var colon =
                consume(
                        PbsTokenKind.COLON,
                        "Expected ':' in module reference; quote non-identifier project names, e.g. @\"game-name\":module");
        final var segments = new ArrayList<String>();
        final var firstSegment = consume(PbsTokenKind.IDENTIFIER, "Expected module identifier");
        final boolean hasModule =
                at.kind() == PbsTokenKind.AT
                        && colon.kind() == PbsTokenKind.COLON
                        && !projectName.isBlank()
                        && firstSegment.kind() == PbsTokenKind.IDENTIFIER;
        if (hasModule) {
            context.presentName(project, PbsSemanticKind.MODULE);
            context.presentName(firstSegment, PbsSemanticKind.MODULE);
        }
        segments.add(firstSegment.lexeme());
        var end = firstSegment.end();
        while (cursor.match(PbsTokenKind.SLASH)) {
            final var segment =
                    consume(PbsTokenKind.IDENTIFIER, "Expected module path segment after '/'");
            if (hasModule) context.presentName(segment, PbsSemanticKind.MODULE);
            segments.add(segment.lexeme());
            end = segment.end();
        }
        return new PbsAst.ModuleRef(
                projectName, ReadOnlyList.wrap(segments), span(at.start(), end));
    }

    PbsAst.TopDecl parseDeclareTopDecl(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> pendingAttributes) {
        if (cursor.matchWord("mixin")) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "mixin");
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "mixin declarations");
            return parseStructDeclaration(declareToken, pendingAttributes, true);
        }
        if (cursor.match(PbsTokenKind.STRUCT)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "struct");
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "struct declarations");
            return parseStructDeclaration(declareToken, pendingAttributes, false);
        }
        if (cursor.match(PbsTokenKind.CONTRACT)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER))
                return missingName(declareToken, "contract");
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "contract declarations");
            return parseContractDeclaration(declareToken, pendingAttributes);
        }
        if (cursor.match(PbsTokenKind.SERVICE)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "service");
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "service declarations");
            return parseServiceDeclaration(declareToken, pendingAttributes);
        }
        if (cursor.match(PbsTokenKind.ERROR)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "error");
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "error declarations");
            return parseErrorDeclaration(declareToken, pendingAttributes);
        }
        if (cursor.match(PbsTokenKind.ENUM)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "enum");
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "enum declarations");
            return parseEnumDeclaration(declareToken, pendingAttributes);
        }

        if (cursor.match(PbsTokenKind.GLOBAL)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "global");
            rejectAttributesBeforeUnsupportedTopDecl(pendingAttributes, "global declarations");
            return parseGlobalDeclaration(declareToken);
        }
        if (cursor.match(PbsTokenKind.CONST)) {
            if (!cursor.check(PbsTokenKind.IDENTIFIER))
                return missingName(declareToken, "constant");
            return parseConstDeclaration(declareToken, pendingAttributes);
        }
        if (cursor.match(PbsTokenKind.HOST)) {
            rejectUnsupportedDeclarationAttributes(pendingAttributes, "host declarations");
            if (!cursor.check(PbsTokenKind.IDENTIFIER)) return missingName(declareToken, "host");
            if (isNotInterfaceMode()) {
                final var end = declarationTerminatorDelegate.consume();
                report(
                        cursor.previous(),
                        ParseErrors.E_PARSE_RESERVED_DECLARATION,
                        "'declare host' is reserved and not supported in ordinary source modules");
                return new PbsAst.InvalidDecl(
                        "reserved declare host", span(declareToken.start(), end));
            }
            return parseHostDeclaration(declareToken, pendingAttributes);
        }
        if (cursor.match(PbsTokenKind.BUILTIN)) {
            consume(PbsTokenKind.TYPE, "Expected 'type' in 'declare builtin type' declaration");
            if (!cursor.check(PbsTokenKind.IDENTIFIER))
                return missingName(declareToken, "builtin type");
            if (isNotInterfaceMode()) {
                final var end = declarationTerminatorDelegate.consume();
                report(
                        cursor.previous(),
                        ParseErrors.E_PARSE_RESERVED_DECLARATION,
                        "'declare builtin type' is reserved and not supported in ordinary source modules");
                return new PbsAst.InvalidDecl(
                        "reserved declare builtin type", span(declareToken.start(), end));
            }
            return parseBuiltinTypeDeclaration(declareToken, pendingAttributes);
        }

        if (!pendingAttributes.isEmpty()) {
            reportAttributesNotAllowed(
                    pendingAttributes, "Attributes are not valid for this declaration form");
        }

        report(
                cursor.peek(),
                ParseErrors.E_PARSE_UNEXPECTED_TOKEN,
                "Expected declaration kind after 'declare'");
        topLevelSynchronizer.synchronize();
        final var token = cursor.previous();
        return new PbsAst.InvalidDecl(
                "invalid declare form", span(declareToken.start(), token.end()));
    }

    PbsAst.InvalidDecl missingName(final PbsToken start, final String kind) {
        report(cursor.peek(), ParseErrors.E_PARSE_EXPECTED_TOKEN, "Expected " + kind + " name");
        long end = cursor.previous().end();
        int parens = 0;
        int braces = 0;
        while (!cursor.isAtEnd()) {
            var token = cursor.peek();
            if (parens == 0 && braces == 0 && isRecoveryBoundary()) break;
            if (token.kind() == PbsTokenKind.LEFT_PAREN) parens++;
            else if (token.kind() == PbsTokenKind.RIGHT_PAREN && parens > 0) parens--;
            else if (token.kind() == PbsTokenKind.LEFT_BRACE) braces++;
            else if (token.kind() == PbsTokenKind.RIGHT_BRACE) {
                if (braces == 0) break;
                braces--;
                end = cursor.advance().end();
                if (braces == 0 && parens == 0) {
                    if (cursor.match(PbsTokenKind.SEMICOLON)) end = cursor.previous().end();
                    break;
                }
                continue;
            }
            end = cursor.advance().end();
            if (token.kind() == PbsTokenKind.SEMICOLON && parens == 0 && braces == 0) break;
        }
        return new PbsAst.InvalidDecl("missing " + kind + " name", span(start.start(), end));
    }

    private boolean isRecoveryBoundary() {
        var token = cursor.peek();
        var kind = token.kind();
        if (kind == PbsTokenKind.FN
                || kind == PbsTokenKind.IMPORT
                || kind == PbsTokenKind.DECLARE
                || kind == PbsTokenKind.IMPLEMENTS
                || kind == PbsTokenKind.LEFT_BRACKET) return true;
        if (kind != PbsTokenKind.IDENTIFIER) return false;
        if (token.lexeme().equals("rom")) return cursor.peek(1).kind() == PbsTokenKind.IDENTIFIER;
        if (token.lexeme().equals("sealed"))
            return cursor.peek(1).kind() == PbsTokenKind.IMPLEMENTS;
        return token.lexeme().equals("override")
                && (cursor.peek(1).kind() == PbsTokenKind.IMPLEMENTS
                        || cursor.peek(1).lexeme().equals("sealed")
                                && cursor.peek(2).kind() == PbsTokenKind.IMPLEMENTS);
    }

    PbsAst.FunctionDecl parseFunction(
            final PbsToken fnToken, final ReadOnlyList<PbsAst.Attribute> pendingAttributes) {
        return parseFunctionLike(fnToken, pendingAttributes, true);
    }

    PbsAst.RomDecl parseRom(PbsToken start, ReadOnlyList<PbsAst.Attribute> attributes) {
        boolean data = attributes.size() == 1 && attributes.getFirst().name().equals("Data");
        if (data && !attributes.getFirst().arguments().isEmpty())
            report(
                    start,
                    ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                    "Expected [Data] without arguments");
        if (attributes.size() > 1
                || (!data
                        && attributes.stream()
                                .anyMatch(attr ->
                                        !attr.name().equals("Behaviour")
                                                && !attr.name().equals("BehaviourUI"))))
            report(
                    start,
                    ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                    "A ROM declaration accepts one Data, Behaviour or BehaviourUI attribute");
        var metadata = new LinkedHashMap<String, ReadOnlyList<PbsAst.Attribute>>();
        var defaults = new HashMap<String, Integer>();
        var name = consume(PbsTokenKind.IDENTIFIER, "Expected ROM model name");
        var opening = consume(PbsTokenKind.LEFT_BRACE, "Expected '{' before ROM fields");
        if (name.kind() == PbsTokenKind.IDENTIFIER && opening.kind() == PbsTokenKind.LEFT_BRACE) {
            context.presentName(start, PbsSemanticKind.KEYWORD);
            context.presentName(name, PbsSemanticKind.STRUCT);
        }
        var fields = new ArrayList<PbsAst.Parameter>();
        var names = new HashSet<String>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            var annotations = attributeParser.parseAttributeList();
            var field = consume(PbsTokenKind.IDENTIFIER, "Expected ROM field name");
            if (!annotations.isEmpty()) {
                if (attributes.isEmpty() || data)
                    report(
                            field,
                            ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                            "Inspector attributes require a behaviour ROM");
                metadata.put(field.lexeme(), annotations);
            }
            var colon = consume(PbsTokenKind.COLON, "Expected ':' after ROM field name");
            if (colon.kind() == PbsTokenKind.COLON)
                context.presentName(field, PbsSemanticKind.FIELD);
            var type = typeParser.parseTypeRef();
            if (data && !type.surface().equals("int") && !type.surface().equals("str"))
                report(
                        field,
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Data fields currently support int and str");
            if (!names.add(field.lexeme())) {
                report(
                        field,
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Duplicate ROM field " + field.lexeme());
            }
            fields.add(
                    new PbsAst.Parameter(
                            field.lexeme(), type, span(field.start(), cursor.previous().end())));
            if (cursor.match(PbsTokenKind.EQUAL)) {
                boolean negative = cursor.match(PbsTokenKind.MINUS);
                var literal =
                        consume(
                                PbsTokenKind.INT_LITERAL,
                                "Expected integer literal as ROM field default");
                try {
                    if (!type.surface().equals("int")) throw new NumberFormatException();
                    defaults.put(
                            field.lexeme(),
                            Integer.valueOf((negative ? "-" : "") + literal.lexeme()));
                } catch (NumberFormatException invalid) {
                    report(
                            literal,
                            ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                            "A ROM field default requires an int field and an i32 literal");
                }
            }
            cursor.match(PbsTokenKind.SEMICOLON);
        }
        var end = consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' after ROM fields");
        return new PbsAst.RomDecl(
                name.lexeme(),
                ReadOnlyList.wrap(fields),
                attributes,
                metadata,
                defaults,
                span(start.start(), end.end()));
    }

    PbsAst.ImplementsDecl parseImplementsDeclaration(
            final PbsToken implementsToken, boolean override, boolean sealed) {
        final var typeParameters = typeParser.parseTypeParameters();
        final var contractType = typeParser.parseTypeRef();
        consume(PbsTokenKind.FOR, "Expected 'for' in 'implements' declaration");
        final var ownerType = typeParser.parseTypeRef();
        consume(PbsTokenKind.USING, "Expected 'using' in 'implements' declaration");
        final var binderName =
                consume(PbsTokenKind.IDENTIFIER, "Expected binder name after 'using'");
        context.presentName(binderName, PbsSemanticKind.LOCAL);

        final var methods = new ArrayList<PbsAst.FunctionDecl>();
        long end;
        if (cursor.check(PbsTokenKind.LEFT_BRACE)) {
            cursor.advance();
            while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
                if (!cursor.match(PbsTokenKind.FN)) {
                    report(
                            cursor.peek(),
                            ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                            "Implements body accepts only function declarations");
                    cursor.advance();
                    continue;
                }
                methods.add(parseFunctionLike(cursor.previous(), ReadOnlyList.empty()));
            }
            end = consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end implements body").end();
        } else {
            report(
                    cursor.peek(),
                    ParseErrors.E_PARSE_EXPECTED_TOKEN,
                    "Expected '{' to start 'implements' body");
            end = declarationTerminatorDelegate.consume();
        }

        return new PbsAst.ImplementsDecl(
                typeParameters,
                contractType,
                ownerType,
                binderName.lexeme(),
                ReadOnlyList.wrap(methods),
                override,
                sealed,
                span(implementsToken.start(), end));
    }

    private PbsAst.HostDecl parseHostDeclaration(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected host declaration name");
        if (name.kind() == PbsTokenKind.IDENTIFIER) context.presentName(name, PbsSemanticKind.HOST);
        consume(PbsTokenKind.LEFT_BRACE, "Expected '{' to start host declaration body");
        final var signatures = new ArrayList<PbsAst.FunctionSignature>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            var signatureAttributes = ReadOnlyList.<PbsAst.Attribute>empty();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                signatureAttributes = attributeParser.parseAttributeList();
            }
            if (!cursor.match(PbsTokenKind.FN)) {
                report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Host declaration body accepts only function signatures");
                cursor.advance();
                continue;
            }
            signatures.add(parseFunctionSignature(cursor.previous(), signatureAttributes));
        }
        final var rightBrace =
                consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end host declaration body");
        return new PbsAst.HostDecl(
                name.lexeme(),
                ReadOnlyList.wrap(signatures),
                attributes,
                span(declareToken.start(), rightBrace.end()));
    }

    private PbsAst.BuiltinTypeDecl parseBuiltinTypeDeclaration(
            final PbsToken declareToken,
            final ReadOnlyList<PbsAst.Attribute> declarationAttributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected builtin type name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.BUILTIN_TYPE);
        consume(PbsTokenKind.LEFT_PAREN, "Expected '(' in builtin type declaration");
        final var fields = parseBuiltinTypeFields();
        consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after builtin type fields");

        consume(PbsTokenKind.LEFT_BRACE, "Expected '{' to start builtin type body");
        final var signatures = new ArrayList<PbsAst.FunctionSignature>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            var attributes = ReadOnlyList.<PbsAst.Attribute>empty();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                attributes = attributeParser.parseAttributeList();
            }
            if (!cursor.match(PbsTokenKind.FN)) {
                report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Builtin type body accepts only function signatures");
                cursor.advance();
                continue;
            }
            signatures.add(parseFunctionSignature(cursor.previous(), attributes));
        }
        final var rightBrace =
                consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end builtin type body");
        return new PbsAst.BuiltinTypeDecl(
                name.lexeme(),
                ReadOnlyList.wrap(fields),
                ReadOnlyList.wrap(signatures),
                declarationAttributes,
                span(declareToken.start(), rightBrace.end()));
    }

    private ArrayList<PbsAst.BuiltinFieldDecl> parseBuiltinTypeFields() {
        final var fields = new ArrayList<PbsAst.BuiltinFieldDecl>();
        if (cursor.check(PbsTokenKind.RIGHT_PAREN)) {
            return fields;
        }

        do {
            final var start = cursor.peek();
            var attributes = ReadOnlyList.<PbsAst.Attribute>empty();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                attributes = attributeParser.parseAttributeList();
            }

            var isPublic = false;
            if (cursor.match(PbsTokenKind.PUB)) {
                isPublic = true;
                if (cursor.match(PbsTokenKind.MUT)) {
                    final var mutToken = cursor.previous();
                    report(
                            mutToken,
                            ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                            "'mut' is not allowed in builtin type fields");
                }
            } else if (cursor.match(PbsTokenKind.MUT)) {
                final var mutToken = cursor.previous();
                report(
                        mutToken,
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "'mut' is not allowed in builtin type fields");
            }

            final var fieldName = consume(PbsTokenKind.IDENTIFIER, "Expected builtin field name");
            final var colon = consume(PbsTokenKind.COLON, "Expected ':' after builtin field name");
            if (colon.kind() == PbsTokenKind.COLON)
                context.presentName(fieldName, PbsSemanticKind.FIELD);
            final var typeRef = typeParser.parseTypeRef();
            fields.add(
                    new PbsAst.BuiltinFieldDecl(
                            fieldName.lexeme(),
                            typeRef,
                            isPublic,
                            attributes,
                            span(start.start(), typeRef.span().getEnd())));
        } while (cursor.match(PbsTokenKind.COMMA) && !cursor.check(PbsTokenKind.RIGHT_PAREN));

        return fields;
    }

    private PbsAst.StructDecl parseStructDeclaration(
            final PbsToken declareToken,
            final ReadOnlyList<PbsAst.Attribute> attributes,
            boolean mixin) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected declaration name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.STRUCT);
        final var typeParameters = typeParser.parseTypeParameters();
        if (mixin && !typeParameters.isEmpty())
            report(
                    name,
                    ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                    "Mixin declarations take no type parameters");
        PbsAst.TypeRef base = null;
        if (cursor.matchWord(mixin ? "extends" : "with")) {
            final var parent = consume(PbsTokenKind.IDENTIFIER, "Expected a mixin name");
            base = PbsAst.TypeRef.simple(parent.lexeme(), span(parent.start(), parent.end()));
        }
        boolean collectivePublicMutable = false;
        if (cursor.match(PbsTokenKind.PUB)) {
            var modifier = cursor.previous();
            if (cursor.match(PbsTokenKind.MUT)) collectivePublicMutable = true;
            else
                report(
                        modifier,
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Collective field access must be 'pub mut'");
            if (!cursor.check(PbsTokenKind.LEFT_PAREN))
                report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Expected '(' after collective field access");
        }
        final var fields = new ArrayList<PbsAst.StructField>();
        if (cursor.check(PbsTokenKind.LEFT_PAREN) || (!mixin && base == null)) {
            consume(PbsTokenKind.LEFT_PAREN, "Expected '(' in struct declaration");
            fields.addAll(parseStructFields(collectivePublicMutable));
            consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after fields");
        }

        final var methods = new ArrayList<PbsAst.FunctionDecl>();
        final var ctors = new ArrayList<PbsAst.CtorDecl>();
        final boolean hasBody;
        long end;
        if (cursor.match(PbsTokenKind.SEMICOLON)) {
            hasBody = false;
            end = cursor.previous().end();
        } else if (cursor.match(PbsTokenKind.LEFT_BRACE)) {
            hasBody = true;
            final var bodyParse = parseStructBodyAndConsumeRightBrace(cursor.previous());
            methods.addAll(bodyParse.methods().asList());
            ctors.addAll(bodyParse.ctors().asList());
            end = bodyParse.end();
        } else {
            report(
                    cursor.peek(),
                    ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                    "Struct declaration must end with ';' or contain a '{...}' body");
            hasBody = false;
            end = declarationTerminatorDelegate.consume();
        }

        return new PbsAst.StructDecl(
                name.lexeme(),
                typeParameters,
                ReadOnlyList.wrap(fields),
                ReadOnlyList.wrap(methods),
                ReadOnlyList.wrap(ctors),
                hasBody,
                attributes,
                null,
                mixin || base != null || methods.stream().anyMatch(PbsMixins::privateMethod)
                        ? new PbsAst.Composition(mixin, base)
                        : null,
                span(declareToken.start(), end));
    }

    private ArrayList<PbsAst.StructField> parseStructFields(boolean collectivePublicMutable) {
        final var fields = new ArrayList<PbsAst.StructField>();
        if (cursor.check(PbsTokenKind.RIGHT_PAREN)) {
            return fields;
        }

        do {
            final var start = cursor.peek();
            var isPublic = collectivePublicMutable;
            var isMutable = collectivePublicMutable;
            if (cursor.match(PbsTokenKind.PUB)) {
                if (collectivePublicMutable)
                    report(
                            cursor.previous(),
                            ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                            "Field access is already declared for the entire field list");
                isPublic = true;
                if (cursor.match(PbsTokenKind.MUT)) {
                    isMutable = true;
                }
            } else if (cursor.match(PbsTokenKind.MUT)) {
                final var mutToken = cursor.previous();
                report(
                        mutToken,
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        collectivePublicMutable
                                ? "Field access is already declared for the entire field list"
                                : "'mut' is only valid immediately after 'pub' in struct fields");
            }

            final var fieldName = consume(PbsTokenKind.IDENTIFIER, "Expected struct field name");
            final var colon = consume(PbsTokenKind.COLON, "Expected ':' after struct field name");
            if (colon.kind() == PbsTokenKind.COLON)
                context.presentName(fieldName, PbsSemanticKind.FIELD);
            final var typeRef = typeParser.parseTypeRef();
            PbsAst.Expression defaultValue = null;
            if (cursor.match(PbsTokenKind.EQUAL)) defaultValue = exprParser.parseExpression();
            fields.add(
                    new PbsAst.StructField(
                            fieldName.lexeme(),
                            typeRef,
                            isPublic,
                            isMutable,
                            defaultValue,
                            span(
                                    start.start(),
                                    defaultValue == null
                                            ? typeRef.span().getEnd()
                                            : defaultValue.span().getEnd())));
        } while (cursor.match(PbsTokenKind.COMMA) && !cursor.check(PbsTokenKind.RIGHT_PAREN));

        return fields;
    }

    private StructBodyParse parseStructBodyAndConsumeRightBrace(final PbsToken leftBrace) {
        final var methods = new ArrayList<PbsAst.FunctionDecl>();
        final var ctors = new ArrayList<PbsAst.CtorDecl>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            var attributes = ReadOnlyList.<PbsAst.Attribute>empty();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                attributes = attributeParser.parseAttributeList();
            }
            boolean privateMethod = cursor.matchWord("private");
            if (cursor.match(PbsTokenKind.FN)) {
                var method = parseFunctionLike(cursor.previous(), attributes);
                if (privateMethod) {
                    var annotations = new ArrayList<>(method.attributes().asList());
                    annotations.add(
                            new PbsAst.Attribute(
                                    "PrivateMethod", ReadOnlyList.empty(), method.span()));
                    method =
                            new PbsAst.FunctionDecl(
                                    method.name(),
                                    method.typeParameters(),
                                    method.parameters(),
                                    method.returnKind(),
                                    method.returnType(),
                                    method.resultErrorType(),
                                    ReadOnlyList.wrap(annotations),
                                    method.lifecycleMarker(),
                                    method.body(),
                                    method.span());
                }
                methods.add(method);
                continue;
            }
            if (!attributes.isEmpty()) {
                reportAttributesNotAllowed(
                        attributes, "Attributes are valid only on struct methods in struct bodies");
            }
            if (privateMethod)
                report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_EXPECTED_TOKEN,
                        "Expected fn after private");
            if (cursor.match(PbsTokenKind.CTOR)) {
                ctors.add(parseCtorDeclarationInBody(cursor.previous()));
                continue;
            }
            report(
                    cursor.peek(),
                    ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                    "Struct body accepts only 'fn' methods and 'ctor' declarations");
            cursor.advance();
        }
        final var rightBrace = consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end struct body");
        return new StructBodyParse(
                ReadOnlyList.wrap(methods), ReadOnlyList.wrap(ctors), rightBrace.end());
    }

    private PbsAst.CtorDecl parseCtorDeclarationInBody(final PbsToken ctorToken) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected constructor name");
        if (name.kind() == PbsTokenKind.IDENTIFIER && cursor.check(PbsTokenKind.LEFT_PAREN))
            context.presentName(name, PbsSemanticKind.CONSTRUCTOR);
        consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after constructor name");
        final var parameters = typeParser.parseParametersUntilRightParen();
        consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after constructor parameters");
        final var body = parseBlock();
        return new PbsAst.CtorDecl(
                name.lexeme(),
                ReadOnlyList.wrap(parameters),
                body,
                span(ctorToken.start(), body.span().getEnd()));
    }

    private PbsAst.ContractDecl parseContractDeclaration(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected contract name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.CONTRACT);
        final var typeParameters = typeParser.parseTypeParameters();
        consume(PbsTokenKind.LEFT_BRACE, "Expected '{' to start contract body");
        final var signatures = new ArrayList<PbsAst.FunctionSignature>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            var signatureAttributes = ReadOnlyList.<PbsAst.Attribute>empty();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                signatureAttributes = attributeParser.parseAttributeList();
                if (isOrdinaryMode()) {
                    reportAttributesNotAllowed(
                            signatureAttributes,
                            "Attributes are not allowed in ordinary .pbs source modules");
                    signatureAttributes = ReadOnlyList.empty();
                }
            }
            if (!cursor.match(PbsTokenKind.FN)) {
                report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Contract body accepts only function signatures");
                cursor.advance();
                continue;
            }
            signatures.add(parseFunctionSignature(cursor.previous(), signatureAttributes));
        }
        final var rightBrace =
                consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end contract body");
        return new PbsAst.ContractDecl(
                name.lexeme(),
                typeParameters,
                ReadOnlyList.wrap(signatures),
                attributes,
                span(declareToken.start(), rightBrace.end()));
    }

    private PbsAst.ServiceDecl parseServiceDeclaration(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected service name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.SERVICE);
        consume(PbsTokenKind.LEFT_BRACE, "Expected '{' to start service body");
        final var methods = new ArrayList<PbsAst.FunctionDecl>();
        final var constants = new ArrayList<PbsAst.ConstDecl>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            var methodAttributes = ReadOnlyList.<PbsAst.Attribute>empty();
            if (cursor.check(PbsTokenKind.LEFT_BRACKET)) {
                methodAttributes = attributeParser.parseAttributeList();
            }
            if (cursor.match(PbsTokenKind.DECLARE)) {
                var declaration = cursor.previous();
                consume(PbsTokenKind.CONST, "Expected const in service declaration");
                constants.add(parseConstDeclaration(declaration, methodAttributes));
                continue;
            }
            if (!cursor.match(PbsTokenKind.FN)) {
                if (!methodAttributes.isEmpty()) {
                    reportAttributesNotAllowed(
                            methodAttributes,
                            "Attributes are valid only on service methods in service bodies");
                }
                report(
                        cursor.peek(),
                        ParseErrors.E_PARSE_INVALID_DECL_SHAPE,
                        "Service body accepts methods and declare const declarations");
                cursor.advance();
                continue;
            }
            if (methodAttributes.stream().anyMatch(a -> "IntrinsicCall".equals(a.name()))) {
                var signature = parseFunctionSignature(cursor.previous(), methodAttributes);
                methods.add(
                        new PbsAst.FunctionDecl(
                                signature.name(),
                                signature.parameters(),
                                signature.returnKind(),
                                signature.returnType(),
                                signature.resultErrorType(),
                                signature.attributes(),
                                PbsAst.LifecycleMarker.NONE,
                                new PbsAst.Block(ReadOnlyList.empty(), null, signature.span()),
                                signature.span()));
            } else methods.add(parseFunctionLike(cursor.previous(), methodAttributes));
        }
        final var rightBrace =
                consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end service body");
        return new PbsAst.ServiceDecl(
                name.lexeme(),
                ReadOnlyList.wrap(methods),
                ReadOnlyList.wrap(constants),
                attributes,
                span(declareToken.start(), rightBrace.end()));
    }

    private PbsAst.ErrorDecl parseErrorDeclaration(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected error name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.ERROR);
        consume(PbsTokenKind.LEFT_BRACE, "Expected '{' to start error body");
        final var cases = new ArrayList<String>();
        while (!cursor.check(PbsTokenKind.RIGHT_BRACE) && !cursor.isAtEnd()) {
            final var caseToken = consume(PbsTokenKind.IDENTIFIER, "Expected error case label");
            cases.add(caseToken.lexeme());
            consume(PbsTokenKind.SEMICOLON, "Expected ';' after error case label");
        }
        final var rightBrace = consume(PbsTokenKind.RIGHT_BRACE, "Expected '}' to end error body");
        return new PbsAst.ErrorDecl(
                name.lexeme(),
                ReadOnlyList.wrap(cases),
                attributes,
                span(declareToken.start(), rightBrace.end()));
    }

    private PbsAst.EnumDecl parseEnumDeclaration(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected enum name");
        if (name.kind() == PbsTokenKind.IDENTIFIER) context.presentName(name, PbsSemanticKind.ENUM);
        consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after enum name");

        final var cases = new ArrayList<PbsAst.EnumCase>();
        final var caseLabels = new HashMap<String, Span>();
        final var explicitCaseIds = new HashMap<Long, Span>();
        var hasExplicitCases = false;
        var hasImplicitCases = false;
        if (!cursor.check(PbsTokenKind.RIGHT_PAREN)) {
            do {
                final var caseName = consume(PbsTokenKind.IDENTIFIER, "Expected enum case label");
                final var caseNameSpan = span(caseName.start(), caseName.end());
                Long explicitValue = null;
                if (cursor.match(PbsTokenKind.EQUAL)) {
                    final var intToken =
                            consume(
                                    PbsTokenKind.INT_LITERAL,
                                    "Expected integer literal after '=' in enum case");
                    final var intTokenSpan = span(intToken.start(), intToken.end());
                    explicitValue = parseLongOrNull(intToken.lexeme());
                    hasExplicitCases = true;
                    if (explicitValue == null) {
                        report(
                                intToken,
                                ParseErrors.E_PARSE_INVALID_ENUM_FORM,
                                "Invalid explicit enum identifier");
                    } else {
                        final var firstIdSpan =
                                explicitCaseIds.putIfAbsent(explicitValue, intTokenSpan);
                        if (firstIdSpan != null) {
                            Diagnostics.error(
                                    context.diagnostics(),
                                    ParseErrors.E_PARSE_DUPLICATE_ENUM_CASE_ID.name(),
                                    "Duplicate explicit enum identifier '%s'"
                                            .formatted(explicitValue),
                                    intTokenSpan,
                                    List.of(
                                            new RelatedSpan(
                                                    "First explicit enum identifier is here",
                                                    firstIdSpan)));
                        }
                    }
                } else {
                    hasImplicitCases = true;
                }

                final var firstLabelSpan = caseLabels.putIfAbsent(caseName.lexeme(), caseNameSpan);
                if (firstLabelSpan != null) {
                    Diagnostics.error(
                            context.diagnostics(),
                            ParseErrors.E_PARSE_DUPLICATE_ENUM_CASE_LABEL.name(),
                            "Duplicate enum case label '%s'".formatted(caseName.lexeme()),
                            caseNameSpan,
                            List.of(
                                    new RelatedSpan(
                                            "First enum case label is here", firstLabelSpan)));
                }

                cases.add(
                        new PbsAst.EnumCase(
                                caseName.lexeme(),
                                explicitValue,
                                span(caseName.start(), cursor.previous().end())));
            } while (cursor.match(PbsTokenKind.COMMA) && !cursor.check(PbsTokenKind.RIGHT_PAREN));
        }

        if (hasExplicitCases && hasImplicitCases) {
            report(
                    name,
                    ParseErrors.E_PARSE_INVALID_ENUM_FORM,
                    "Enum declarations cannot mix implicit and explicit case identifiers");
        }

        final var rightParen = consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after enum cases");
        final var semicolon =
                consume(PbsTokenKind.SEMICOLON, "Expected ';' after enum declaration");
        return new PbsAst.EnumDecl(
                name.lexeme(),
                ReadOnlyList.wrap(cases),
                attributes,
                span(declareToken.start(), Math.max(rightParen.end(), semicolon.end())));
    }

    private PbsAst.FunctionDecl parseFunctionLike(
            final PbsToken fnToken, final ReadOnlyList<PbsAst.Attribute> pendingAttributes) {
        return parseFunctionLike(fnToken, pendingAttributes, false);
    }

    private PbsAst.FunctionDecl parseFunctionLike(
            final PbsToken fnToken,
            final ReadOnlyList<PbsAst.Attribute> pendingAttributes,
            final boolean topLevel) {
        var lifecycleMarker = validateAndResolveLifecycleMarker(pendingAttributes);
        if (!topLevel && lifecycleMarker != PbsAst.LifecycleMarker.NONE) {
            reportAttributesNotAllowed(
                    pendingAttributes,
                    "Lifecycle markers are valid only on top-level userland functions");
            lifecycleMarker = PbsAst.LifecycleMarker.NONE;
        }
        final var name = consumeCallableName();
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, topLevel ? PbsSemanticKind.FUNCTION : PbsSemanticKind.METHOD);
        final var typeParameters = typeParser.parseTypeParameters();
        consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after function name");
        final var parameters = typeParser.parseParametersUntilRightParen();
        final var rightParen =
                consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after parameter list");

        final var returnSpec = typeParser.parseCallableReturnSpec(rightParen);

        final var body = parseBlock();
        return new PbsAst.FunctionDecl(
                name.lexeme(),
                typeParameters,
                ReadOnlyList.wrap(parameters),
                returnSpec.kind(),
                returnSpec.returnType(),
                returnSpec.resultErrorType(),
                pendingAttributes,
                lifecycleMarker,
                body,
                span(fnToken.start(), body.span().getEnd()));
    }

    private PbsAst.FunctionSignature parseFunctionSignature(
            final PbsToken fnToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consumeCallableName();
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.METHOD);
        consume(PbsTokenKind.LEFT_PAREN, "Expected '(' after function name");
        final var parameters = typeParser.parseParametersUntilRightParen();
        final var rightParen =
                consume(PbsTokenKind.RIGHT_PAREN, "Expected ')' after parameter list");

        final var returnSpec = typeParser.parseCallableReturnSpec(rightParen);

        long end = returnSpec.returnType().span().getEnd();
        if (REQUIRE_SEMICOLON) {
            end = consume(PbsTokenKind.SEMICOLON, "Expected ';' after function signature").end();
        }

        return new PbsAst.FunctionSignature(
                name.lexeme(),
                ReadOnlyList.wrap(parameters),
                returnSpec.kind(),
                returnSpec.returnType(),
                returnSpec.resultErrorType(),
                attributes,
                span(fnToken.start(), end));
    }

    private PbsToken consumeCallableName() {
        if (cursor.check(PbsTokenKind.IDENTIFIER) || cursor.check(PbsTokenKind.NEW)) {
            return cursor.advance();
        }
        final var token = cursor.peek();
        report(
                token,
                ParseErrors.E_PARSE_EXPECTED_TOKEN,
                "Expected a function name, but found " + token.kind());
        if (!cursor.isAtEnd()) {
            return cursor.advance();
        }
        return token;
    }

    private PbsAst.ConstDecl parseConstDeclaration(
            final PbsToken declareToken, final ReadOnlyList<PbsAst.Attribute> attributes) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected constant name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.CONST);
        consume(PbsTokenKind.COLON, "Expected ':' after constant name");
        final var typeRef = typeParser.parseTypeRef();

        PbsAst.Expression initializer = null;
        if (cursor.match(PbsTokenKind.EQUAL)) {
            initializer = exprParser.parseExpression();
        }

        final var semicolon =
                consume(PbsTokenKind.SEMICOLON, "Expected ';' after constant declaration");
        return new PbsAst.ConstDecl(
                name.lexeme(),
                typeRef,
                initializer,
                attributes,
                span(declareToken.start(), semicolon.end()));
    }

    private PbsAst.GlobalDecl parseGlobalDeclaration(final PbsToken declareToken) {
        final var name = consume(PbsTokenKind.IDENTIFIER, "Expected global name");
        if (name.kind() == PbsTokenKind.IDENTIFIER)
            context.presentName(name, PbsSemanticKind.GLOBAL);
        consume(PbsTokenKind.COLON, "Expected ':' after global name");
        final var explicitType = typeParser.parseTypeRef();
        consume(PbsTokenKind.EQUAL, "Expected '=' after global type annotation");
        final var initializer = exprParser.parseExpression();
        final var semicolon =
                consume(PbsTokenKind.SEMICOLON, "Expected ';' after global declaration");
        return new PbsAst.GlobalDecl(
                name.lexeme(),
                explicitType,
                initializer,
                span(declareToken.start(), semicolon.end()));
    }

    private PbsAst.Block parseBlock() {
        return blockParserDelegate.parse();
    }

    private void rejectAttributesBeforeUnsupportedTopDecl(
            final ReadOnlyList<PbsAst.Attribute> attributes, final String targetSurface) {
        if (attributes.isEmpty()) {
            return;
        }
        reportAttributesNotAllowed(
                attributes, "Attributes are not allowed before " + targetSurface);
    }

    private void rejectUnsupportedDeclarationAttributes(
            final ReadOnlyList<PbsAst.Attribute> attributes, final String targetSurface) {
        for (final var attribute : attributes) {
            if ("Doc".equals(attribute.name())
                    || attribute.trustedSdkOrigin()
                            && Set.of(
                                            "SdkList",
                                            "SdkLinked",
                                            "SdkSet",
                                            "SdkMap",
                                            "SdkStack",
                                            "SdkQueue",
                                            "SdkMemcardBuffer",
                                            "SdkSceneRef",
                                            "SdkNativeTransform",
                                            "SdkNativeArena",
                                            "SdkNativeLiveScene",
                                            "SdkNativeLiveBehaviour",
                                            "StdlibFactoryOnly")
                                    .contains(attribute.name())
                            && "struct declarations".equals(targetSurface)) {
                continue;
            }
            Diagnostics.error(
                    context.diagnostics(),
                    ParseErrors.E_PARSE_ATTRIBUTES_NOT_ALLOWED.name(),
                    "Only [Doc] is allowed before " + targetSurface,
                    attribute.span());
        }
    }

    private void reportAttributesNotAllowed(
            final ReadOnlyList<PbsAst.Attribute> attributes, final String message) {
        for (final var attribute : attributes) {
            Diagnostics.error(
                    context.diagnostics(),
                    ParseErrors.E_PARSE_ATTRIBUTES_NOT_ALLOWED.name(),
                    message,
                    attribute.span());
        }
    }

    private boolean isNotInterfaceMode() {
        return context.parseMode() != PbsParser.ParseMode.INTERFACE_MODULE;
    }

    private boolean isOrdinaryMode() {
        return context.parseMode() == PbsParser.ParseMode.ORDINARY;
    }

    private PbsAst.LifecycleMarker validateAndResolveLifecycleMarker(
            final ReadOnlyList<PbsAst.Attribute> attributes) {
        if (attributes.isEmpty()) {
            return PbsAst.LifecycleMarker.NONE;
        }

        PbsAst.LifecycleMarker marker = PbsAst.LifecycleMarker.NONE;
        for (final var attribute : attributes) {
            final PbsAst.LifecycleMarker nextMarker;
            if (attribute.trustedSdkOrigin() && attribute.name().equals("DiscardableResult")) {
                if (!attribute.arguments().isEmpty()) {
                    reportAttributesNotAllowed(
                            attributes, "[DiscardableResult] takes no arguments");
                }
                continue;
            }
            if ("Doc".equals(attribute.name())
                    || attribute.trustedSdkOrigin()
                            && Set.of(
                                            "StoragePrimitive",
                                            "IdentityPrimitive",
                                            "SdkPrivate",
                                            "HostForward")
                                    .contains(attribute.name())) {
                continue;
            }
            if (!isOrdinaryMode()) {
                reportAttributesNotAllowed(
                        attributes, "Only [Doc] is allowed before interface executable methods");
                return PbsAst.LifecycleMarker.NONE;
            }
            nextMarker = PbsAst.LifecycleMarker.forAttribute(attribute.name());
            if (nextMarker == PbsAst.LifecycleMarker.NONE) {
                reportAttributesNotAllowed(
                        attributes,
                        "Only [Doc] and lifecycle markers [Init], [Frame], [BeforePause], [BeforeResume], [MemcardBoot] are allowed before top-level functions");
                return PbsAst.LifecycleMarker.NONE;
            }

            if (!attribute.arguments().isEmpty()) {
                reportAttributesNotAllowed(attributes, "Lifecycle markers do not accept arguments");
                return PbsAst.LifecycleMarker.NONE;
            }

            if (marker != PbsAst.LifecycleMarker.NONE && marker != nextMarker) {
                reportAttributesNotAllowed(
                        attributes, "Top-level functions cannot combine lifecycle markers");
                return PbsAst.LifecycleMarker.NONE;
            }
            marker = nextMarker;
        }
        return marker;
    }

    private PbsToken consume(final PbsTokenKind kind, final String message) {
        if (cursor.check(kind)) {
            return cursor.advance();
        }
        final var token = cursor.peek();
        report(token, ParseErrors.E_PARSE_EXPECTED_TOKEN, message + ", found " + token.kind());
        if (!cursor.isAtEnd()) {
            return cursor.advance();
        }
        return token;
    }

    private void report(final PbsToken token, final ParseErrors parseErrors, final String message) {
        context.report(token, parseErrors, message);
    }

    private Span span(final long start, final long end) {
        return context.span(start, end);
    }

    private Long parseLongOrNull(final String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private record StructBodyParse(
            ReadOnlyList<PbsAst.FunctionDecl> methods,
            ReadOnlyList<PbsAst.CtorDecl> ctors,
            long end) {}
}
