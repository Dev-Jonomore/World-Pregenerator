package mc.jonomore.worldPregenerator.generation;

import mc.jonomore.worldPregenerator.template.InputTemplate;
import mc.jonomore.worldPregenerator.template.PlaceholderDefinition;
import mc.jonomore.worldPregenerator.template.TemplateException;
import mc.jonomore.worldPregenerator.template.TemplateSet;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Parses lines of the seeds file through the input template ({@code seeds_template.yml}) and
 * binds the captures onto a {@link SeedEntry}: the placeholder bound to {@code seed}, the
 * placeholder bound to {@code spawn-points} (a list of {@code x}/{@code y}/{@code z} captures),
 * and every other captured field, kept by shared-field identity for the output template.
 *
 * <p>The shipped default template reproduces the original format:
 * {@code seed/x1,y1,z1/x2,y2,z2/...}, e.g. {@code 12345/100,64,200/-50,70,30/0,80,-120}, with at
 * least one spawn point required and whitespace around numbers ignored.
 */
public final class SeedParser {

  private static volatile InputTemplate defaultTemplate;

  private SeedParser() {}

  /** Parses with the bundled default input template. */
  public static SeedEntry parse(String line) {
    InputTemplate template = defaultTemplate;
    if (template == null) {
      template = TemplateSet.loadDefault().input();
      defaultTemplate = template;
    }
    return parse(line, template);
  }

  /**
   * @param line a line from the seeds file; surrounding whitespace is ignored
   * @throws IllegalArgumentException if the line doesn't match the template or a bound value
   *     isn't usable as a seed / spawn point
   */
  public static SeedEntry parse(String line, InputTemplate template) {
    InputTemplate.Captures captures = template.parse(line);

    long seed = 0;
    boolean seedFound = false;
    List<SpawnPoint> spawnPoints = null;
    for (PlaceholderDefinition definition : template.placeholders().values()) {
      Object value = captures.byName().get(definition.name());
      switch (definition.boundName()) {
        case "seed" -> {
          seed = requireIntegral(value, definition, line);
          seedFound = true;
        }
        case "spawn-points" -> spawnPoints = toSpawnPoints(value, definition, line);
        default -> {
          // Extra captured field: kept in fields() for the output template
        }
      }
    }
    if (!seedFound) {
      throw new TemplateException("Seeds template captured no seed in line: " + line.trim());
    }
    if (spawnPoints == null || spawnPoints.isEmpty()) {
      throw new TemplateException("Seeds line has no spawn points: " + line.trim());
    }
    return new SeedEntry(seed, spawnPoints, captures.byIdentity());
  }

  private static long requireIntegral(Object value, PlaceholderDefinition definition, String line) {
    if (value instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue())) {
      return number.longValue();
    }
    throw new TemplateException(
        "<" + definition.name() + "> must capture an integer seed, got \"" + value
            + "\" in line: " + line.trim());
  }

  private static List<SpawnPoint> toSpawnPoints(
      Object value, PlaceholderDefinition definition, String line) {
    if (!(value instanceof List<?> items)) {
      throw new TemplateException(
          "<" + definition.name() + "...> must capture a list of spawn points in line: " + line.trim());
    }
    List<SpawnPoint> spawnPoints = new ArrayList<>();
    for (Object item : items) {
      if (!(item instanceof Map<?, ?> map)) {
        throw new TemplateException(
            "Spawn point capture must be an x/y/z group, got \"" + item + "\" in line: " + line.trim());
      }
      spawnPoints.add(new SpawnPoint(
          coordinate(map, definition, "x", line),
          coordinate(map, definition, "y", line),
          coordinate(map, definition, "z", line)));
    }
    return spawnPoints;
  }

  private static int coordinate(
      Map<?, ?> captures, PlaceholderDefinition spawnDefinition, String axis, String line) {
    // The nested placeholder bound to the axis, by bind or by name
    for (PlaceholderDefinition nested : spawnDefinition.placeholders().values()) {
      if (nested.boundName().equals(axis)) {
        Object value = captures.get(nested.name());
        if (value instanceof Number number
            && number.doubleValue() == Math.rint(number.doubleValue())) {
          return number.intValue();
        }
        throw new TemplateException(
            "Spawn point <" + nested.name() + "> must capture an integer " + axis
                + ", got \"" + value + "\" in line: " + line.trim());
      }
    }
    throw new TemplateException(
        "Seeds template spawn placeholder <" + spawnDefinition.name()
            + "> does not bind a " + axis + " coordinate");
  }
}
