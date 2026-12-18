package mc.jonomore.worldPregenerator.generation;

import mc.jonomore.worldPregenerator.template.TemplateSet;
import mc.jonomore.worldPregenerator.util.ManhuntYaml;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edge cases for the parse-back check in {@link GenerationTask#validateRenderedManhunt}:
 * the validator compares spawn-point count, each point's x/y/z in order, the seed, and
 * worlds.overworld — and nothing else. A legit 0,0,0 spawn must pass (it is only a
 * renamed-keys symptom when the expected point is somewhere else), while count, order,
 * seed, and overworld mismatches must fail the seed. Nearest-structure and verification
 * blocks are deliberately not compared, since a template may omit those optional blocks.
 */
class RenderedManhuntValidationEdgeTest {

  private static final long SEED = 12345L;
  private static final String OVERWORLD = "world_0";

  private static ManhuntYaml.SpawnPoint point(int x, int y, int z) {
    return new ManhuntYaml.SpawnPoint(x, y, z, null);
  }

  private static ManhuntYaml.SpawnPoint richPoint(int x, int y, int z) {
    return new ManhuntYaml.SpawnPoint(x, y, z,
        new ManhuntYaml.NearestStructure("minecraft:village_plains", x + 200, z - 280, "NORTHEAST"),
        new ManhuntYaml.Verification("ADJUSTED", new ManhuntYaml.Position(x - 10, y - 2, z - 10)));
  }

  /** The values that were rendered, as built before the template runs. */
  private static ManhuntYaml values(List<ManhuntYaml.SpawnPoint> points) {
    return new ManhuntYaml(SEED, points, 1200, new ManhuntYaml.Worlds(OVERWORLD, null, null));
  }

  /** The same values as parsed back from the rendered manhunt.yml. */
  private static ManhuntYaml parsed(List<ManhuntYaml.SpawnPoint> points) {
    return parsed(SEED, points, new ManhuntYaml.Worlds(OVERWORLD, null, null));
  }

  private static ManhuntYaml parsed(long seed, List<ManhuntYaml.SpawnPoint> points,
                                    ManhuntYaml.Worlds worlds) {
    return new ManhuntYaml(seed, points, 1200, worlds);
  }

  // ---------------------------------------------------------------------------
  // Legitimate coordinates pass, including 0,0,0
  // ---------------------------------------------------------------------------

  @Test
  void legitZeroZeroZeroPointPasses() {
    // 0,0,0 is a real spawn here, not the renamed-keys symptom: expected == rendered
    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(
        values(List.of(point(0, 0, 0))),
        parsed(List.of(point(0, 0, 0)))));
  }

  @Test
  void singlePointPasses() {
    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(
        values(List.of(point(100, 64, 200))),
        parsed(List.of(point(100, 64, 200)))));
  }

  @Test
  void negativeCoordinatesPass() {
    List<ManhuntYaml.SpawnPoint> expected = List.of(
        point(-100, -64, -200),
        point(-29999984, 63, 29999984),
        point(0, -1, 0));
    List<ManhuntYaml.SpawnPoint> rendered = List.of(
        point(-100, -64, -200),
        point(-29999984, 63, 29999984),
        point(0, -1, 0));

    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(
        values(expected), parsed(rendered)));
  }

  @Test
  void manyPointsPass() {
    List<ManhuntYaml.SpawnPoint> expected = new ArrayList<>();
    List<ManhuntYaml.SpawnPoint> rendered = new ArrayList<>();
    for (int i = 0; i < 50; i++) {
      int x = i * 37 - 900;
      int y = 60 + (i % 9);
      int z = -i * 53 + 1200;
      expected.add(point(x, y, z));
      rendered.add(point(x, y, z));
    }
    // A legit 0,0,0 in the middle of the list must not trip the renamed-keys check
    expected.set(25, point(0, 0, 0));
    rendered.set(25, point(0, 0, 0));

    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(
        values(expected), parsed(rendered)));
  }

  @Test
  void duplicatePointsPass() {
    // Duplicates are compared positionally, so identical neighbours are fine
    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(
        values(List.of(point(10, 64, -10), point(10, 64, -10), point(0, 0, 0), point(10, 64, -10))),
        parsed(List.of(point(10, 64, -10), point(10, 64, -10), point(0, 0, 0), point(10, 64, -10)))));
  }

  // ---------------------------------------------------------------------------
  // A coordinate key missing from the rendered YAML parses back as 0
  // ---------------------------------------------------------------------------

  private static String manhuntYamlMissingZ() {
    return """
        seed: 12345
        spawn-points:
          - x: 100
            y: 64
        pregen-radius: 1200
        worlds:
          overworld: world_0
        """;
  }

  @Test
  void missingZInRenderedYamlIsRejectedWhenExpectedZIsNonzero() throws IOException {
    ManhuntYaml parsed = ManhuntYaml.fromString(manhuntYamlMissingZ());
    // The absent z key defaults to 0 on parse-back; the check is what catches it
    assertEquals(100, parsed.spawnPoints().getFirst().x());
    assertEquals(64, parsed.spawnPoints().getFirst().y());
    assertEquals(0, parsed.spawnPoints().getFirst().z());

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(
            values(List.of(point(100, 64, 200))), parsed));
    assertTrue(e.getMessage().contains("spawn point 1"), e.getMessage());
    assertTrue(e.getMessage().contains("100,64,0"), e.getMessage());
    assertTrue(e.getMessage().contains("expected 100,64,200"), e.getMessage());
  }

  @Test
  void missingZInRenderedYamlPassesWhenExpectedZReallyIsZero() throws IOException {
    ManhuntYaml parsed = ManhuntYaml.fromString(manhuntYamlMissingZ());
    assertEquals(0, parsed.spawnPoints().getFirst().z());

    // Rendered and expected agree at z=0, so the omitted key changed nothing
    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(
        values(List.of(point(100, 64, 0))), parsed));
  }

  // ---------------------------------------------------------------------------
  // Count and order mismatches
  // ---------------------------------------------------------------------------

  @Test
  void extraPointIsRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = parsed(List.of(
        point(100, 64, 200), point(-50, 70, 30), point(1, 65, 1)));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("rendered 3 spawn point(s)"), e.getMessage());
    assertTrue(e.getMessage().contains("expected 2"), e.getMessage());
    assertTrue(e.getMessage().contains(String.valueOf(SEED)), e.getMessage());
  }

  @Test
  void missingPointIsRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = parsed(List.of(point(100, 64, 200)));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("rendered 1 spawn point(s)"), e.getMessage());
    assertTrue(e.getMessage().contains("expected 2"), e.getMessage());
  }

  @Test
  void reorderedPointsAreRejected() {
    // Same set of points, wrong order: comparison is positional, so this fails
    ManhuntYaml values = values(List.of(point(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = parsed(List.of(point(-50, 70, 30), point(100, 64, 200)));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("spawn point 1"), e.getMessage());
    assertTrue(e.getMessage().contains("-50,70,30"), e.getMessage());
    assertTrue(e.getMessage().contains("expected 100,64,200"), e.getMessage());
  }

  @Test
  void coordinateMismatchMessageNamesThePointAndBothCoordinates() {
    // First point matches; only the second point's y is off
    ManhuntYaml values = values(List.of(point(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = parsed(List.of(point(100, 64, 200), point(-50, 71, 30)));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("spawn point 2"), e.getMessage());
    assertTrue(e.getMessage().contains("rendered spawn point 2 as -50,71,30"), e.getMessage());
    assertTrue(e.getMessage().contains("expected -50,70,30"), e.getMessage());
    assertTrue(e.getMessage().contains(String.valueOf(SEED)), e.getMessage());
  }

  // ---------------------------------------------------------------------------
  // Seed and overworld mismatches
  // ---------------------------------------------------------------------------

  @Test
  void seedMismatchIsRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200)));
    ManhuntYaml parsed = parsed(SEED + 1, List.of(point(100, 64, 200)),
        new ManhuntYaml.Worlds(OVERWORLD, null, null));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("rendered seed " + (SEED + 1)), e.getMessage());
    assertTrue(e.getMessage().contains("for seed " + SEED), e.getMessage());
  }

  @Test
  void overworldMismatchIsRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200)));
    ManhuntYaml parsed = parsed(SEED, List.of(point(100, 64, 200)),
        new ManhuntYaml.Worlds("world_1", null, null));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("worlds.overworld \"world_1\""), e.getMessage());
    assertTrue(e.getMessage().contains("instead of \"" + OVERWORLD + "\""), e.getMessage());
  }

  @Test
  void nullParsedWorldsIsRejected() {
    // Constructed directly: ManhuntYaml.fromString would already refuse a missing
    // worlds.overworld, but the validator must not NPE or wave it through either
    ManhuntYaml values = values(List.of(point(100, 64, 200)));
    ManhuntYaml parsed = parsed(SEED, List.of(point(100, 64, 200)), null);

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("worlds.overworld \"null\""), e.getMessage());
    assertTrue(e.getMessage().contains("instead of \"" + OVERWORLD + "\""), e.getMessage());
  }

  @Test
  void nullOverworldNameIsRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200)));
    ManhuntYaml parsed = parsed(SEED, List.of(point(100, 64, 200)),
        new ManhuntYaml.Worlds(null, null, null));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("worlds.overworld \"null\""), e.getMessage());
    assertTrue(e.getMessage().contains("instead of \"" + OVERWORLD + "\""), e.getMessage());
  }

  // ---------------------------------------------------------------------------
  // Empty / null spawn points
  // ---------------------------------------------------------------------------

  @Test
  void emptyParsedSpawnPointsAreRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200)));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed(List.of())));
    assertTrue(e.getMessage().contains("no spawn points"), e.getMessage());
    assertTrue(e.getMessage().contains(String.valueOf(SEED)), e.getMessage());
  }

  @Test
  void nullParsedSpawnPointsAreRejected() {
    ManhuntYaml values = values(List.of(point(100, 64, 200)));

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed(null)));
    assertTrue(e.getMessage().contains("no spawn points"), e.getMessage());
    assertTrue(e.getMessage().contains(String.valueOf(SEED)), e.getMessage());
  }

  @Test
  void emptyOnBothSidesIsStillRejected() {
    // Current semantics: an empty rendered list fails outright, even if the values
    // were empty too — a manhunt.yml with no spawn points never ships
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values(List.of()), parsed(List.of())));
    assertTrue(e.getMessage().contains("no spawn points"), e.getMessage());
  }

  // ---------------------------------------------------------------------------
  // Nearest-structure / verification are not compared (current semantics)
  // ---------------------------------------------------------------------------

  @Test
  void nearestStructureAndVerificationOmittedInParsedPasses() {
    ManhuntYaml values = values(List.of(richPoint(100, 64, 200), richPoint(-50, 70, 30)));
    ManhuntYaml parsed = parsed(List.of(point(100, 64, 200), point(-50, 70, 30)));

    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(values, parsed));
  }

  @Test
  void nearestStructureAndVerificationPresentInBothPasses() {
    ManhuntYaml values = values(List.of(richPoint(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = parsed(List.of(richPoint(100, 64, 200), point(-50, 70, 30)));

    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(values, parsed));
  }

  @Test
  void differingVerificationOriginalIsRejected() {
    // Optional blocks may be omitted, but when rendered they must match the computed values
    ManhuntYaml values = values(List.of(richPoint(100, 64, 200)));
    ManhuntYaml parsed = parsed(List.of(new ManhuntYaml.SpawnPoint(100, 64, 200,
        new ManhuntYaml.NearestStructure("minecraft:village_plains", 300, -80, "NORTHEAST"),
        new ManhuntYaml.Verification("ADJUSTED", new ManhuntYaml.Position(9999, -64, -9999)))));

    assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
  }

  @Test
  void differingNearestStructureIsRejected() {
    // Same compare-if-present rule as verification
    ManhuntYaml values = values(List.of(richPoint(100, 64, 200)));
    ManhuntYaml parsed = parsed(List.of(new ManhuntYaml.SpawnPoint(100, 64, 200,
        new ManhuntYaml.NearestStructure("minecraft:desert_pyramid", -5000, 5000, "SOUTHWEST"),
        new ManhuntYaml.Verification("ADJUSTED", new ManhuntYaml.Position(90, 62, 190)))));

    assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
  }

  // ---------------------------------------------------------------------------
  // End to end through a template render
  // ---------------------------------------------------------------------------

  private static void writeTemplates(Path dataFolder, String pointSyntax) throws IOException {
    Files.writeString(dataFolder.resolve("seeds_template.yml"), """
        syntax: "<seed>/<spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: "/"}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
        """);
    Files.writeString(dataFolder.resolve("manhunt_template.yml"), """
        seed: <seed>
        spawn-points:
        <point...>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          point:
            source: spawn-points
            syntax: "%s"
            repeat: {separator: "\\n", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
          overworld: {type: string, source: worlds.overworld}
        """.formatted(pointSyntax));
    Files.writeString(dataFolder.resolve("config.yml"), "generation-radius: 1200\n");
  }

  private static ManhuntYaml renderAndParse(Path dataFolder, ManhuntYaml values) throws IOException {
    String rendered = TemplateSet.load(dataFolder).output().render(values.contextMap(), Map.of());
    return ManhuntYaml.fromString(rendered);
  }

  @Test
  void templateRenamingOnlyZIsRejected(@TempDir Path dataFolder) throws IOException {
    writeTemplates(dataFolder, "- {x: <x>, y: <y>, pz: <z>}");

    ManhuntYaml values = values(List.of(point(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = renderAndParse(dataFolder, values);
    // x and y survive the render; only the renamed z parses back as 0
    assertEquals(100, parsed.spawnPoints().getFirst().x());
    assertEquals(64, parsed.spawnPoints().getFirst().y());
    assertEquals(0, parsed.spawnPoints().getFirst().z());

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("spawn point 1"), e.getMessage());
    assertTrue(e.getMessage().contains("100,64,0"), e.getMessage());
    assertTrue(e.getMessage().contains("expected 100,64,200"), e.getMessage());
  }

  @Test
  void templateRenamingOnlyZPassesWhenEveryZReallyIsZero(@TempDir Path dataFolder) throws IOException {
    writeTemplates(dataFolder, "- {x: <x>, y: <y>, pz: <z>}");

    // The renamed key drops z, but z was 0 anyway, so the shipped coordinates are right
    ManhuntYaml values = values(List.of(point(100, 64, 0), point(-50, 70, 0)));
    ManhuntYaml parsed = renderAndParse(dataFolder, values);
    assertEquals(0, parsed.spawnPoints().getFirst().z());

    assertDoesNotThrow(() -> GenerationTask.validateRenderedManhunt(values, parsed));
  }

  @Test
  void templateSwappingXAndYIsRejected(@TempDir Path dataFolder) throws IOException {
    writeTemplates(dataFolder, "- {x: <y>, y: <x>, z: <z>}");

    // x != y, so the swap is visible on parse-back (it would be undetectable if x == y)
    ManhuntYaml values = values(List.of(point(100, 64, 200), point(-50, 70, 30)));
    ManhuntYaml parsed = renderAndParse(dataFolder, values);
    assertEquals(64, parsed.spawnPoints().getFirst().x());
    assertEquals(100, parsed.spawnPoints().getFirst().y());
    assertEquals(200, parsed.spawnPoints().getFirst().z());

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("spawn point 1"), e.getMessage());
    assertTrue(e.getMessage().contains("64,100,200"), e.getMessage());
    assertTrue(e.getMessage().contains("expected 100,64,200"), e.getMessage());
  }
}
