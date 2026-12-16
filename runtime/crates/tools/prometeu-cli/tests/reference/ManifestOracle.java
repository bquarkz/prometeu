import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import p.packer.PackerWorkspaceService;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.api.shipper.ShipperLogEntry;
import p.studio.core.shipper.*;

public final class ManifestOracle {
  public static void main(String[] args) throws Exception {
    var root = Path.of(args[0]).toAbsolutePath();
    var packer = (PackerWorkspaceService) Proxy.newProxyInstance(PackerWorkspaceService.class.getClassLoader(), new Class[]{PackerWorkspaceService.class}, (p,m,a) -> { throw new AssertionError(m); });
    OperationExecutor executor = new OperationExecutor() { public <R> OperationHandle<R> submit(String s, Callable<R> task) { throw new AssertionError(); } };
    var service = new StudioShipperService((project, log) -> new CompilerBuildGateway.CompilerBuildOutput(null, List.of()), packer, new ObjectMapper(), executor);
    var method = StudioShipperService.class.getDeclaredMethod("writeManifest", ProjectReference.class, CompilerBuildGateway.CompilerBuildOutput.class, Path.class, List.class, Consumer.class);
    method.setAccessible(true);
    var project = new ProjectReference("Oracle Game", "1.2.3", "pbs", 1, ProjectTarget.Game, root);
    var build = new CompilerBuildGateway.CompilerBuildOutput(null, List.of("asset", "scene", "asset"));
    Path output = root.resolve("build"); Files.createDirectories(output);
    method.invoke(service, project, build, output, new ArrayList<ShipperLogEntry>(), (Consumer<ShipperLogEntry>) entry -> {});
    System.out.println(output.resolve("manifest.json"));
  }
}
