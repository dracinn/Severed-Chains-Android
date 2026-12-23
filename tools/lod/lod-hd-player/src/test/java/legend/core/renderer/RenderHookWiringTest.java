package legend.core.renderer;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IfTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.junit.jupiter.api.Test;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderHookWiringTest {
  private static final Path SOURCE = Path.of("src", "main", "java").toAbsolutePath();
  private static final Path RENDERER = SOURCE.resolve("legend/core/renderer/RenderEngine.java");
  private static final Path CONTEXT = SOURCE.resolve("legend/game/combat/trellis/HdRenderContext.java");
  private static final Map<Path, AxisUses> NATIVE_OFFSETS = Map.of(
    Path.of("legend/game/submap/AttachedSobjEffect.java"), new AxisUses(2, 2),
    Path.of("legend/game/submap/RetailSubmap.java"), new AxisUses(1, 1),
    Path.of("legend/game/submap/SMap.java"), new AxisUses(4, 4));

  private record AxisUses(int x, int y) {}

  @Test
  void legacyScreenCenteringDoesNotSpreadOutsideTheAdapter() throws IOException {
    final List<Path> candidates = new ArrayList<>();
    try(final var sources = Files.walk(SOURCE)) {
      for(final Path path : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
        if(!path.equals(CONTEXT) && Files.readString(path).contains("getScreenOffset")) {
          candidates.add(path);
        }
      }
    }
    final Map<Path, AxisUses> actual = new HashMap<>();
    parse(candidates, unit -> {
      final var scanner = new TreeScanner<Void, Void>() {
        private int xUses;
        private int yUses;

        @Override
        public Void visitBinary(final BinaryTree node, final Void unused) {
          if(node.getKind() == Tree.Kind.MINUS && unwrap(node.getRightOperand()) instanceof final LiteralTree literal
            && literal.getValue() instanceof final Number pixels) {
            final double value = pixels.doubleValue();
            if(value == 184 && hasOffset(node.getLeftOperand(), "getScreenOffsetX")) {
              this.xUses++;
            }
            if(value == 120 && hasOffset(node.getLeftOperand(), "getScreenOffsetY")) {
              this.yUses++;
            }
          }
          return super.visitBinary(node, unused);
        }
      };
      scanner.scan(unit, null);
      if(scanner.xUses != 0 || scanner.yUses != 0) {
        actual.put(SOURCE.relativize(Path.of(unit.getSourceFile().toUri())), new AxisUses(scanner.xUses, scanner.yUses));
      }
    });
    assertEquals(NATIVE_OFFSETS, actual, "Unexpected native centering counts (X/Y); route new uses through HdRenderContext");
  }

  @Test
  void opaquePassCallsDrawOpaqueHook() throws IOException {
    final List<IfTree> opaquePasses = new ArrayList<>();
    parse(List.of(RENDERER), unit ->
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethod(final MethodTree method, final Void unused) {
          if(method.getName().contentEquals("renderPool")) {
            new TreeScanner<Void, Void>() {
              @Override
              public Void visitForLoop(final ForLoopTree loop, final Void ignored) {
                if(loop.getCondition() != null && unwrap(loop.getCondition()).toString().equals("layer < entry.getLayers()")
                  && loop.getStatement() instanceof final BlockTree body) {
                  for(final Tree statement : body.getStatements()) {
                    if(statement instanceof final IfTree gate && unwrap(gate.getCondition()).toString().equals("entry.shouldRender(null, layer)")) {
                      opaquePasses.add(gate);
                    }
                  }
                }
                return super.visitForLoop(loop, ignored);
              }
            }.scan(method.getBody(), null);
          }
          return null;
        }
      }.scan(unit, null));

    assertEquals(1, opaquePasses.size(), "Expected one per-layer opaque pass in RenderEngine.renderPool");
    final var statements = assertInstanceOf(BlockTree.class, opaquePasses.getFirst().getThenStatement()).getStatements();
    assertEquals(1L, statements.stream()
      .filter(statement -> statement instanceof final ExpressionStatementTree expression
        && expression.getExpression().toString().equals("RenderEngineHooks.drawOpaque(entry, layer)"))
      .count(), "Expected one direct RenderEngineHooks.drawOpaque(entry, layer) call in the opaque pass");
  }

  @Test
  void windowDrawStartsMeasurementBeforeWorkAndCommitsItAfterMovement() throws IOException {
    final List<LambdaExpressionTree> callbacks = new ArrayList<>();
    parse(List.of(RENDERER), unit ->
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(final MethodInvocationTree node, final Void unused) {
          if(node.getMethodSelect().toString().equals("this.window.events().onDraw")) {
            assertEquals(1, node.getArguments().size());
            callbacks.add(assertInstanceOf(LambdaExpressionTree.class, node.getArguments().getFirst()));
          }
          return super.visitMethodInvocation(node, unused);
        }
      }.scan(unit, null));

    assertEquals(1, callbacks.size(), "Expected exactly one renderer window draw callback");
    final var statements = assertInstanceOf(BlockTree.class, callbacks.getFirst().getBody()).getStatements();
    final var measurement = assertInstanceOf(VariableTree.class, statements.getFirst());
    assertEquals("this.frameTiming.begin(RECORD_QUALIFICATION_FRAMES)", measurement.getInitializer().toString());
    assertEquals("this.handleMovement()", assertInstanceOf(ExpressionStatementTree.class,
      statements.get(statements.size() - 2)).getExpression().toString());
    assertEquals("this.frameTiming.commit(" + measurement.getName() + ")",
      assertInstanceOf(ExpressionStatementTree.class, statements.getLast()).getExpression().toString());
  }

  private static ExpressionTree unwrap(final ExpressionTree expression) {
    return expression instanceof final ParenthesizedTree grouped ? unwrap(grouped.getExpression()) : expression;
  }

  private static boolean hasOffset(final ExpressionTree expression, final String getter) {
    final ExpressionTree node = unwrap(expression);
    if(node instanceof final BinaryTree sum && sum.getKind() == Tree.Kind.PLUS) {
      return hasOffset(sum.getLeftOperand(), getter) || hasOffset(sum.getRightOperand(), getter);
    }
    if(node instanceof final MethodInvocationTree call && call.getArguments().isEmpty()) {
      final String name = call.getMethodSelect().toString();
      return name.equals(getter) || name.endsWith("." + getter);
    }
    return false;
  }

  private static void parse(final List<Path> sources, final Consumer<CompilationUnitTree> scan) throws IOException {
    final var compiler = ToolProvider.getSystemJavaCompiler();
    assertNotNull(compiler, "Source wiring guards require a JDK");
    final var diagnostics = new DiagnosticCollector<JavaFileObject>();
    try(final var files = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
      final var task = (JavacTask)compiler.getTask(null, files, diagnostics, List.of("-proc:none"), null, files.getJavaFileObjectsFromPaths(sources));
      for(final CompilationUnitTree unit : task.parse()) {
        scan.accept(unit);
      }
      assertTrue(diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR),
        () -> "Cannot check renderer wiring: " + diagnostics.getDiagnostics());
    }
  }
}
