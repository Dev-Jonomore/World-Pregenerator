package mc.jonomore.worldPregenerator.generation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * State files are read back with Gson, which leaves a missing field null rather than failing. A
 * state.json from an older version can therefore load "successfully" with only some fields set,
 * so callers have to guard each one they use rather than inferring it from a sibling.
 */
class GenerationStateTest {

  private static GenerationState load(Path dir, String json) throws Exception {
    File f = dir.resolve("state.json").toFile();
    Files.writeString(f.toPath(), json);
    return GenerationState.load(f);
  }

  @Test
  void loadsAStateFileWithEveryFieldPresent(@TempDir Path dir) throws Exception {
    GenerationState s = load(dir, """
        {"currentWorldName":"world_7","currentWorldFolder":"/srv/world_7","currentStep":"CLEANUP"}""");

    assertEquals("world_7", s.getCurrentWorldName());
    assertNotNull(s.getCurrentWorldFolder());
    assertEquals("/srv/world_7", s.getCurrentWorldFolder().getPath());
  }

  @Test
  void aMissingWorldFolderLoadsAsNullRatherThanFailing(@TempDir Path dir) throws Exception {
    // No currentWorldFolder key at all, as an older format would write it
    GenerationState s = load(dir, """
        {"currentWorldName":"world_7","currentStep":"CLEANUP"}""");

    assertEquals("world_7", s.getCurrentWorldName());
    assertNull(s.getCurrentWorldFolder(), "a name without a folder has to be representable, and guarded for");
  }

  @Test
  void anExplicitlyNullWorldFolderLoadsAsNull(@TempDir Path dir) throws Exception {
    GenerationState s = load(dir, """
        {"currentWorldName":"world_7","currentWorldFolder":null,"currentStep":"CLEANUP"}""");

    assertNull(s.getCurrentWorldFolder());
  }

  @Test
  void anIdleStateHasNeitherNameNorFolder(@TempDir Path dir) throws Exception {
    GenerationState s = load(dir, """
        {"currentStep":"IDLE"}""");

    assertNull(s.getCurrentWorldName());
    assertNull(s.getCurrentWorldFolder());
  }

  @Test
  void longExtraFieldsSurviveStateRoundTripExactly(@TempDir Path dir) throws Exception {
    // 2^53 + 1: the smallest long a Double cannot represent. Gson's default Object handling
    // would read it back as 9007199254740992 on /wp retry after a restart.
    GenerationState state = new GenerationState();
    state.addFailedSeed(new FailedSeedEntry(
        new SeedEntry(42L, List.of(new SpawnPoint(1, 64, 2)), Map.of(
            "big", 9007199254740993L,
            "count", 7,
            "ratio", 2.5,
            "label", "village",
            "nested", Map.of("deep", 9007199254740993L),
            "list", List.of(9007199254740993L, 3))),
        "boom"));
    File f = dir.resolve("state.json").toFile();
    state.save(f);

    Map<String, Object> fields =
        GenerationState.load(f).getFailedSeeds().getFirst().seedEntry().fields();

    assertEquals(9007199254740993L, fields.get("big"));
    assertEquals(7L, fields.get("count"));
    assertEquals(2.5, fields.get("ratio"));
    assertEquals("village", fields.get("label"));
    assertEquals(9007199254740993L, ((Map<?, ?>) fields.get("nested")).get("deep"));
    assertEquals(List.of(9007199254740993L, 3L), fields.get("list"));
  }

  @Test
  void existingStateFileNumbersReadBackExactly(@TempDir Path dir) throws Exception {
    // A state.json as written before the fields adapter: plain numbers throughout
    GenerationState s = load(dir, """
        {"failedSeeds":[{"seedEntry":{"seed":42,"spawnPoints":[{"x":1,"y":64,"z":2}],
        "fields":{"big":9007199254740993,"ratio":2.5}},"reason":"boom"}]}""");

    Map<String, Object> fields = s.getFailedSeeds().getFirst().seedEntry().fields();
    assertEquals(9007199254740993L, fields.get("big"));
    assertEquals(2.5, fields.get("ratio"));
  }

  @Test
  void waitingForSeedsDefaultsToFalseWhenAbsent(@TempDir Path dir) throws Exception {
    // The field postdates existing state files, so its absence must not break a resume
    GenerationState s = load(dir, """
        {"currentStep":"CREATE_WORLD","currentIndex":3}""");

    assertEquals(3, s.getCurrentIndex());
    assertEquals(false, s.isWaitingForSeeds());
  }
}
