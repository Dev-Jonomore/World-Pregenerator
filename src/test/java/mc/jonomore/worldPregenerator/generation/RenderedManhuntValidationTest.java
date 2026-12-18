package mc.jonomore.worldPregenerator.generation;

import mc.jonomore.worldPregenerator.template.TemplateSet;
import mc.jonomore.worldPregenerator.util.ManhuntYaml;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The parse-back check on rendered manhunt.yml: a template that renames the spawn x/y/z keys
 * parses back with every point at 0,0,0, which must fail the seed instead of shipping.
 */
class RenderedManhuntValidationTest {

  private static ManhuntYaml values() {
    return new ManhuntYaml(
        12345L,
        List.of(
            new ManhuntYaml.SpawnPoint(100, 64, 200,
                new ManhuntYaml.NearestStructure("minecraft:village_plains", 300, -80, "NORTHEAST"),
                new ManhuntYaml.Verification("ADJUSTED", new ManhuntYaml.Position(90, 62, 190))),
            new ManhuntYaml.SpawnPoint(-50, 70, 30, null)),
        1200,
        new ManhuntYaml.Worlds("world_0", null, null));
  }

  @Test
  void renamedSpawnKeysAreRejected(@TempDir Path dataFolder) throws IOException {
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
            syntax: "- {px: <x>, py: <y>, pz: <z>}"
            repeat: {separator: "\\n", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
          overworld: {type: string, source: worlds.overworld}
        """);
    Files.writeString(dataFolder.resolve("config.yml"), "generation-radius: 1200\n");

    ManhuntYaml values = values();
    String rendered = TemplateSet.load(dataFolder).output().render(values.contextMap(), Map.of());
    ManhuntYaml parsed = ManhuntYaml.fromString(rendered);
    // The renamed keys parse back as 0,0,0 — the check is what stands between that and a zip
    assertEquals(0, parsed.spawnPoints().getFirst().x());

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("0,0,0"), e.getMessage());
    assertTrue(e.getMessage().contains("100,64,200"), e.getMessage());
  }

  @Test
  void matchingCoordinatesPassEvenWhenOptionalBlocksAreOmitted() {
    ManhuntYaml values = values();
    ManhuntYaml parsed = new ManhuntYaml(
        values.seed(),
        List.of(
            new ManhuntYaml.SpawnPoint(100, 64, 200, null),
            new ManhuntYaml.SpawnPoint(-50, 70, 30, null)),
        values.pregenRadius(),
        values.worlds());

    GenerationTask.validateRenderedManhunt(values, parsed);
  }

  @Test
  void wrongPointCountIsRejected() {
    ManhuntYaml values = values();
    ManhuntYaml parsed = new ManhuntYaml(
        values.seed(),
        List.of(new ManhuntYaml.SpawnPoint(100, 64, 200, null)),
        values.pregenRadius(),
        values.worlds());

    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> GenerationTask.validateRenderedManhunt(values, parsed));
    assertTrue(e.getMessage().contains("expected 2"), e.getMessage());
  }
}
