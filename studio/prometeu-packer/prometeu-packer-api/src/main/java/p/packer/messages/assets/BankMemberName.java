package p.packer.messages.assets;

import java.util.regex.Pattern;

/** Public names are shared by all language frontends and scoped to one bank and member kind. */
public final class BankMemberName {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]++(?:-[A-Za-z0-9_]++)*+");

    private BankMemberName() {}

    public static boolean valid(String name) {
        return name != null && NAME.matcher(name).matches();
    }
}
