package p.studio.app.install;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import p.studio.app.mcp.McpToolCatalog;

/** Packaging health check; it never starts the GUI or opens projects. */
public final class StudioInstallationProbe {
    public static void main(String[] args) throws Exception {
        var catalog = new McpToolCatalog(new ObjectMapper());
        if (catalog.names().isEmpty()) throw new IllegalStateException("Missing catalog");
        for (String type :
                List.of(
                        "javafx.application.Application",
                        "javafx.fxml.FXMLLoader",
                        "p.studio.app.App",
                        "java.net.http.HttpClient",
                        "com.sun.net.httpserver.HttpServer",
                        "org.tomlj.Toml"))
            Class.forName(type, false, StudioInstallationProbe.class.getClassLoader());
    }
}
