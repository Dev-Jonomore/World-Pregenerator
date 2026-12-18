package mc.jonomore.worldPregenerator.generation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T5 regression coverage for {@code GenerationState.FieldsMapAdapter}: the captured template
 * values in {@link SeedEntry#fields()} must survive a state.json save/load cycle (i.e. a
 * restart followed by /wp retry of a failed seed) with their exact value and numeric type.
 *
 * <p>The adapter's contract: integral numbers are written as plain integers and read back as
 * {@link Long} (so values beyond 2^53 do not round through Double the way Gson's default
 * Object handling would), fractional numbers stay {@link Double}, and strings, booleans,
 * nulls and nested maps/lists pass through unchanged. State files written before the adapter
 * existed hold the same plain numbers, so they must read back the same way.
 */
class GenerationStateFieldsTest {

  // 2^53: beyond this, consecutive integers are not all representable as a Double.
  private static final long TWO_POW_53 = 9007199254740992L;

  /** LinkedHashMap so tests can include null values, which Map.of rejects up front. */
  private static Map<String, Object> fields(Object... keysAndValues) {
    Map<String, Object> map = new LinkedHashMap<>();
    for (int i = 0; i < keysAndValues.length; i += 2) {
      map.put((String) keysAndValues[i], keysAndValues[i + 1]);
    }
    return map;
  }

  private static GenerationState roundTrip(Path dir, GenerationState state) throws Exception {
    File f = dir.resolve("state.json").toFile();
    state.save(f);
    GenerationState loaded = GenerationState.load(f);
    assertNotNull(loaded);
    return loaded;
  }

