package mc.jonomore.worldPregenerator.template;

import mc.jonomore.worldPregenerator.generation.SeedEntry;
import mc.jonomore.worldPregenerator.generation.SeedParser;
import mc.jonomore.worldPregenerator.generation.SpawnPoint;
import mc.jonomore.worldPregenerator.util.ManhuntYaml;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TemplateTest {

  @TempDir
  Path dataFolder;

  private TemplateSet load(String seedsTemplate, String manhuntTemplate) throws IOException {
    return load(seedsTemplate, manhuntTemplate, "generation-radius: 1200\n");
  }

  private TemplateSet load(String seedsTemplate, String manhuntTemplate, String config)
      throws IOException {
    Files.writeString(dataFolder.resolve("seeds_template.yml"), seedsTemplate);
    Files.writeString(dataFolder.resolve("manhunt_template.yml"), manhuntTemplate);
    Files.writeString(dataFolder.resolve("config.yml"), config);
    return TemplateSet.load(dataFolder);
  }

  private static ManhuntYaml sampleManhunt() {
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

  // ---------------------------------------------------------------------------
  // Default templates reproduce today's formats
  // ---------------------------------------------------------------------------

  @Test
  void defaultInputTemplateParsesExistingFormat() {
    SeedEntry entry = SeedParser.parse(
        "  12345 / 100, 64, 200 /-50 ,70 , 30\t", TemplateSet.loadDefault().input());

    assertEquals(12345L, entry.seed());
    assertEquals(
        List.of(new SpawnPoint(100, 64, 200), new SpawnPoint(-50, 70, 30)), entry.spawnPoints());
  }

  @Test
  void defaultOutputTemplateReproducesManhuntYaml() throws IOException {
    ManhuntYaml sample = sampleManhunt();
    String rendered = TemplateSet.loadDefault().output().render(sample.contextMap(), Map.of());

    assertEquals(sample, ManhuntYaml.fromString(rendered));
    assertTrue(rendered.contains("seed: 12345\n"), rendered);
    assertTrue(rendered.contains("spawn-points:\n"), rendered);
    assertTrue(rendered.contains("  - x: 100\n"), rendered);
    assertTrue(rendered.contains("    nearest-structure:\n"), rendered);
    assertTrue(rendered.contains("      type: minecraft:village_plains\n"), rendered);
    assertTrue(rendered.contains("    verification:\n"), rendered);
    assertTrue(rendered.contains("      status: ADJUSTED\n"), rendered);
    assertTrue(rendered.contains("pregen-radius: 1200\n"), rendered);
    assertTrue(rendered.contains("worlds:\n  overworld: world_0\n"), rendered);
    assertFalse(rendered.contains("nether"), rendered);
    assertFalse(rendered.contains("end:"), rendered);
  }

  @Test
  void defaultOutputTemplateOmitsAbsentOptionals() throws IOException {
    ManhuntYaml bare = new ManhuntYaml(
        1L,
        List.of(new ManhuntYaml.SpawnPoint(0, 64, 0, null)),
        1200,
        new ManhuntYaml.Worlds("world_0", "world_0_nether", "world_0_the_end"));
    String rendered = TemplateSet.loadDefault().output().render(bare.contextMap(), Map.of());

    assertEquals(bare, ManhuntYaml.fromString(rendered));
    assertFalse(rendered.contains("nearest-structure"), rendered);
    assertFalse(rendered.contains("verification"), rendered);
    assertTrue(rendered.contains("  nether: world_0_nether\n"), rendered);
    assertTrue(rendered.contains("  end: world_0_the_end\n"), rendered);
  }

  // ---------------------------------------------------------------------------
  // Custom input syntax
  // ---------------------------------------------------------------------------

  private static final String CUSTOM_SEEDS = """
      syntax: "<seed>: <spawn...>; <structure>"
      placeholders:
        seed:
          type: long
          bind: seed
        spawn:
          bind: spawn-points
          syntax: "<x>,<y>,<z>"
          repeat:
            separator: " | "
            min: 1
            max: 3
          placeholders:
            x: {type: int}
            y: {type: int, min: -64, max: 320}
            z: {type: int}
        structure:
          type: enum
          values: [village_plains, desert_pyramid]
      """;

  private static final String SIMPLE_MANHUNT = """
      seed: <seed>
      worlds:
        overworld: <overworld>
      ---
      placeholders:
        seed: {type: long, source: seed}
        overworld: {type: string, source: worlds.overworld}
      """;

  @Test
  void customInputSyntaxWithVariadicSeparatorAndExtraField() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, SIMPLE_MANHUNT);

    SeedEntry entry = SeedParser.parse(
        "12345: 100,64,200 | -50,70,30; village_plains", templates.input());

    assertEquals(12345L, entry.seed());
    assertEquals(
        List.of(new SpawnPoint(100, 64, 200), new SpawnPoint(-50, 70, 30)), entry.spawnPoints());
    assertEquals(
        "village_plains",
        entry.fields().get("seeds_template.yml#placeholders.structure"));
  }

  @Test
  void variadicMaxIsEnforced() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, SIMPLE_MANHUNT);

    assertThrows(TemplateException.class, () -> SeedParser.parse(
        "1: 0,0,0 | 1,1,1 | 2,2,2 | 3,3,3; village_plains", templates.input()));
  }

  @Test
  void typeAndDomainFailuresNameThePlaceholder() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, SIMPLE_MANHUNT);

    TemplateException domain = assertThrows(TemplateException.class,
        () -> SeedParser.parse("1: 0,999,0; village_plains", templates.input()));
    assertTrue(domain.getMessage().contains("<y>"), domain.getMessage());

    TemplateException enumFailure = assertThrows(TemplateException.class,
        () -> SeedParser.parse("1: 0,64,0; igloo", templates.input()));
    assertTrue(enumFailure.getMessage().contains("<structure>"), enumFailure.getMessage());

    assertThrows(TemplateException.class,
        () -> SeedParser.parse("abc: 0,64,0; village_plains", templates.input()));
  }

  @Test
  void literalsWhitespaceAndEscapes() throws IOException {
    TemplateSet templates = load("""
        syntax: '<seed> \\<<spawn...>\\> <note>'
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: " / ", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
          note: {type: string, pattern: "[a-z ]+"}
        """, SIMPLE_MANHUNT);

    SeedEntry entry = SeedParser.parse("42   <1,2,3/4,5,6>  hello world", templates.input());

    assertEquals(42L, entry.seed());
    assertEquals(List.of(new SpawnPoint(1, 2, 3), new SpawnPoint(4, 5, 6)), entry.spawnPoints());
    assertEquals("hello world", entry.fields().get("seeds_template.yml#placeholders.note"));
  }

  // ---------------------------------------------------------------------------
  // Shared fields through @ references
  // ---------------------------------------------------------------------------

  private static final String MANHUNT_WITH_STRUCTURE = """
      seed: <seed>
      structure: <structure>
      worlds:
        overworld: <overworld>
      ---
      placeholders:
        seed: {type: long, source: seed}
        structure: "@seeds_template.yml#placeholders.structure"
        overworld: {type: string, source: worlds.overworld}
      """;

  @Test
  void referencedFieldPassesThrough() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, MANHUNT_WITH_STRUCTURE);
    SeedEntry entry = SeedParser.parse("7: 0,64,0; desert_pyramid", templates.input());

    String rendered = templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), entry.fields());

    assertTrue(rendered.contains("structure: desert_pyramid\n"), rendered);
  }

  @Test
  void renamedReferencedFieldPassesThrough() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        village: <village>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          village: "@seeds_template.yml#placeholders.structure"
          overworld: {type: string, source: worlds.overworld}
        """);
    SeedEntry entry = SeedParser.parse("7: 0,64,0; village_plains", templates.input());

    String rendered = templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), entry.fields());

    assertTrue(rendered.contains("village: village_plains\n"), rendered);
  }

  @Test
  void sameNamedIndependentFieldDoesNotPassThrough() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        structure: <structure>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          structure:
            type: string
            optional: true
          overworld: {type: string, source: worlds.overworld}
        """);
    SeedEntry entry = SeedParser.parse("7: 0,64,0; desert_pyramid", templates.input());

    String rendered = templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), entry.fields());

    assertFalse(rendered.contains("desert_pyramid"), rendered);
    assertTrue(rendered.contains("structure: \n"), rendered);
  }

  @Test
  void inputReferencingOutputDefinitionSharesTheField() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>; <structure>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: "/", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
          structure: "@manhunt_template.yml#placeholders.structure"
        """, """
        seed: <seed>
        structure: <structure>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          structure: {type: string}
          overworld: {type: string, source: worlds.overworld}
        """);
    SeedEntry entry = SeedParser.parse("7/0,64,0; igloo", templates.input());

    String rendered = templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), entry.fields());

    assertTrue(rendered.contains("structure: igloo\n"), rendered);
  }

  // ---------------------------------------------------------------------------
  // @ references to values
  // ---------------------------------------------------------------------------

  @Test
  void referenceToConfigValue() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        pregen-radius: <pregen-radius>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          pregen-radius:
            type: int
            source: "@config.yml#generation-radius"
          overworld: {type: string, source: worlds.overworld}
        """, "generation-radius: 800\n");

    String rendered = templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), Map.of());

    assertTrue(rendered.contains("pregen-radius: 800\n"), rendered);
  }

  @Test
  void missingFileAndKeyAreLoadErrorsNamingTheChain() {
    TemplateException missingFile = assertThrows(TemplateException.class,
        () -> load(CUSTOM_SEEDS, MANHUNT_WITH_STRUCTURE.replace(
            "@seeds_template.yml#placeholders.structure", "@nope.yml#placeholders.structure")));
    assertTrue(missingFile.getMessage().contains("nope.yml"), missingFile.getMessage());

    TemplateException missingKey = assertThrows(TemplateException.class,
        () -> load(CUSTOM_SEEDS, MANHUNT_WITH_STRUCTURE.replace(
            "@seeds_template.yml#placeholders.structure", "@seeds_template.yml#placeholders.nope")));
    assertTrue(missingKey.getMessage().contains("nope"), missingKey.getMessage());
  }

  @Test
  void referenceCycleIsALoadError() throws IOException {
    Files.writeString(dataFolder.resolve("a.yml"), "value: \"@b.yml#value\"\n");
    Files.writeString(dataFolder.resolve("b.yml"), "value: \"@a.yml#value\"\n");

    TemplateException cycle = assertThrows(TemplateException.class, () -> load(CUSTOM_SEEDS, """
        seed: <seed>
        note: <note>
        ---
        placeholders:
          seed: {type: long, source: seed}
          note:
            type: string
            source: "@a.yml#value"
        """));
    assertTrue(cycle.getMessage().contains("cycle"), cycle.getMessage());
    assertTrue(cycle.getMessage().contains("a.yml#value"), cycle.getMessage());
  }

  @Test
  void referenceCannotEscapeDataFolder() {
    TemplateException escape = assertThrows(TemplateException.class, () -> load(CUSTOM_SEEDS, """
        seed: <seed>
        note: <note>
        ---
        placeholders:
          seed: {type: long, source: seed}
          note:
            type: string
            source: "@../config.yml#generation-radius"
        """));
    assertTrue(escape.getMessage().contains("escapes"), escape.getMessage());
  }

  // ---------------------------------------------------------------------------
  // Output rendering failures
  // ---------------------------------------------------------------------------

  @Test
  void invalidRenderedYamlIsRejectedByValidation() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: [<seed>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          overworld: {type: string, source: worlds.overworld}
        """);

    String rendered = templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), Map.of());

    assertThrows(IOException.class, () -> ManhuntYaml.fromString(rendered));
  }

  @Test
  void missingOverworldIsRejectedByValidation() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        ---
        placeholders:
          seed: {type: long, source: seed}
        """);

    String rendered = templates.output().render(Map.of("seed", 7L), Map.of());

    IOException e = assertThrows(IOException.class, () -> ManhuntYaml.fromString(rendered));
    assertTrue(e.getMessage().contains("worlds.overworld"), e.getMessage());
  }

  @Test
  void stringFieldsThatYamlWouldMisreadAreQuoted() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        note: <note>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          note: {type: string, source: note}
          overworld: {type: string, source: worlds.overworld}
        """);

    // Unquoted, " #" would start a comment and silently cut the value; ": " would start a
    // mapping and a leading * an alias. All must round-trip as the exact string.
    for (String note : List.of(
        "frosty #2", "key: value", "*ref", "&anchor", "true", "123", " leading", "trail ",
        "a, b", "[bracket]", "multi\nline", "say \"hi\"")) {
      String rendered = templates.output().render(Map.of(
          "seed", 7L, "note", note, "worlds", Map.of("overworld", "world_0")), Map.of());
      var node = org.spongepowered.configurate.yaml.YamlConfigurationLoader.builder()
          .source(() -> new java.io.BufferedReader(new java.io.StringReader(rendered)))
          .build().load();
      assertEquals(note, node.node("note").getString(), rendered);
      assertEquals(7L, ManhuntYaml.fromString(rendered).seed());
    }
  }

  @Test
  void plainSafeStringsStayUnquoted() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        note: <note>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          note: {type: string, source: note}
          overworld: {type: string, source: worlds.overworld}
        """);

    String rendered = templates.output().render(Map.of(
        "seed", 7L, "note", "minecraft:village_snowy",
        "worlds", Map.of("overworld", "world_0")), Map.of());

    assertTrue(rendered.contains("note: minecraft:village_snowy\n"), rendered);
    assertTrue(rendered.contains("overworld: world_0\n"), rendered);
  }

  @Test
  void requiredPlaceholderWithoutValueFailsRendering() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, MANHUNT_WITH_STRUCTURE);

    TemplateException e = assertThrows(TemplateException.class, () -> templates.output().render(
        Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0")), Map.of()));
    assertTrue(e.getMessage().contains("<structure>"), e.getMessage());
  }

  @Test
  void undefinedPlaceholderIsALoadError() {
    assertThrows(TemplateException.class, () -> load(CUSTOM_SEEDS, """
        seed: <seed>
        mystery: <mystery>
        ---
        placeholders:
          seed: {type: long, source: seed}
        """));
  }

  @Test
  void outputRepeatAndOptionalBlocks() throws IOException {
    TemplateSet templates = load(CUSTOM_SEEDS, """
        seed: <seed>
        points:
        <point...>
        worlds:
          overworld: <overworld>
          <nether>
        ---
        placeholders:
          seed: {type: long, source: seed}
          point:
            source: spawn-points
            syntax: "- <x>,<y>,<z>"
            repeat: {separator: "\\n", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
          overworld: {type: string, source: worlds.overworld}
          nether:
            optional: true
            source: worlds.nether
            syntax: "nether: <value>"
        """);

    String rendered = templates.output().render(Map.of(
        "seed", 7L,
        "spawn-points", List.of(
            Map.of("x", 1, "y", 2, "z", 3),
            Map.of("x", 4, "y", 5, "z", 6)),
        "worlds", Map.of("overworld", "world_0")), Map.of());

    assertEquals("""
        seed: 7
        points:
        - 1,2,3
        - 4,5,6
        worlds:
          overworld: world_0
        """, rendered);
  }
}
