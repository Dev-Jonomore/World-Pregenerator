package mc.jonomore.worldPregenerator.template;

import mc.jonomore.worldPregenerator.generation.SeedEntry;
import mc.jonomore.worldPregenerator.generation.SeedParser;
import mc.jonomore.worldPregenerator.generation.SpawnPoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edge cases around {@link TemplateTest}: matcher backtracking, optional/variadic boundaries,
 * scalar types, {@code @} reference chains, shared-field variants, render-time checks, and
 * load-time validation.
 */
class TemplateEdgeCasesTest {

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

  private static final String SIMPLE_SEEDS = """
        syntax: "<seed>/<spawn...>"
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

  private static final Map<String, Object> SIMPLE_CONTEXT =
      Map.of("seed", 7L, "worlds", Map.of("overworld", "world_0"));

  // ---------------------------------------------------------------------------
  // Input matching: backtracking and ambiguity
  // ---------------------------------------------------------------------------

  @Test
  void matcherBacktracksWhenLiteralAlsoAppearsInsideValue() throws IOException {
    // <note> is a free string followed by "; <count>": the first ";" is inside the note,
    // so the shortest capture must be abandoned when <count> then fails to parse as an int.
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>; <note>; <count>"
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
          note: {type: string}
          count: {type: int}
        """, SIMPLE_MANHUNT);

    SeedEntry entry = SeedParser.parse("7/0,64,0; alpha;beta; 42", templates.input());

    assertEquals("alpha;beta", entry.fields().get("seeds_template.yml#placeholders.note"));
    assertEquals(42, entry.fields().get("seeds_template.yml#placeholders.count"));
  }

  @Test
  void adjacentPlaceholdersBacktrackByPattern() throws IOException {
    // No literal between <left> and <right>: only the split abc|123 satisfies both patterns.
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>; <left><right>"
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
          left: {type: string, pattern: "[a-z]+"}
          right: {type: string, pattern: "[0-9]+"}
        """, SIMPLE_MANHUNT);

    SeedEntry entry = SeedParser.parse("7/0,64,0; abc123", templates.input());

    assertEquals("abc", entry.fields().get("seeds_template.yml#placeholders.left"));
    assertEquals("123", entry.fields().get("seeds_template.yml#placeholders.right"));
  }

  @Test
  void repeatBacktracksWhenSeparatorStartsFollowingField() throws IOException {
    // The spawn repeat greedily tries to eat "/hello" as another spawn point, fails, and
    // must give it back to the literal "/" plus <note>.
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>/<note>"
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
          note: {type: string}
        """, SIMPLE_MANHUNT);

    SeedEntry entry = SeedParser.parse("7/0,64,0/1,2,3/hello", templates.input());

    assertEquals(
        List.of(new SpawnPoint(0, 64, 0), new SpawnPoint(1, 2, 3)), entry.spawnPoints());
    assertEquals("hello", entry.fields().get("seeds_template.yml#placeholders.note"));
  }

  @Test
  void optionalInputFieldPresentAndAbsent() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed> <note> /<spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          note: {type: string, optional: true}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: "/", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
        """, SIMPLE_MANHUNT);

    SeedEntry present = SeedParser.parse("7 hello /0,64,0", templates.input());
    assertEquals("hello", present.fields().get("seeds_template.yml#placeholders.note"));
    assertEquals(List.of(new SpawnPoint(0, 64, 0)), present.spawnPoints());

    SeedEntry absent = SeedParser.parse("7 /0,64,0", templates.input());
    assertFalse(absent.fields().containsKey("seeds_template.yml#placeholders.note"));
    assertEquals(7L, absent.seed());
    assertEquals(List.of(new SpawnPoint(0, 64, 0)), absent.spawnPoints());
  }

  @Test
  void variadicBoundariesMinZeroAndExactlyMax() throws IOException {
    TemplateSet tags = load("""
        syntax: "<seed>/<spawn...> [<tag...>]"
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
          tag:
            type: string
            repeat: {separator: ",", min: 0, max: 2}
        """, SIMPLE_MANHUNT);

    assertEquals(List.of(),
        SeedParser.parse("7/0,64,0 []", tags.input())
            .fields().get("seeds_template.yml#placeholders.tag"));
    assertEquals(List.of("a", "b"),
        SeedParser.parse("7/0,64,0 [a,b]", tags.input())
            .fields().get("seeds_template.yml#placeholders.tag"));

    TemplateSet spawns = load("""
        syntax: "<seed>: <spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: " | ", min: 1, max: 3}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
        """, SIMPLE_MANHUNT);

    assertEquals(3,
        SeedParser.parse("1: 0,0,0 | 1,1,1 | 2,2,2", spawns.input()).spawnPoints().size());
  }

  @Test
  void variadicBelowMinFailsNamingPlaceholder() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: "/", min: 2}
            placeholders:
              x: {type: int}
              y: {type: int}
              z: {type: int}
        """, SIMPLE_MANHUNT);

    TemplateException e = assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,64,0", templates.input()));
    assertTrue(e.getMessage().contains("<spawn...>"), e.getMessage());
    assertTrue(e.getMessage().contains("at least 2"), e.getMessage());
  }

  @Test
  void trailingTextAndLiteralMismatchAreNamed() throws IOException {
    TemplateSet trailing = load("""
        syntax: "<seed>/<spawn...> END"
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
        """, SIMPLE_MANHUNT);
    TemplateException e = assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,64,0 END junk", trailing.input()));
    assertTrue(e.getMessage().contains("trailing"), e.getMessage());

    TemplateSet literal = load("""
        syntax: "SEED <seed>/<spawn...>"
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
        """, SIMPLE_MANHUNT);
    TemplateException mismatch = assertThrows(TemplateException.class,
        () -> SeedParser.parse("SEDX 7/0,64,0", literal.input()));
    assertTrue(mismatch.getMessage().contains("SEED"), mismatch.getMessage());
  }

  // ---------------------------------------------------------------------------
  // Scalar types and domains
  // ---------------------------------------------------------------------------

  private TemplateSet scalarTemplates() throws IOException {
    return load("""
        syntax: "<seed>/<spawn...>; <ratio>; <flag>"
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
          ratio: {type: double, min: -10, max: 10}
          flag: {type: boolean}
        """, SIMPLE_MANHUNT);
  }

  @Test
  void doubleAndBooleanFieldsParse() throws IOException {
    TemplateSet templates = scalarTemplates();

    SeedEntry entry = SeedParser.parse("7/0,64,0; 2.5; TRUE", templates.input());
    assertEquals(2.5, entry.fields().get("seeds_template.yml#placeholders.ratio"));
    assertEquals(Boolean.TRUE, entry.fields().get("seeds_template.yml#placeholders.flag"));

    SeedEntry other = SeedParser.parse("7/0,64,0; -0.25; False", templates.input());
    assertEquals(-0.25, other.fields().get("seeds_template.yml#placeholders.ratio"));
    assertEquals(Boolean.FALSE, other.fields().get("seeds_template.yml#placeholders.flag"));

    // Scientific notation landing exactly on the inclusive max.
    SeedEntry edge = SeedParser.parse("7/0,64,0; 1e1; true", templates.input());
    assertEquals(10.0, edge.fields().get("seeds_template.yml#placeholders.ratio"));
  }

  @ParameterizedTest
  @CsvSource({
      "NaN, true",       // not a finite double
      "Infinity, true",  // not a finite double
      "1e999, true",     // overflows to infinity
      "10.5, true",      // above max
      "-10.5, true",     // below min
      "2.5, yes",        // boolean is only true/false
      "2.5, 1",
      "2.5, t",
  })
  void invalidDoubleAndBooleanValuesRejected(String ratio, String flag) throws IOException {
    TemplateSet templates = scalarTemplates();
    assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,64,0; " + ratio + "; " + flag, templates.input()));
  }

  @Test
  void numericDomainBoundsAreInclusive() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: "/", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int, min: -64, max: 320}
              z: {type: int}
        """, SIMPLE_MANHUNT);

    assertEquals(-64, SeedParser.parse("7/0,-64,0", templates.input()).spawnPoints().getFirst().y());
    assertEquals(320, SeedParser.parse("7/0,320,0", templates.input()).spawnPoints().getFirst().y());
    for (String line : List.of("7/0,-65,0", "7/0,321,0")) {
      TemplateException e = assertThrows(TemplateException.class,
          () -> SeedParser.parse(line, templates.input()));
      assertTrue(e.getMessage().contains("<y>"), e.getMessage());
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"abc123", "ABC", "abc def"})
  void patternIsAFullMatch(String note) throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>; <note>"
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
          note: {type: string, pattern: "[a-z]+"}
        """, SIMPLE_MANHUNT);

    TemplateException e = assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,64,0; " + note, templates.input()));
    assertTrue(e.getMessage().contains("<note>"), e.getMessage());
  }

  @Test
  void enumIsCaseSensitive() throws IOException {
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
          structure: {type: enum, values: [village_plains, desert_pyramid]}
        """, SIMPLE_MANHUNT);

    assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,64,0; Village_Plains", templates.input()));
  }

  // ---------------------------------------------------------------------------
  // Escapes
  // ---------------------------------------------------------------------------

  @Test
  void escapesInInputSyntaxAndOutputLiterals() throws IOException {
    TemplateSet templates = load("""
        syntax: '<seed> \\@ <spawn...> \\\\ <note>'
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
          note: {type: string}
        """, """
        seed: <seed>
        literal: \\<x\\> \\@home \\\\ end
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          overworld: {type: string, source: worlds.overworld}
        """);

    SeedEntry entry = SeedParser.parse("7 @ 0,64,0 \\ hello", templates.input());
    assertEquals(7L, entry.seed());
    assertEquals("hello", entry.fields().get("seeds_template.yml#placeholders.note"));

    String rendered = templates.output().render(SIMPLE_CONTEXT, Map.of());
    assertTrue(rendered.contains("literal: <x> @home \\ end\n"), rendered);
  }

  @Test
  void invalidEscapesAreLoadErrors() {
    assertAll(
        () -> {
          TemplateException e = assertThrows(TemplateException.class, () -> load("""
              syntax: '<seed> \\q <spawn...>'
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
              """, SIMPLE_MANHUNT));
          assertTrue(e.getMessage().contains("unknown escape"), e.getMessage());
        },
        () -> {
          TemplateException e = assertThrows(TemplateException.class, () -> load("""
              syntax: '<seed>\\'
              placeholders:
                seed: {type: long, bind: seed}
              """, SIMPLE_MANHUNT));
          assertTrue(e.getMessage().contains("trailing backslash"), e.getMessage());
        },
        () -> assertThrows(TemplateException.class, () -> load(SIMPLE_SEEDS, """
            seed: <seed>
            note: \\q
            ---
            placeholders:
              seed: {type: long, source: seed}
            """)));
  }

  // ---------------------------------------------------------------------------
  // Binding by renamed placeholders
  // ---------------------------------------------------------------------------

  @Test
  void renamedSeedSpawnAndCoordinatesBind() throws IOException {
    TemplateSet templates = load("""
        syntax: "<s>/<point...>"
        placeholders:
          s: {type: long, bind: seed}
          point:
            bind: spawn-points
            syntax: "<px>,<py>,<pz>"
            repeat: {separator: "/", min: 1}
            placeholders:
              px: {type: int, bind: x}
              py: {type: int, bind: y}
              pz: {type: int, bind: z}
        """, SIMPLE_MANHUNT);

    SeedEntry entry = SeedParser.parse("7/1,2,3/4,5,6", templates.input());
    assertEquals(7L, entry.seed());
    assertEquals(
        List.of(new SpawnPoint(1, 2, 3), new SpawnPoint(4, 5, 6)), entry.spawnPoints());
  }

  @Test
  void spawnWithoutZBindingFailsParsing() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>"
            repeat: {separator: "/", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int}
        """, SIMPLE_MANHUNT);

    TemplateException e = assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/1,2", templates.input()));
    assertTrue(e.getMessage().contains("does not bind a z"), e.getMessage());
  }

  @Test
  void duplicateInputPlaceholderRejectedButOutputMayRepeat() throws IOException {
    assertThrows(TemplateException.class, () -> load("""
        syntax: "<seed>/<spawn...> <seed>"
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
        """, SIMPLE_MANHUNT));

    TemplateSet templates = load(SIMPLE_SEEDS, """
        seed: <seed>
        again: <seed>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          overworld: {type: string, source: worlds.overworld}
        """);
    String rendered = templates.output().render(SIMPLE_CONTEXT, Map.of());
    assertTrue(rendered.contains("seed: 7\nagain: 7\n"), rendered);
  }

  // ---------------------------------------------------------------------------
  // @ references: chains, nested paths, @@
  // ---------------------------------------------------------------------------

  @Test
  void chainedReferenceThroughAliasFilePassesThroughRenamed() throws IOException {
    Files.writeString(dataFolder.resolve("alias.yml"),
        "structure: \"@seeds_template.yml#placeholders.structure\"\n");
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
          structure: {type: enum, values: [village_plains, desert_pyramid]}
        """, """
        seed: <seed>
        village: <village>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          village: "@alias.yml#structure"
          overworld: {type: string, source: worlds.overworld}
        """);

    SeedEntry entry = SeedParser.parse("7/0,64,0; desert_pyramid", templates.input());
    String rendered = templates.output().render(SIMPLE_CONTEXT, entry.fields());
    assertTrue(rendered.contains("village: desert_pyramid\n"), rendered);
  }

  @Test
  void referencesToNestedKeysListIndexesChainsAndDefinitionFields() throws IOException {
    Files.writeString(dataFolder.resolve("a.yml"), "value: \"@b.yml#deep.value\"\n");
    Files.writeString(dataFolder.resolve("b.yml"), "deep: {value: chained}\n");
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>"
        placeholders:
          seed: {type: long, bind: seed}
          spawn:
            bind: spawn-points
            syntax: "<x>,<y>,<z>"
            repeat: {separator: "/", min: 1}
            placeholders:
              x: {type: int}
              y: {type: int, min: "@config.yml#min-y", max: 320}
              z: {type: int}
        """, """
        seed: <seed>
        radius: <radius>
        name: <name>
        note: <note>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          radius: {type: int, source: "@config.yml#limits.radius"}
          name: {type: string, source: "@config.yml#names.1"}
          note: {type: string, source: "@a.yml#value"}
          overworld: {type: string, source: worlds.overworld}
        """, """
        limits: {radius: 800}
        names: [alpha, beta]
        min-y: -64
        """);

    // min came from config: -64 passes, -65 does not.
    assertEquals(-64, SeedParser.parse("7/0,-64,0", templates.input()).spawnPoints().getFirst().y());
    assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,-65,0", templates.input()));

    String rendered = templates.output().render(SIMPLE_CONTEXT, Map.of());
    assertTrue(rendered.contains("radius: 800\n"), rendered);
    assertTrue(rendered.contains("name: beta\n"), rendered);
    assertTrue(rendered.contains("note: chained\n"), rendered);
  }

  @Test
  void doubleAtIsALiteralAt() throws IOException {
    // @@ at the start of a syntax value is a literal @, not a reference.
    TemplateSet templates = load("""
        syntax: "@@<seed>/<spawn...>"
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
        """, SIMPLE_MANHUNT);
    assertEquals(7L, SeedParser.parse("@7/0,64,0", templates.input()).seed());

    // Likewise a source starting with @@ is the literal string, even though the rest
    // looks like a reference.
    TemplateSet literalSource = load(SIMPLE_SEEDS, """
        seed: <seed>
        note: <note>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          note: {type: string, source: "@@config.yml#generation-radius"}
          overworld: {type: string, source: worlds.overworld}
        """);
    String rendered = literalSource.output().render(SIMPLE_CONTEXT, Map.of());
    assertTrue(rendered.contains("note: \"@config.yml#generation-radius\"\n"), rendered);
  }

  // ---------------------------------------------------------------------------
  // Shared fields: variadic, optional, composite
  // ---------------------------------------------------------------------------

  @Test
  void sharedVariadicFieldRendersJoined() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...>; <tag...>"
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
          tag:
            type: string
            repeat: {separator: ",", min: 0, max: 3}
        """, """
        seed: <seed>
        tags: <tag...>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          tag: "@seeds_template.yml#placeholders.tag"
          overworld: {type: string, source: worlds.overworld}
        """);

    SeedEntry entry = SeedParser.parse("7/0,64,0; a,b,c", templates.input());
    assertTrue(templates.output().render(SIMPLE_CONTEXT, entry.fields())
        .contains("tags: a,b,c\n"));

    SeedEntry empty = SeedParser.parse("7/0,64,0;", templates.input());
    assertTrue(templates.output().render(SIMPLE_CONTEXT, empty.fields())
        .contains("tags: \n"));
  }

  @Test
  void sharedOptionalFieldAbsentRemovesItsLine() throws IOException {
    TemplateSet templates = load("""
        syntax: "<seed>/<spawn...> <note>"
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
          note: {type: string, optional: true}
        """, """
        seed: <seed>
        <note>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          note: "@seeds_template.yml#placeholders.note"
          overworld: {type: string, source: worlds.overworld}
        """);

    SeedEntry present = SeedParser.parse("7/0,64,0 hello world", templates.input());
    assertEquals("seed: 7\nhello world\nworlds:\n  overworld: world_0\n",
        templates.output().render(SIMPLE_CONTEXT, present.fields()));

    SeedEntry absent = SeedParser.parse("7/0,64,0", templates.input());
    assertEquals("seed: 7\nworlds:\n  overworld: world_0\n",
        templates.output().render(SIMPLE_CONTEXT, absent.fields()));
  }

  @Test
  void sharedCompositeFieldPassesThrough() throws IOException {
    // The referenced definition carries its syntax with it, so the composite renders in
    // the same shape it was captured in; its nested domains still apply on input.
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
          structure:
            syntax: "<kind>:<dist>"
            placeholders:
              kind: {type: enum, values: [village, pyramid]}
              dist: {type: int, min: 0}
        """, """
        seed: <seed>
        structure: <structure>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          structure: "@seeds_template.yml#placeholders.structure"
          overworld: {type: string, source: worlds.overworld}
        """);

    SeedEntry entry = SeedParser.parse("7/0,64,0; village:300", templates.input());
    assertEquals(Map.of("kind", "village", "dist", 300),
        entry.fields().get("seeds_template.yml#placeholders.structure"));
    assertTrue(templates.output().render(SIMPLE_CONTEXT, entry.fields())
        .contains("structure: village:300\n"));

    assertThrows(TemplateException.class,
        () -> SeedParser.parse("7/0,64,0; village:-5", templates.input()));
  }

  // ---------------------------------------------------------------------------
  // Output rendering
  // ---------------------------------------------------------------------------

  @Test
  void outputDomainsAreCheckedAtRenderTime() throws IOException {
    TemplateSet templates = load(SIMPLE_SEEDS, """
        seed: <seed>
        level: <level>
        mode: <mode>
        code: <code>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          level: {type: int, min: 1, max: 10, source: level}
          mode: {type: enum, values: [easy, hard], source: mode}
          code: {type: string, pattern: "[A-Z]+", source: code}
          overworld: {type: string, source: worlds.overworld}
        """);

    Map<String, Object> valid = Map.of(
        "seed", 7L, "level", 10, "mode", "hard", "code", "ABC",
        "worlds", Map.of("overworld", "world_0"));
    assertTrue(templates.output().render(valid, Map.of()).contains("level: 10\n"));

    assertAll(
        () -> {
          TemplateException e = assertThrows(TemplateException.class,
              () -> templates.output().render(
                  Map.of("seed", 7L, "level", 11, "mode", "hard", "code", "ABC",
                      "worlds", Map.of("overworld", "world_0")), Map.of()));
          assertTrue(e.getMessage().contains("<level>"), e.getMessage());
        },
        () -> {
          TemplateException e = assertThrows(TemplateException.class,
              () -> templates.output().render(
                  Map.of("seed", 7L, "level", 1, "mode", "nightmare", "code", "ABC",
                      "worlds", Map.of("overworld", "world_0")), Map.of()));
          assertTrue(e.getMessage().contains("<mode>"), e.getMessage());
        },
        () -> {
          TemplateException e = assertThrows(TemplateException.class,
              () -> templates.output().render(
                  Map.of("seed", 7L, "level", 1, "mode", "easy", "code", "abc",
                      "worlds", Map.of("overworld", "world_0")), Map.of()));
          assertTrue(e.getMessage().contains("<code>"), e.getMessage());
        });
  }

  @Test
  void outputRepeatSeparatorsAndEmptyOptionalRepeat() throws IOException {
    TemplateSet templates = load(SIMPLE_SEEDS, """
        seed: <seed>
        tags: <tag...>
        <maybe...>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          tag:
            type: string
            source: tags
            repeat: {separator: ", ", min: 0}
          maybe:
            type: string
            source: maybe
            optional: true
            repeat: {min: 0}
          overworld: {type: string, source: worlds.overworld}
        """);

    // Inline repeat joins with its separator; an empty optional repeat alone on a line
    // removes the line. The maybe repeat has no separator, so it defaults to newlines.
    String rendered = templates.output().render(Map.of(
        "seed", 7L, "tags", List.of("a", "b", "c"), "maybe", List.of(),
        "worlds", Map.of("overworld", "world_0")), Map.of());
    assertEquals("seed: 7\ntags: a, b, c\nworlds:\n  overworld: world_0\n", rendered);

    String other = templates.output().render(Map.of(
        "seed", 7L, "tags", List.of(), "maybe", List.of("p", "q"),
        "worlds", Map.of("overworld", "world_0")), Map.of());
    assertEquals("seed: 7\ntags: \np\nq\nworlds:\n  overworld: world_0\n", other);
  }

  @Test
  void outputRepeatCountAndListTypeEnforced() throws IOException {
    TemplateSet templates = load(SIMPLE_SEEDS, """
        seed: <seed>
        tags: <tag...>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          tag:
            type: string
            source: tags
            repeat: {separator: ",", min: 2, max: 3}
          overworld: {type: string, source: worlds.overworld}
        """);

    assertAll(
        () -> assertThrows(TemplateException.class, () -> templates.output().render(Map.of(
            "seed", 7L, "tags", List.of("a"),
            "worlds", Map.of("overworld", "world_0")), Map.of())),
        () -> assertThrows(TemplateException.class, () -> templates.output().render(Map.of(
            "seed", 7L, "tags", List.of("a", "b", "c", "d"),
            "worlds", Map.of("overworld", "world_0")), Map.of())),
        () -> assertThrows(TemplateException.class, () -> templates.output().render(Map.of(
            "seed", 7L, "tags", "not-a-list",
            "worlds", Map.of("overworld", "world_0")), Map.of())));
  }

  @Test
  void indentedAlonePlaceholderIndentsEveryBlockLine() throws IOException {
    String manhunt = "seed: <seed>\n"
        + "outer:\n"
        + "  <block>\n"
        + "worlds:\n"
        + "  overworld: <overworld>\n"
        + "---\n"
        + "placeholders:\n"
        + "  seed: {type: long, source: seed}\n"
        + "  block:\n"
        + "    source: block\n"
        + "    syntax: |\n"
        + "      a: <x>\n"
        + "\n"
        + "      b: <y>\n"
        + "    placeholders:\n"
        + "      x: {type: int}\n"
        + "      y: {type: int}\n"
        + "  overworld: {type: string, source: worlds.overworld}\n";
    TemplateSet templates = load(SIMPLE_SEEDS, manhunt);

    String rendered = templates.output().render(Map.of(
        "seed", 7L, "block", Map.of("x", 1, "y", 2),
        "worlds", Map.of("overworld", "world_0")), Map.of());

    // Every block line gets the placeholder line's indent; the blank line stays blank
    // rather than collecting trailing spaces.
    assertEquals("seed: 7\nouter:\n  a: 1\n\n  b: 2\nworlds:\n  overworld: world_0\n",
        rendered);
  }

  @Test
  void missingSourcePathFailsNamingPlaceholder() throws IOException {
    TemplateSet templates = load(SIMPLE_SEEDS, """
        seed: <seed>
        deep: <deep>
        nether: <nether>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          deep: {type: string, source: a.b.c}
          nether: {type: string, source: worlds.nether}
          overworld: {type: string, source: worlds.overworld}
        """);

    String rendered = templates.output().render(Map.of(
        "seed", 7L, "a", Map.of("b", Map.of("c", "found")),
        "worlds", Map.of("overworld", "world_0", "nether", "world_0_nether")), Map.of());
    assertTrue(rendered.contains("deep: found\n"), rendered);

    TemplateException missing = assertThrows(TemplateException.class,
        () -> templates.output().render(Map.of(
            "seed", 7L, "a", Map.of("b", Map.of("c", "found")),
            "worlds", Map.of("overworld", "world_0")), Map.of()));
    assertTrue(missing.getMessage().contains("<nether>"), missing.getMessage());

    // A path that runs through a scalar is missing, not a crash.
    TemplateException throughScalar = assertThrows(TemplateException.class,
        () -> templates.output().render(Map.of(
            "seed", 7L, "a", "scalar",
            "worlds", Map.of("overworld", "world_0", "nether", "world_0_nether")), Map.of()));
    assertTrue(throughScalar.getMessage().contains("<deep>"), throughScalar.getMessage());
  }

  @Test
  void scalarFormattingAtRender() throws IOException {
    TemplateSet templates = load(SIMPLE_SEEDS, """
        seed: <seed>
        ratio: <ratio>
        flag: <flag>
        note: <note>
        worlds:
          overworld: <overworld>
        ---
        placeholders:
          seed: {type: long, source: seed}
          ratio: {type: double, source: ratio}
          flag: {type: boolean, source: flag}
          note: {type: string, source: note}
          overworld: {type: string, source: worlds.overworld}
        """);

    String rendered = templates.output().render(Map.of(
        "seed", 7L, "ratio", 2.0, "flag", true, "note", "",
        "worlds", Map.of("overworld", "world_0")), Map.of());
    assertTrue(rendered.contains("ratio: 2\n"), rendered);
    assertTrue(rendered.contains("flag: true\n"), rendered);
    assertTrue(rendered.contains("note: \"\"\n"), rendered);

    String big = templates.output().render(Map.of(
        "seed", 7L, "ratio", 1.5, "flag", false, "note", "x",
        "worlds", Map.of("overworld", "world_0")), Map.of());
    assertTrue(big.contains("ratio: 1.5\n"), big);

    String huge = templates.output().render(Map.of(
        "seed", 7L, "ratio", 1e20, "flag", false, "note", "x",
        "worlds", Map.of("overworld", "world_0")), Map.of());
    assertTrue(huge.contains("ratio: 100000000000000000000\n"), huge);
  }

  @Test
  void crlfTemplateFilesLoadAndRenderCleanly() throws IOException {
    // Templates edited on Windows arrive with CRLF endings; the rendered manhunt.yml
    // should not inherit stray carriage returns.
    TemplateSet templates = load(
        SIMPLE_SEEDS.replace("\n", "\r\n"), SIMPLE_MANHUNT.replace("\n", "\r\n"));

    assertEquals(7L, SeedParser.parse("7/0,64,0", templates.input()).seed());
    String rendered = templates.output().render(SIMPLE_CONTEXT, Map.of());
    assertFalse(rendered.contains("\r"), rendered.replace("\r", "<CR>"));
    assertEquals("seed: 7\nworlds:\n  overworld: world_0\n", rendered);
  }

  // ---------------------------------------------------------------------------
  // Load-time validation
  // ---------------------------------------------------------------------------

  @Test
  void unknownKeysAreRejected() {
    assertAll(
        // Unknown top-level key in seeds_template.yml.
        () -> assertThrows(TemplateException.class,
            () -> load(SIMPLE_SEEDS + "extra: true\n", SIMPLE_MANHUNT)),
        // Unknown key inside a placeholder definition.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>"
            placeholders:
              seed: {type: long, bind: seed, colour: red}
              spawn:
                bind: spawn-points
                syntax: "<x>,<y>,<z>"
                repeat: {separator: "/", min: 1}
                placeholders:
                  x: {type: int}
                  y: {type: int}
                  z: {type: int}
            """, SIMPLE_MANHUNT)),
        // Unknown key below --- in manhunt_template.yml.
        () -> assertThrows(TemplateException.class,
            () -> load(SIMPLE_SEEDS, SIMPLE_MANHUNT + "extra: true\n")),
        // Unknown key inside a repeat block (a typo'd max must not be silently ignored).
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>"
            placeholders:
              seed: {type: long, bind: seed}
              spawn:
                bind: spawn-points
                syntax: "<x>,<y>,<z>"
                repeat: {separator: "/", min: 1, mx: 3}
                placeholders:
                  x: {type: int}
                  y: {type: int}
                  z: {type: int}
            """, SIMPLE_MANHUNT)));
  }

  @Test
  void inconsistentDefinitionsAreRejectedAtLoad() {
    assertAll(
        // min above max.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>; <level>"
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
              level: {type: int, min: 10, max: 1}
            """, SIMPLE_MANHUNT)),
        // repeat min above max.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>"
            placeholders:
              seed: {type: long, bind: seed}
              spawn:
                bind: spawn-points
                syntax: "<x>,<y>,<z>"
                repeat: {separator: "/", min: 3, max: 1}
                placeholders:
                  x: {type: int}
                  y: {type: int}
                  z: {type: int}
            """, SIMPLE_MANHUNT)),
        // enum without values.
        () -> assertThrows(TemplateException.class, () -> load("""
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
              structure: {type: enum}
            """, SIMPLE_MANHUNT)),
        // unknown type.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>; <when>"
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
              when: {type: date}
            """, SIMPLE_MANHUNT)),
        // invalid pattern.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>; <note>"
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
              note: {type: string, pattern: "[a-"}
            """, SIMPLE_MANHUNT)),
        // variadic use without a repeat definition.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>; <tag...>"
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
              tag: {type: string}
            """, SIMPLE_MANHUNT)),
        // plain use of a placeholder that has a repeat definition.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn>; <tag>"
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
              tag: {type: string}
            """, SIMPLE_MANHUNT)),
        // scalar type combined with a nested syntax.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...>; <pair>"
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
              pair:
                type: int
                syntax: "<a>:<b>"
                placeholders:
                  a: {type: int}
                  b: {type: int}
            """, SIMPLE_MANHUNT)),
        // manhunt template without the --- separator.
        () -> assertThrows(TemplateException.class,
            () -> load(SIMPLE_SEEDS, "seed: <seed>\n")),
        // no placeholder bound to spawn-points.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>"
            placeholders:
              seed: {type: long, bind: seed}
            """, SIMPLE_MANHUNT)));
  }

  @Test
  void inputBindingsAreValidatedAtLoad() {
    assertAll(
        // Seed defined and bound, but never used in the syntax: every seeds line would
        // fail at parse time instead of the template failing to load.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<spawn...>"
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
            """, SIMPLE_MANHUNT)),
        // Same for spawn-points defined but absent from the syntax.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>"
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
            """, SIMPLE_MANHUNT)),
        // Two placeholders bound to seed: one silently overwrites the other.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...> <seed2>"
            placeholders:
              seed: {type: long, bind: seed}
              seed2: {type: long, bind: seed}
              spawn:
                bind: spawn-points
                syntax: "<x>,<y>,<z>"
                repeat: {separator: "/", min: 1}
                placeholders:
                  x: {type: int}
                  y: {type: int}
                  z: {type: int}
            """, SIMPLE_MANHUNT)),
        // Two placeholders bound to spawn-points.
        () -> assertThrows(TemplateException.class, () -> load("""
            syntax: "<seed>/<spawn...> <more...>"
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
              more:
                bind: spawn-points
                syntax: "<x>,<y>,<z>"
                repeat: {separator: "/", min: 1}
                placeholders:
                  x: {type: int}
                  y: {type: int}
                  z: {type: int}
            """, SIMPLE_MANHUNT)));
  }
}