  /** Saves one failed seed carrying {@code fields} and returns the fields as loaded back. */
  private static Map<String, Object> roundTripFields(Path dir, Map<String, Object> fields)
      throws Exception {
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(42L, List.of(new SpawnPoint(1, 64, 2)), fields), "boom"));
    Map<String, Object> loaded =
        roundTrip(dir, state).getFailedSeeds().getFirst().seedEntry().fields();
    assertNotNull(loaded);
    return loaded;
  }

  private static GenerationState loadJson(Path dir, String json) throws Exception {
    File f = dir.resolve("state.json").toFile();
    Files.writeString(f.toPath(), json);
    GenerationState loaded = GenerationState.load(f);
    assertNotNull(loaded);
    return loaded;
  }

  private static Map<String, Object> loadFieldsJson(Path dir, String fieldsJson) throws Exception {
    GenerationState s = loadJson(dir, """
        {"failedSeeds":[{"seedEntry":{"seed":42,"spawnPoints":[{"x":1,"y":64,"z":2}],
        "fields":%s},"reason":"boom"}]}""".formatted(fieldsJson));
    Map<String, Object> loaded = s.getFailedSeeds().getFirst().seedEntry().fields();
    assertNotNull(loaded);
    return loaded;
  }

  private static void assertLongField(Map<String, Object> fields, String key, long expected) {
    Object value = fields.get(key);
    assertInstanceOf(Long.class, value,
        () -> "field '" + key + "' should read back as Long, was "
            + (value == null ? "null" : value.getClass().getSimpleName() + " " + value));
    assertEquals(expected, value, "field '" + key + "'");
  }

  private static void assertDoubleField(Map<String, Object> fields, String key, double expected) {
    Object value = fields.get(key);
    assertInstanceOf(Double.class, value,
        () -> "field '" + key + "' should read back as Double, was "
            + (value == null ? "null" : value.getClass().getSimpleName() + " " + value));
    // Raw bits, so -0.0 is not silently accepted as 0.0 (assertEquals on doubles would
    // also distinguish them, but bits make the intent explicit).
    assertEquals(Double.doubleToRawLongBits(expected),
        Double.doubleToRawLongBits((Double) value), "field '" + key + "'");
  }

  // ---------------------------------------------------------------- long values

  static Stream<Long> longValues() {
    return Stream.of(
        Long.MAX_VALUE,
        Long.MIN_VALUE,
        TWO_POW_53 + 1,          // smallest positive long a Double cannot represent
        TWO_POW_53 - 1,
        TWO_POW_53,
        -(TWO_POW_53 + 1),
        -1234567890123456789L,   // negative, far beyond 2^53
        1234567890123456789L,
        0L,
        1L,
        -1L);
  }

  @ParameterizedTest
  @MethodSource("longValues")
  void longFieldSurvivesRoundTripExactly(long value, @TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields("v", value));
    assertLongField(loaded, "v", value);
  }

  @Test
  void manyLongFieldsInOneMapAllSurvive(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "max", Long.MAX_VALUE,
        "min", Long.MIN_VALUE,
        "above53", TWO_POW_53 + 1,
        "below53", TWO_POW_53 - 1,
        "negativeBig", -1234567890123456789L,
        "zero", 0L));
    assertLongField(loaded, "max", Long.MAX_VALUE);
    assertLongField(loaded, "min", Long.MIN_VALUE);
    assertLongField(loaded, "above53", TWO_POW_53 + 1);
    assertLongField(loaded, "below53", TWO_POW_53 - 1);
    assertLongField(loaded, "negativeBig", -1234567890123456789L);
    assertLongField(loaded, "zero", 0L);
  }

  static Stream<Integer> intValues() {
    return Stream.of(Integer.MAX_VALUE, Integer.MIN_VALUE, 0, 1, -1, 7, -2147483647);
  }

  @ParameterizedTest
  @MethodSource("intValues")
  void integerFieldReadsBackAsLongWithExactValue(int value, @TempDir Path dir) throws Exception {
    // Template capture may hand over Integer; state.json has no width, so the value comes
    // back as Long. The value must be exact even at the int boundaries.
    Map<String, Object> loaded = roundTripFields(dir, fields("v", value));
    assertLongField(loaded, "v", value);
  }

  @Test
  void smallerIntegralTypesReadBackAsLong(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "short", (short) -12345,
        "byte", (byte) 127));
    assertLongField(loaded, "short", -12345L);
    assertLongField(loaded, "byte", 127L);
  }

  // ---------------------------------------------------------------- double values

  static Stream<Double> doubleValues() {
    return Stream.of(
        2.5,
        -2.5,
        0.0,
        -0.0,
        2.0,                 // integral double: must stay Double, not become Long 2
        -2.0,
        1e300,
        -1e300,
        1e-300,
        -1e-300,
        0.1,                 // not exactly representable; the nearest Double must survive
        123456789.123456789,
        Double.MAX_VALUE,
        Double.MIN_VALUE);   // smallest denormal, written in exponent form
  }

  @ParameterizedTest
  @MethodSource("doubleValues")
  void doubleFieldSurvivesRoundTripExactly(double value, @TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields("v", value));
    assertDoubleField(loaded, "v", value);
  }

  @Test
  void negativeZeroKeepsItsSign(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields("neg", -0.0, "pos", 0.0));
    assertDoubleField(loaded, "neg", -0.0);
    assertDoubleField(loaded, "pos", 0.0);
    // The sign is observable downstream (e.g. 1.0 / v), so pin it down directly too.
    assertEquals(Double.NEGATIVE_INFINITY, 1.0 / (Double) loaded.get("neg"));
    assertEquals(Double.POSITIVE_INFINITY, 1.0 / (Double) loaded.get("pos"));
  }

  @Test
  void integralDoubleStaysDoubleAndIntegralLongStaysLong(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "asDouble", 2.0,
        "asLong", 2L,
        "bigAsDouble", 1.0e21));
    assertDoubleField(loaded, "asDouble", 2.0);
    assertLongField(loaded, "asLong", 2L);
    assertDoubleField(loaded, "bigAsDouble", 1.0e21);
  }

  // ---------------------------------------------------------------- other scalars

  @Test
  void booleanFieldsSurviveRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields("yes", true, "no", false));
    assertEquals(Boolean.TRUE, loaded.get("yes"));
    assertEquals(Boolean.FALSE, loaded.get("no"));
  }

  @Test
  void stringFieldsSurviveRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "empty", "",
        "plain", "village",
        "unicode", "caf\u00e9 \u6751\u5e84 \uD83C\uDF0D", // accented, CJK, emoji (surrogate pair)
        "quotes", "say \"hi\" and 'bye'",
        "newlines", "first\nsecond\r\nthird",
        "tabAndBackslash", "a\tb\\c",
        "controlChars", "\u0001\u001f",
        "htmlChars", "<a> & 'x' = y",   // Gson HTML-escapes these on write
        "looksNumeric", "9007199254740993",
        "looksBoolean", "true",
        "long", "x".repeat(10_000)));
    assertEquals("", loaded.get("empty"));
    assertEquals("village", loaded.get("plain"));
    assertEquals("caf\u00e9 \u6751\u5e84 \uD83C\uDF0D", loaded.get("unicode"));
    assertEquals("say \"hi\" and 'bye'", loaded.get("quotes"));
    assertEquals("first\nsecond\r\nthird", loaded.get("newlines"));
    assertEquals("a\tb\\c", loaded.get("tabAndBackslash"));
    assertEquals("\u0001\u001f", loaded.get("controlChars"));
    assertEquals("<a> & 'x' = y", loaded.get("htmlChars"));
    // A string that looks like a number/boolean must not be re-typed on the way back.
    assertInstanceOf(String.class, loaded.get("looksNumeric"));
    assertEquals("9007199254740993", loaded.get("looksNumeric"));
    assertInstanceOf(String.class, loaded.get("looksBoolean"));
    assertEquals("true", loaded.get("looksBoolean"));
    assertEquals("x".repeat(10_000), loaded.get("long"));
  }

  // ---------------------------------------------------------------- nesting

  @Test
  void nestedMapsThreeDeepSurviveRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "level1", fields(
            "level2", fields(
                "level3", fields(
                    "big", TWO_POW_53 + 1,
                    "ratio", 2.5,
                    "label", "deep",
                    "flag", true)))));
    assertEquals(
        Map.of("level2", Map.of("level3", Map.of(
            "big", TWO_POW_53 + 1, "ratio", 2.5, "label", "deep", "flag", true))),
        loaded.get("level1"));
  }

  @Test
  void nestedListsSurviveRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "grid", List.of(
            List.of(TWO_POW_53 + 1, 1),
            List.of(2, List.of(3, Long.MIN_VALUE)),
            List.of())));
    assertEquals(
        List.of(
            List.of(TWO_POW_53 + 1, 1L),
            List.of(2L, List.of(3L, Long.MIN_VALUE)),
            List.of()),
        loaded.get("grid"));
  }

  @Test
  void listOfMapsSurvivesRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "places", List.of(
            fields("x", TWO_POW_53 + 1, "name", "village", "ok", true),
            fields("x", -(TWO_POW_53 + 1), "name", "", "ok", false))));
    assertEquals(
        List.of(
            Map.of("x", TWO_POW_53 + 1, "name", "village", "ok", true),
            Map.of("x", -(TWO_POW_53 + 1), "name", "", "ok", false)),
        loaded.get("places"));
  }

  @Test
  void mapWithListOfLongsSurvivesRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "coords", List.of(Long.MAX_VALUE, Long.MIN_VALUE, 0L, TWO_POW_53 + 1)));
    assertEquals(
        List.of(Long.MAX_VALUE, Long.MIN_VALUE, 0L, TWO_POW_53 + 1),
        loaded.get("coords"));
  }

  @Test
  void mixedTypeListSurvivesRoundTrip(@TempDir Path dir) throws Exception {
    // Arrays.asList because List.of rejects the null element.
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "mixed", Arrays.asList(
            1, "two", true, false, 2.5, -0.0, null,
            List.of(TWO_POW_53 + 1), fields("k", Long.MAX_VALUE))));
    assertEquals(
        Arrays.asList(
            1L, "two", true, false, 2.5, -0.0, null,
            List.of(TWO_POW_53 + 1), Map.of("k", Long.MAX_VALUE)),
        loaded.get("mixed"));
  }

  @Test
  void emptyMapAndListFieldsSurviveRoundTrip(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "emptyMap", Map.of(),
        "emptyList", List.of(),
        "nestedEmpty", fields("innerMap", Map.of(), "innerList", List.of())));
    assertEquals(Map.of(), loaded.get("emptyMap"));
    assertEquals(List.of(), loaded.get("emptyList"));
    assertEquals(Map.of("innerMap", Map.of(), "innerList", List.of()), loaded.get("nestedEmpty"));
  }

  @Test
  void emptyFieldsMapRoundTripsAsEmpty(@TempDir Path dir) throws Exception {
    assertEquals(Map.of(), roundTripFields(dir, Map.of()));
  }

  @Test
  void nullFieldsMapInConstructorRoundTripsAsEmpty(@TempDir Path dir) throws Exception {
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(42L, List.of(new SpawnPoint(1, 64, 2)), null), "boom"));
    Map<String, Object> loaded =
        roundTrip(dir, state).getFailedSeeds().getFirst().seedEntry().fields();
    assertNotNull(loaded);
    assertEquals(Map.of(), loaded);
  }

  @Test
  void nullValueInNestedMapAndListSurvivesRoundTrip(@TempDir Path dir) throws Exception {
    // Desired behaviour: present-but-null survives, as it does when read from a
    // hand-written file (see oldFileNullInsideNestedStructuresIsPreserved). Currently
    // FAILS: the nested map's null-valued key is dropped on save, because Gson's
    // JsonWriter.nullValue() omits a named member unless serializeNulls is enabled,
    // which the GenerationState GsonBuilder does not do. Nulls inside lists are
    // written (no member name to omit) and do survive.
    Map<String, Object> loaded = roundTripFields(dir, fields(
        "nested", fields("present", null, "other", 1),
        "list", Arrays.asList(null, 2)));
    Map<?, ?> nested = assertInstanceOf(Map.class, loaded.get("nested"));
    assertTrue(nested.containsKey("present"), "null-valued key must not be dropped");
    assertNull(nested.get("present"));
    assertEquals(1L, nested.get("other"));
    assertEquals(Arrays.asList(null, 2L), loaded.get("list"));
  }

  @Test
  void nullValueAtTopLevelOfFieldsSurvivesRoundTrip(@TempDir Path dir) throws Exception {
    // Desired behaviour: the adapter explicitly writes and reads JSON null, so a captured
    // field whose value is null should come back present-but-null, like the nested case
    // above, rather than failing before the state file is even written. Currently FAILS
    // earlier still: SeedEntry's canonical constructor does Map.copyOf(fields), which
    // rejects null values with NullPointerException, so such an entry cannot even be
    // constructed. (Fixing that alone would then hit the serializeNulls dropping
    // described in the nested test.)
    Map<String, Object> loaded = roundTripFields(dir, fields("present", null, "other", 1));
    assertTrue(loaded.containsKey("present"), "null-valued key must not be dropped");
    assertNull(loaded.get("present"));
    assertLongField(loaded, "other", 1L);
  }

  // ---------------------------------------------------------------- whole entries

  static Stream<Long> seedValues() {
    return Stream.of(Long.MAX_VALUE, Long.MIN_VALUE, TWO_POW_53 + 1, -1234567890123456789L, 0L);
  }

  @ParameterizedTest
  @MethodSource("seedValues")
  void seedValueItselfSurvivesRoundTripExactly(long seed, @TempDir Path dir) throws Exception {
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(seed, List.of(new SpawnPoint(1, 64, 2)), fields("big", TWO_POW_53 + 1)),
        "boom"));
    SeedEntry loaded = roundTrip(dir, state).getFailedSeeds().getFirst().seedEntry();
    assertEquals(seed, loaded.seed());
    assertLongField(loaded.fields(), "big", TWO_POW_53 + 1);
  }

  @Test
  void spawnPointsArePreserved(@TempDir Path dir) throws Exception {
    List<SpawnPoint> spawns = List.of(
        new SpawnPoint(0, 64, 0),
        new SpawnPoint(-12345, -64, 67890),
        new SpawnPoint(Integer.MAX_VALUE, Integer.MIN_VALUE, -1));
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(42L, spawns, fields("big", TWO_POW_53 + 1)), "boom"));
    SeedEntry loaded = roundTrip(dir, state).getFailedSeeds().getFirst().seedEntry();
    assertEquals(spawns, loaded.spawnPoints());
  }

  @Test
  void emptySpawnPointListIsPreserved(@TempDir Path dir) throws Exception {
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(new SeedEntry(42L, List.of(), Map.of()), "boom"));
    SeedEntry loaded = roundTrip(dir, state).getFailedSeeds().getFirst().seedEntry();
    assertEquals(List.of(), loaded.spawnPoints());
  }

  @Test
  void multipleFailedSeedsKeepOrderSeedsFieldsAndReasons(@TempDir Path dir) throws Exception {
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(Long.MAX_VALUE, List.of(new SpawnPoint(1, 2, 3)),
            fields("big", TWO_POW_53 + 1)),
        "first failure"));
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(-42L, List.of(), Map.of()), "second: \"quoted\"\nreason"));
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(0L, List.of(new SpawnPoint(-1, -2, -3)),
            fields("ratio", -0.0, "places", List.of(fields("x", Long.MIN_VALUE)))),
        null));

    List<FailedSeedEntry> loaded = roundTrip(dir, state).getFailedSeeds();
    assertEquals(3, loaded.size());

    assertEquals(Long.MAX_VALUE, loaded.get(0).seedEntry().seed());
    assertEquals(List.of(new SpawnPoint(1, 2, 3)), loaded.get(0).seedEntry().spawnPoints());
    assertLongField(loaded.get(0).seedEntry().fields(), "big", TWO_POW_53 + 1);
    assertEquals("first failure", loaded.get(0).reason());

    assertEquals(-42L, loaded.get(1).seedEntry().seed());
    assertEquals(List.of(), loaded.get(1).seedEntry().spawnPoints());
    assertEquals(Map.of(), loaded.get(1).seedEntry().fields());
    assertEquals("second: \"quoted\"\nreason", loaded.get(1).reason());

    assertEquals(0L, loaded.get(2).seedEntry().seed());
    assertDoubleField(loaded.get(2).seedEntry().fields(), "ratio", -0.0);
    assertEquals(List.of(Map.of("x", Long.MIN_VALUE)),
        loaded.get(2).seedEntry().fields().get("places"));
    assertNull(loaded.get(2).reason());
  }

  @Test
  void writtenJsonHoldsPlainExactNumbers(@TempDir Path dir) throws Exception {
    // Pin the on-disk form, not just the read-back: a rounded or exponent form on disk
    // would lose the value for any other reader even if this adapter coped with it.
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(42L, List.of(new SpawnPoint(1, 64, 2)), fields(
            "big", TWO_POW_53 + 1,
            "max", Long.MAX_VALUE,
            "integralDouble", 2.0,
            "negZero", -0.0)),
        "boom"));
    File f = dir.resolve("state.json").toFile();
    state.save(f);
    String json = Files.readString(f.toPath());

    assertTrue(json.contains("9007199254740993"), json);
    assertFalse(json.contains("9007199254740992"), "big long must not be rounded on disk: " + json);
    assertTrue(json.contains("9223372036854775807"), json);
    assertTrue(json.contains("2.0"), "integral double must keep its fraction on disk: " + json);
    assertTrue(json.contains("-0.0"), "negative zero must keep its sign on disk: " + json);
  }

  // ---------------------------------------------------------------- old state files

  @Test
  void oldFilePlainNumbersReadBackWithAdapterTypes(@TempDir Path dir) throws Exception {
    // As written before the adapter existed: plain numbers throughout.
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"big":9007199254740993,"negativeBig":-1234567890123456789,"max":9223372036854775807,
         "min":-9223372036854775808,"zero":0,"count":7,"ratio":2.5,"integral":2,
         "integralDouble":2.0,"tiny":0.000001}""");
    assertLongField(loaded, "big", TWO_POW_53 + 1);
    assertLongField(loaded, "negativeBig", -1234567890123456789L);
    assertLongField(loaded, "max", Long.MAX_VALUE);
    assertLongField(loaded, "min", Long.MIN_VALUE);
    assertLongField(loaded, "zero", 0L);
    assertLongField(loaded, "count", 7L);
    assertDoubleField(loaded, "ratio", 2.5);
    assertLongField(loaded, "integral", 2L);
    assertDoubleField(loaded, "integralDouble", 2.0);
    assertDoubleField(loaded, "tiny", 0.000001);
  }

  @Test
  void oldFileExponentIntegralNumberBecomesDouble(@TempDir Path dir) throws Exception {
    // Correct-by-design, noted explicitly: an exponent form is not a plain integer, so
    // Long.parseLong rejects it and the value reads back as Double 1000.0 -- the same type
    // Gson's default handling would have produced for such a file. Only plain-integer
    // forms (what the adapter itself writes for integral values) come back as Long.
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"exp":1e3,"expUpper":1E3,"expNegative":-2e2,"nested":{"exp":5e0},"list":[1e3,1000]}""");
    assertDoubleField(loaded, "exp", 1000.0);
    assertDoubleField(loaded, "expUpper", 1000.0);
    assertDoubleField(loaded, "expNegative", -200.0);
    assertDoubleField((Map<String, Object>) castMap(loaded.get("nested")), "exp", 5.0);
    assertEquals(List.of(1000.0, 1000L), loaded.get("list"));
  }

  @Test
  void oldFileExponentFractionalNumbersBecomeDouble(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"small":1.5e-3,"large":2.5E2,"huge":1e300,"tiny":1e-300}""");
    assertDoubleField(loaded, "small", 0.0015);
    assertDoubleField(loaded, "large", 250.0);
    assertDoubleField(loaded, "huge", 1e300);
    assertDoubleField(loaded, "tiny", 1e-300);
  }

  @Test
  void oldFileSignedZeroForms(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"negZeroDouble":-0.0,"posZeroDouble":0.0,"negZeroLong":-0,"posZeroLong":0}""");
    assertDoubleField(loaded, "negZeroDouble", -0.0);
    assertDoubleField(loaded, "posZeroDouble", 0.0);
    // Integral -0 has no sign to preserve: it is Long 0.
    assertLongField(loaded, "negZeroLong", 0L);
    assertLongField(loaded, "posZeroLong", 0L);
  }

  @Test
  void oldFileNestedStructuresReadBackExactly(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"nested":{"deep":{"big":9007199254740993,"ratio":2.5}},
         "places":[{"x":-9223372036854775808,"ok":true},{"x":0,"ok":false}],
         "coords":[9223372036854775807,0,-1],
         "emptyMap":{},"emptyList":[],"label":"village","flag":false}""");
    assertEquals(Map.of("deep", Map.of("big", TWO_POW_53 + 1, "ratio", 2.5)),
        loaded.get("nested"));
    assertEquals(
        List.of(Map.of("x", Long.MIN_VALUE, "ok", true), Map.of("x", 0L, "ok", false)),
        loaded.get("places"));
    assertEquals(List.of(Long.MAX_VALUE, 0L, -1L), loaded.get("coords"));
    assertEquals(Map.of(), loaded.get("emptyMap"));
    assertEquals(List.of(), loaded.get("emptyList"));
    assertEquals("village", loaded.get("label"));
    assertEquals(Boolean.FALSE, loaded.get("flag"));
  }

  @Test
  void oldFileNullInsideNestedStructuresIsPreserved(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"nested":{"present":null,"other":1},"list":[null,2]}""");
    Map<?, ?> nested = assertInstanceOf(Map.class, loaded.get("nested"));
    assertTrue(nested.containsKey("present"));
    assertNull(nested.get("present"));
    assertEquals(Arrays.asList(null, 2L), loaded.get("list"));
  }

  @Test
  void oldFileNullValueAtTopLevelOfFieldsIsPreserved(@TempDir Path dir) throws Exception {
    // Desired behaviour, matching the round-trip case above: a null field value in an
    // existing state file should load as present-but-null, not fail the whole load
    // (which would strand every other failed seed in the file too). Currently FAILS:
    // Gson invokes SeedEntry's canonical constructor with the adapter's map, and its
    // Map.copyOf(fields) throws NullPointerException on the null value, surfacing as a
    // RuntimeException from GenerationState.load.
    Map<String, Object> loaded = loadFieldsJson(dir, """
        {"present":null,"other":1}""");
    assertTrue(loaded.containsKey("present"), "null-valued key must not be dropped");
    assertNull(loaded.get("present"));
    assertLongField(loaded, "other", 1L);
  }

  @Test
  void oldFileMissingFieldsKeyLoadsAsEmptyFields(@TempDir Path dir) throws Exception {
    GenerationState s = loadJson(dir, """
        {"failedSeeds":[{"seedEntry":{"seed":42,"spawnPoints":[{"x":1,"y":64,"z":2}]},
        "reason":"boom"}]}""");
    SeedEntry entry = s.getFailedSeeds().getFirst().seedEntry();
    assertEquals(42L, entry.seed());
    assertEquals(List.of(new SpawnPoint(1, 64, 2)), entry.spawnPoints());
    assertNotNull(entry.fields());
    assertEquals(Map.of(), entry.fields());
  }

  @Test
  void oldFileNullFieldsLoadsAsEmptyFields(@TempDir Path dir) throws Exception {
    Map<String, Object> loaded = loadFieldsJson(dir, "null");
    assertEquals(Map.of(), loaded);
  }

  @Test
  void oldFileEmptyFieldsObjectLoadsAsEmptyFields(@TempDir Path dir) throws Exception {
    assertEquals(Map.of(), loadFieldsJson(dir, "{}"));
  }

  @Test
  void preTemplateEraStateFileLoads(@TempDir Path dir) throws Exception {
    // A whole state file from before templates (and before waitingForSeeds /
    // pendingManhuntYml): seed entries carry only seed and spawnPoints.
    GenerationState s = loadJson(dir, """
        {"currentIndex":3,"totalSeeds":10,"successCount":2,"failureCount":1,
         "startTime":1766000000000,
         "failedSeeds":[
           {"seedEntry":{"seed":9007199254740993,"spawnPoints":[{"x":-5,"y":70,"z":12},
             {"x":100,"y":64,"z":-200}]},"reason":"verification failed"},
           {"seedEntry":{"seed":-9223372036854775808,"spawnPoints":[]},"reason":"timeout"}],
         "currentStep":"IDLE"}""");

    assertEquals(3, s.getCurrentIndex());
    assertEquals(10, s.getTotalSeeds());
    assertEquals(1766000000000L, s.getStartTime());
    assertFalse(s.isWaitingForSeeds());
    assertEquals(2, s.getFailedSeeds().size());

    SeedEntry first = s.getFailedSeeds().get(0).seedEntry();
    assertEquals(TWO_POW_53 + 1, first.seed());
    assertEquals(List.of(new SpawnPoint(-5, 70, 12), new SpawnPoint(100, 64, -200)),
        first.spawnPoints());
    assertNotNull(first.fields());
    assertEquals(Map.of(), first.fields());
    assertEquals("verification failed", s.getFailedSeeds().get(0).reason());

    SeedEntry second = s.getFailedSeeds().get(1).seedEntry();
    assertEquals(Long.MIN_VALUE, second.seed());
    assertEquals(List.of(), second.spawnPoints());
    assertEquals(Map.of(), second.fields());
  }

  @Test
  void oldFileMissingOrNullSpawnPointsLoadAsEmpty(@TempDir Path dir) throws Exception {
    GenerationState missing = loadJson(dir, """
        {"failedSeeds":[{"seedEntry":{"seed":42,"fields":{"big":9007199254740993}},
        "reason":"boom"}]}""");
    assertEquals(List.of(), missing.getFailedSeeds().getFirst().seedEntry().spawnPoints());
    assertLongField(missing.getFailedSeeds().getFirst().seedEntry().fields(), "big",
        TWO_POW_53 + 1);

    GenerationState explicitNull = loadJson(dir, """
        {"failedSeeds":[{"seedEntry":{"seed":42,"spawnPoints":null,"fields":{}},
        "reason":"boom"}]}""");
    assertEquals(List.of(), explicitNull.getFailedSeeds().getFirst().seedEntry().spawnPoints());
  }

  @Test
  void stateFileWithNoFailedSeedsKeyLoadsWithEmptyList(@TempDir Path dir) throws Exception {
    GenerationState s = loadJson(dir, "{}");
    assertNotNull(s.getFailedSeeds());
    assertEquals(List.of(), s.getFailedSeeds());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value) {
    return (Map<String, Object>) value;
  }
}
