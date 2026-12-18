package p.studio.compiler.pbs;

import java.util.LinkedHashMap;
import java.util.Map;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.utilities.structures.ReadOnlyList;

/** Constant identities retain their service owner, including across imports. */
public final class PbsServiceConstants {
    private PbsServiceConstants() {}

    public static Map<String, PbsAst.ConstDecl> collect(ReadOnlyList<PbsAst.TopDecl> declarations) {
        var result = new LinkedHashMap<String, PbsAst.ConstDecl>();
        for (var declaration : declarations) {
            if (declaration instanceof PbsAst.ConstDecl constant)
                result.putIfAbsent(constant.name(), constant);
            if (declaration instanceof PbsAst.ServiceDecl service)
                for (var constant : service.constants())
                    result.putIfAbsent(service.name() + "." + constant.name(), constant);
        }
        return result;
    }

    public static String path(PbsAst.Expression expression) {
        if (expression instanceof PbsAst.IdentifierExpr name) return name.name();
        if (expression instanceof PbsAst.MemberExpr member) {
            var owner = path(member.receiver());
            return owner == null ? null : owner + "." + member.memberName();
        }
        return null;
    }
}
