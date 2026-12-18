package p.studio.api.ai;

import java.nio.file.Path;
import java.util.List;

/** Non-secret machine-local Studio launch settings. Arguments are a vector, never shell text. */
public record AcpSettings(String executable, List<String> arguments) {
    public AcpSettings {
        executable =
                executable == null || executable.isBlank()
                        ? defaultExecutable()
                        : executable.strip();
        arguments = arguments == null ? List.of() : List.copyOf(arguments);
        if (executable.indexOf('\0') >= 0 || arguments.stream().anyMatch(a -> a.indexOf('\0') >= 0))
            throw new IllegalArgumentException("Invalid ACP launch settings");
    }

    private static String defaultExecutable() {
        return Path.of(System.getProperty("user.home"), ".prometeu-studio", "bin", "codex-acp")
                .toString();
    }

    public static AcpSettings defaults() {
        return new AcpSettings(defaultExecutable(), List.of());
    }
}
