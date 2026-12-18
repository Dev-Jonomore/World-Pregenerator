package mc.jonomore.worldPregenerator.template;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-trip tests for the YAML scalar quoting in {@link OutputTemplate}
 * ({@code formatScalar}/{@code yamlString}/{@code needsQuoting}, the T3 fix).
 *
 * <p>Every value is rendered through a real output template as a {@code string} placeholder,
 * the rendered document is parsed back with Configurate's YAML loader, and the parsed
 * {@link ConfigurationNode#raw()} value must be the exact original {@link String}. Comparing
 * {@code raw()} (rather than {@code getString()}) also catches YAML resolving the scalar as a
 * boolean/number/null/timestamp whose {@code toString()} would coincidentally match.
 */
class YamlStringQuotingTest {

  @TempDir
  static Path dataFolder;

  private static TemplateSet templates;

  private static final String SEEDS_TEMPLATE = """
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

  private static final String MANHUNT_TEMPLATE = """
      note: <note>
      direction: <direction>
      ---
      placeholders:
        note: {type: string, source: note}
        direction:
          type: enum
          source: direction
          values: [NORTHEAST, "true", "*ref", "a #b", "123", "2026-12-17"]
      """;

  @BeforeAll
  static void loadTemplates() throws IOException {
    Files.writeString(dataFolder.resolve("seeds_template.yml"), SEEDS_TEMPLATE);
    Files.writeString(dataFolder.resolve("manhunt_template.yml"), MANHUNT_TEMPLATE);
    Files.writeString(dataFolder.resolve("config.yml"), "generation-radius: 1200\n");
    templates = TemplateSet.load(dataFolder);
  }

  // ---------------------------------------------------------------------------
  // Helpers
  // ---------------------------------------------------------------------------

  private static String render(String note, String direction) {
    return templates.output().render(Map.of("note", note, "direction", direction), Map.of());
  }

  private static ConfigurationNode parse(String rendered) throws IOException {
    return YamlConfigurationLoader.builder()
        .source(() -> new BufferedReader(new StringReader(rendered)))
        .build()
        .load();
  }

  /** Renders {@code value} as the note and asserts it parses back as the exact same string. */
  private static void assertRoundTrips(String value) throws IOException {
    String rendered = render(value, "NORTHEAST");
    Object raw = parse(rendered).node("note").raw();
    assertEquals(value, raw, () -> "value=" + escape(value)
        + " rendered=" + escape(rendered)
        + " parsed=" + (raw == null ? "null" : raw.getClass().getName() + " " + escape(String.valueOf(raw))));
  }

  /** Makes control/whitespace characters visible in failure messages. */
  private static String escape(String s) {
    StringBuilder out = new StringBuilder("\"");
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        default -> {
          if (c < 0x20 || (c >= 0x7f && c <= 0xa0) || c == 0x2028 || c == 0x2029 || c == 0xfeff) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }

  // ---------------------------------------------------------------------------
  // Empty / whitespace
  // ---------------------------------------------------------------------------

  static Stream<String> emptyAndWhitespace() {
    return Stream.of(
        "",
        " ",
        "   ",
        "\t",
        " \t ",
        " leading",
        "trailing ",
        " both ",
        "\tleading-tab",
        "trailing-tab\t",
        "  two leading",
        "two trailing  ",
        "hello world",   // single internal space is plain-safe
        "a  b",          // internal double space
        "a   b   c",
        "a\tb");         // internal tab
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("emptyAndWhitespace")
  void emptyAndWhitespaceRoundTrip(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Comments (#) and mappings (:)
  // ---------------------------------------------------------------------------

  static Stream<String> commentsAndColons() {
    return Stream.of(
        " #",
        "#x",
        "#",
        "# comment",
        "a #b",
        "a #",
        "frosty #2",
        "a\t#b",               // tab before # also starts a comment when plain
        "a#b",                 // no space before #: plain-safe
        "a#b#c",
        "C#",
        ": ",
        "key: value",
        "a: b: c",
        "trailing:",
        "a :",
        "a: ",
        ":",
        ":x",                  // colon not followed by space: plain-safe
        "::",
        "a::b",
        "a:b",                 // plain-safe
        "minecraft:village_snowy",
        "http://example.com/path",
        "a : b");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("commentsAndColons")
  void commentsAndColonsRoundTrip(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Leading indicators: alone, followed by space, and followed by text
  // ---------------------------------------------------------------------------

  static Stream<String> leadingIndicators() {
    return Stream.of(
        "*", "*ref", "* ref",
        "&", "&anchor", "& anchor",
        "!", "!tag", "! tag", "!!str x",
        "|", "| block", "|-",
        ">", "> folded", ">-",
        "'", "'single-quoted'", "'tis",
        "\"", "\"double-quoted\"",
        "%", "%YAML 1.2", "%percent",
        "@", "@at", "@ reserved",
        "`", "`tick", "` reserved",
        "#", "#hash",
        ",", ",comma",
        "-", "- item", "-x", "--", "---", "--- x", "- -",
        "?", "? key", "?x", "??", "?",
        ":", ": value", ":x",
        "[", "[x",
        "]", "]x",
        "{", "{x",
        "}", "}x",
        "=", "= value",        // YAML 1.1 "value" key indicator
        "<<",                  // YAML merge key
        "<value>",             // placeholder-looking text is just a string here
        "\\", "\\path");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("leadingIndicators")
  void leadingIndicatorsRoundTrip(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Flow indicators anywhere in the scalar
  // ---------------------------------------------------------------------------

  static Stream<String> flowCharacters() {
    return Stream.of(
        "a,b",
        "a, b",
        "one, two, three",
        "[bracket]",
        "{brace}",
        "a[b",
        "a]b",
        "a{b",
        "a}b",
        ",",
        "[]",
        "{}",
        "[a, b]",
        "{a: b}",
        "trailing,",
        ",leading");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("flowCharacters")
  void flowCharactersRoundTripInBlockContext(String value) throws IOException {
    assertRoundTrips(value);
  }

  /**
   * The flow-character quoting only really matters when the template places the placeholder
   * inside a flow mapping/sequence, so render the same values there too.
   */
  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(strings = {
      "a,b", "a, b", "[bracket]", "{brace}", "a]b", "a}b", "[]", "{}",
      "true", "", "world_0", "a #b", "key: value", "*ref", " leading"})
  void flowAndSequenceContextRoundTrip(String value, @TempDir Path folder) throws IOException {
    Files.writeString(folder.resolve("seeds_template.yml"), SEEDS_TEMPLATE);
    Files.writeString(folder.resolve("manhunt_template.yml"), """
        flow: {value: <note>}
        list:
          - <note>
        ---
        placeholders:
          note: {type: string, source: note}
        """);
    Files.writeString(folder.resolve("config.yml"), "generation-radius: 1200\n");
    TemplateSet flowTemplates = TemplateSet.load(folder);

    String rendered = flowTemplates.output().render(Map.of("note", value), Map.of());
    ConfigurationNode node = parse(rendered);
    assertEquals(value, node.node("flow", "value").raw(),
        () -> "flow context, value=" + escape(value) + " rendered=" + escape(rendered));
    assertEquals(value, node.node("list", 0).raw(),
        () -> "sequence context, value=" + escape(value) + " rendered=" + escape(rendered));
  }

  // ---------------------------------------------------------------------------
  // Boolean / null lookalikes (YAML 1.1 and 1.2 spellings)
  // ---------------------------------------------------------------------------

  static Stream<String> booleanAndNullLookalikes() {
    return Stream.of(
        "true", "True", "TRUE",
        "false", "False", "FALSE",
        "yes", "Yes", "YES",
        "no", "No", "NO",
        "on", "On", "ON",
        "off", "Off", "OFF",
        "y", "Y", "n", "N",
        "null", "Null", "NULL", "nUll",
        "~",
        "trueish",   // merely starts like a boolean: plain-safe, must still round-trip
        "nullable",
        "yesno",
        "off-by-one");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("booleanAndNullLookalikes")
  void booleanAndNullLookalikesRoundTripAsStrings(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Number lookalikes
  // ---------------------------------------------------------------------------

  static Stream<String> numberLookalikes() {
    return Stream.of(
        "123", "-4", "+4", "0", "-0", "+0",
        "0123", "0777",                    // old-style octal spelling
        "1.5", "-1.5", "+1.5", ".5", "-.5", "+.5", "1.", "-1.",
        "1e3", "1E3", "1e+3", "1e-3", "1.5e-3", ".5e2", "1.e3",
        "0x1F", "0X1f", "0xdead_BEEF", "0x0",
        "0o17", "0O17", "0o777",
        "0b1010", "0B1010",                // binary spelling
        ".inf", "-.inf", "+.inf", ".Inf", ".INF", "-.Inf",
        ".nan", ".NaN", ".NAN",
        "1_000", "1_000.5", "1_0_0",
        "1:30", "12:30", "1:2:30",         // sexagesimal (base-60) spelling
        "123abc",                          // merely starts like a number: plain-safe
        "1.2.3",
        "0x",                              // not a number at all
        "1e",
        "--1",
        "+-1");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("numberLookalikes")
  void numberLookalikesRoundTripAsStrings(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Date / timestamp lookalikes
  // ---------------------------------------------------------------------------

  static Stream<String> dateLookalikes() {
    return Stream.of(
        "2026-12-17",
        "2001-12-15",
        "2026-12-17T10:30:00Z",
        "2001-12-15T02:59:43.1Z",
        "2026-12-17 10:30:00",
        "2026-12-17t10:30:00.5+01:00",
        "12/17/2026",                      // not a YAML timestamp spelling: plain-safe
        "2026/12/17",
        "2026-12",                         // incomplete date: plain-safe
        "Dec 17, 2026");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("dateLookalikes")
  void dateLookalikesRoundTripAsStrings(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Quotes, backslashes, and control characters inside the value
  // ---------------------------------------------------------------------------

  static Stream<String> quotesBackslashesAndControls() {
    return Stream.of(
        "say \"hi\"",
        "it's",
        "a\"b",
        "a'b",
        "both \"double\" and 'single'",
        "\"already quoted\"",
        "'already quoted'",
        "back\\slash",
        "C:\\path\\to\\world",
        "trailing backslash\\",
        "\\n is not a newline here",
        "\\u0041",
        // Values that need quoting for another reason AND contain characters the
        // double-quoted form must escape:
        "*\"quoted\"\\",
        "a # \"b\" \\ c",
        "true \"x\"",
        "multi\nline",
        "line1\nline2\nline3",
        "trailing newline\n",
        "\nleading newline",
        "\n",
        "a\r\nb",
        "a\rb",
        "a\tb\tc",
        "\u0000",
        "a\u0000b",
        "\u0001\u0002\u0003",
        "bell\u0007",
        "escape\u001b[31mred\u001b[0m",
        "vertical\u000btab",
        "form\u000cfeed",
        "delete\u007fchar",
        "\u007f");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("quotesBackslashesAndControls")
  void quotesBackslashesAndControlsRoundTrip(String value) throws IOException {
    assertRoundTrips(value);
  }

  /**
   * Unicode line-break and C1 control characters: YAML treats NEL/LS/PS as line breaks and
   * forbids most C1 controls in plain scalars, so these need quoting/escaping to survive.
   */
  static Stream<String> unicodeBreaksAndC1Controls() {
    return Stream.of(
        "a\u0085b",        // NEL
        "a\u2028b",        // line separator
        "a\u2029b",        // paragraph separator
        "a\u0081b",        // C1 control
        "a\u009fb",        // C1 control
        "a\u00a0b",        // non-breaking space inside
        "\u00a0leading-nbsp",
        "trailing-nbsp\u00a0",
        "\ufeffleading-bom",
        "a\ufeffb");
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("unicodeBreaksAndC1Controls")
  void unicodeBreaksAndC1ControlsRoundTrip(String value) throws IOException {
    assertRoundTrips(value);
  }

  // ---------------------------------------------------------------------------
  // Unicode text
  // ---------------------------------------------------------------------------

  static Stream<String> unicodeText() {
    return Stream.of(
        "🏰 village",
        "seed 🌱",
        "村庄",
        "村庄 plains",
        "café",
        "naïve façade",
        "e\u0301 combining accent",
        "مرحبا بالعالم",
        "Ωμέγα",
        "🏰 #1 village",        // emoji plus a comment-looking suffix
        "café: ouvert");       // accented plus a mapping-looking colon
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @MethodSource("unicodeText")
  void unicodeTextRoundTrips(String value) throws IOException {
    assertRoundTrips(value);
  }

  @Test
  void veryLongStringsRoundTrip() throws IOException {
    assertRoundTrips("x".repeat(10_000));
    assertRoundTrips("word ".repeat(2_000).stripTrailing());
    assertRoundTrips("#" + "y".repeat(10_000));            // long and quoted
    assertRoundTrips("a #b ".repeat(1_000).stripTrailing());
    assertRoundTrips("🏰".repeat(1_000));
  }

  // ---------------------------------------------------------------------------
  // Plain-safe values stay unquoted (default output must stay byte-identical)
  // ---------------------------------------------------------------------------

  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(strings = {
      "world_0",
      "world_0_nether",
      "world_0_the_end",
      "minecraft:village_snowy",
      "minecraft:village_plains",
      "NORTHEAST",
      "ADJUSTED",
      "hello-world",
      "a.b_c",
      "village_plains",
      "a#b",
      "a:b",
      "-x",
      "?x",
      ":x",
      "hello world",
      "it's",
      "say \"hi\"",
      "back\\slash",
      "12/17/2026",
      "trueish",
      "123abc"})
  void plainSafeValuesStayUnquoted(String value) throws IOException {
    String rendered = render(value, "NORTHEAST");
    assertTrue(rendered.contains("note: " + value + "\n"),
        () -> "expected unquoted plain scalar for " + escape(value)
            + " but rendered " + escape(rendered));
    assertEquals(value, parse(rendered).node("note").raw());
  }

  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(strings = {
      "", "true", "123", "*ref", "a #b", "key: value", " leading", "trailing:",
      "[bracket]", "null", "~", ".inf", "2026-12-17"})
  void misreadValuesAreDoubleQuoted(String value) throws IOException {
    String rendered = render(value, "NORTHEAST");
    assertTrue(rendered.contains("note: \"" + value + "\"\n"),
        () -> "expected double-quoted scalar for " + escape(value)
            + " but rendered " + escape(rendered));
    assertEquals(value, parse(rendered).node("note").raw());
  }

  // ---------------------------------------------------------------------------
  // Enum-typed placeholder rendering
  // ---------------------------------------------------------------------------

  @ParameterizedTest(name = "[{index}] {0}")
  @ValueSource(strings = {"NORTHEAST", "true", "*ref", "a #b", "123", "2026-12-17"})
  void enumValuesRoundTripAsStrings(String value) throws IOException {
    String rendered = render("world_0", value);
    assertEquals(value, parse(rendered).node("direction").raw(),
        () -> "enum value=" + escape(value) + " rendered=" + escape(rendered));
  }

  @Test
  void plainEnumValueStaysUnquotedAndTrickyOnesAreQuoted() {
    assertTrue(render("world_0", "NORTHEAST").contains("direction: NORTHEAST\n"));
    assertTrue(render("world_0", "true").contains("direction: \"true\"\n"));
    assertTrue(render("world_0", "*ref").contains("direction: \"*ref\"\n"));
  }
}
