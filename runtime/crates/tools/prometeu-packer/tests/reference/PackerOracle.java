import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import p.packer.Packer;
import p.packer.messages.*;
public class PackerOracle {
  public static void main(String[] args) throws Exception {
    var root = Path.of(args[0]).toAbsolutePath();
    try (var packer = Packer.bootstrap(new ObjectMapper(), event -> {})) {
      var result = packer.workspaceService().packWorkspace(new PackWorkspaceRequest(new PackerProjectContext("reference", root), root.resolve("java-build")));
      System.out.println(result.status() + " " + result.summary());
      if (result.status() != PackerOperationStatus.SUCCESS) { System.out.println(result.diagnostics()); System.exit(1); }
    }
  }
}
