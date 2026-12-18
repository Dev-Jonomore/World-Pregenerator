package mc.jonomore.worldPregenerator.template;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The pair of templates deployed in the plugin data folder: {@code seeds_template.yml} (input)
 * and {@code manhunt_template.yml} (output), loaded and compiled together so {@code @}
 * references between them resolve to shared fields.
 */
public final class TemplateSet {

  public static final String SEEDS_TEMPLATE_FILE = "seeds_template.yml";
  public static final String MANHUNT_TEMPLATE_FILE = "manhunt_template.yml";

  private static final Set<String> DEFINITION_KEYS = Set.of(
      "type", "min", "max", "values", "pattern", "syntax", "placeholders",
      "repeat", "optional", "bind", "source");

  private final InputTemplate input;
  private final OutputTemplate output;

  private TemplateSet(InputTemplate input, OutputTemplate output) {
    this.input = input;
    this.output = output;
  }

  public InputTemplate input() {
    return input;
  }

  public OutputTemplate output() {
    return output;
  }

  /** Loads both templates from the plugin data folder. */
  public static TemplateSet load(Path dataFolder) {
    ReferenceResolver resolver = new ReferenceResolver(dataFolder);
    String seedsText = readTemplate(dataFolder.resolve(SEEDS_TEMPLATE_FILE));
    String manhuntText = readTemplate(dataFolder.resolve(MANHUNT_TEMPLATE_FILE));
    return compile(seedsText, manhuntText, resolver);
  }

  /** The bundled default templates, for parsing/rendering exactly as the plugin ships. */
  public static TemplateSet loadDefault() {
    return compile(
        readResource(SEEDS_TEMPLATE_FILE),
        readResource(MANHUNT_TEMPLATE_FILE),
        new ReferenceResolver(Path.of(".")));
  }

  private static TemplateSet compile(String seedsText, String manhuntText, ReferenceResolver resolver) {
    // Templates edited on Windows arrive with CRLF; normalize so rendered output is clean LF
    seedsText = seedsText.replace("\r\n", "\n").replace('\r', '\n');
    manhuntText = manhuntText.replace("\r\n", "\n").replace('\r', '\n');
    Object seedsDoc = ReferenceResolver.parseYaml(seedsText, SEEDS_TEMPLATE_FILE);
    InputTemplate input = parseInput(seedsDoc, resolver);

    String templateText = ReferenceResolver.templateSection(manhuntText);
    String definitionsText = ReferenceResolver.definitionsSection(manhuntText);
    if (templateText == null || definitionsText == null) {
      throw new TemplateException(
          MANHUNT_TEMPLATE_FILE + " must contain a line with only --- separating the output"
              + " template from the placeholder definitions");
    }
    Object definitionsDoc = ReferenceResolver.parseYaml(definitionsText, MANHUNT_TEMPLATE_FILE);
    OutputTemplate output = parseOutput(templateText, definitionsDoc, resolver);
    return new TemplateSet(input, output);
  }

  private static InputTemplate parseInput(Object doc, ReferenceResolver resolver) {
    Map<?, ?> map = requireMap(doc, SEEDS_TEMPLATE_FILE);
    for (Object key : map.keySet()) {
      if (!key.equals("syntax") && !key.equals("placeholders")) {
        throw new TemplateException(SEEDS_TEMPLATE_FILE + ": unknown key \"" + key + "\" (expected syntax, placeholders)");
      }
    }
    Object syntaxRaw = resolver.resolveValue(map.get("syntax"));
    if (!(syntaxRaw instanceof String syntaxText)) {
      throw new TemplateException(SEEDS_TEMPLATE_FILE + " must define a syntax string, e.g. syntax: \"<seed>/<spawn...>\"");
    }
    Syntax syntax = Syntax.parse(syntaxText, SEEDS_TEMPLATE_FILE + " syntax");
    Map<String, PlaceholderDefinition> placeholders = parsePlaceholders(
        map.get("placeholders"), resolver, SEEDS_TEMPLATE_FILE + "#placeholders", false);
    validateSyntax(syntax, placeholders, SEEDS_TEMPLATE_FILE + " syntax", false);
    validateInputBindings(syntax, placeholders);
    return new InputTemplate(syntax, placeholders);
  }

  private static OutputTemplate parseOutput(String text, Object doc, ReferenceResolver resolver) {
    Map<?, ?> map = requireMap(doc, MANHUNT_TEMPLATE_FILE + " definitions");
    for (Object key : map.keySet()) {
      if (!key.equals("placeholders")) {
        throw new TemplateException(
            MANHUNT_TEMPLATE_FILE + ": unknown key \"" + key + "\" below --- (expected placeholders)");
      }
    }
    Map<String, PlaceholderDefinition> placeholders = parsePlaceholders(
        map.get("placeholders"), resolver, MANHUNT_TEMPLATE_FILE + "#placeholders", true);
    for (String line : text.split("\n", -1)) {
      validateSyntax(Syntax.parse(line, MANHUNT_TEMPLATE_FILE), placeholders, MANHUNT_TEMPLATE_FILE, true);
    }
    return new OutputTemplate(text, placeholders);
  }

  private static void validateInputBindings(
      Syntax syntax, Map<String, PlaceholderDefinition> placeholders) {
    java.util.Set<String> used = new java.util.HashSet<>();
    for (Syntax.Element.Placeholder placeholder : syntax.placeholders()) used.add(placeholder.name());
    for (String bind : List.of("seed", "spawn-points")) {
      List<PlaceholderDefinition> bound = placeholders.values().stream()
          .filter(d -> d.boundName().equals(bind)).toList();
      if (bound.size() != 1) {
        throw new TemplateException(
            SEEDS_TEMPLATE_FILE + " must bind exactly one placeholder to " + bind
                + " (by name, or with bind: " + bind + "); found " + bound.size()
                + " among binds "
                + placeholders.values().stream().map(PlaceholderDefinition::boundName).toList());
      }
      if (!used.contains(bound.getFirst().name())) {
        throw new TemplateException(
            SEEDS_TEMPLATE_FILE + ": placeholder <" + bound.getFirst().name() + "> is bound to "
                + bind + " but never used in the syntax \"" + syntax.raw() + "\"");
      }
    }
  }

  private static void validateSyntax(
      Syntax syntax,
      Map<String, PlaceholderDefinition> definitions,
      String where,
      boolean output) {
    Set<String> seen = new java.util.HashSet<>();
    for (Syntax.Element.Placeholder placeholder : syntax.placeholders()) {
      if (!output && !seen.add(placeholder.name())) {
        throw new TemplateException(where + ": placeholder <" + placeholder.name() + "> used more than once in \"" + syntax.raw() + "\"");
      }
      if (placeholder.name().equals("value") && !definitions.containsKey("value")) {
        if (!output) throw new TemplateException(where + ": <value> is only available in output templates");
        continue;
      }
      PlaceholderDefinition definition = definitions.get(placeholder.name());
      if (definition == null) {
        throw new TemplateException(where + ": no definition for placeholder <" + placeholder.name() + ">");
      }
      if (placeholder.variadic() && definition.repeat() == null) {
        throw new TemplateException(
            where + ": <" + placeholder.name() + "...> is variadic but its definition has no repeat");
      }
      if (!placeholder.variadic() && definition.repeat() != null) {
        throw new TemplateException(
            where + ": <" + placeholder.name() + "> has a repeat definition; write <" + placeholder.name() + "...>");
      }
    }
  }

  private static Map<String, PlaceholderDefinition> parsePlaceholders(
      Object raw, ReferenceResolver resolver, String parentIdentity, boolean output) {
    Map<String, PlaceholderDefinition> result = new LinkedHashMap<>();
    if (raw == null) return result;
    Map<?, ?> map = requireMap(raw, parentIdentity);
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      String name = String.valueOf(entry.getKey());
      Object definitionRaw = entry.getValue();
      PlaceholderDefinition definition;
      if (definitionRaw instanceof String s && ReferenceResolver.isReference(s)) {
        // A whole-value @ reference declares this placeholder to be the same shared field as
        // the referenced definition; identity follows the reference to its canonical target.
        ReferenceResolver.Resolved resolved = resolver.resolveReference(s, List.of());
        Map<?, ?> target = requireMap(resolved.value(), s);
        definition = parseDefinition(name, resolved.canonical(), target, resolver, output);
      } else {
        Map<?, ?> definitionMap = requireMap(definitionRaw, parentIdentity + "." + name);
        definition = parseDefinition(name, parentIdentity + "." + name, definitionMap, resolver, output);
      }
      result.put(name, definition);
    }
    return result;
  }

  private static PlaceholderDefinition parseDefinition(
      String name, String identity, Map<?, ?> map, ReferenceResolver resolver, boolean output) {
    for (Object key : map.keySet()) {
      if (!DEFINITION_KEYS.contains(String.valueOf(key))) {
        throw new TemplateException(
            "Placeholder <" + name + "> (" + identity + "): unknown key \"" + key
                + "\" (expected one of " + DEFINITION_KEYS + ")");
      }
    }
    String where = "Placeholder <" + name + "> (" + identity + ")";

    Object syntaxRaw = resolver.resolveValue(map.get("syntax"));
    Syntax syntax = null;
    if (syntaxRaw != null) {
      if (!(syntaxRaw instanceof String syntaxText)) {
        throw new TemplateException(where + ": syntax must be a string");
      }
      syntax = Syntax.parse(syntaxText, where);
    }

    Object typeRaw = resolver.resolveValue(map.get("type"));
    PlaceholderDefinition.Type type;
    if (syntax != null) {
      if (typeRaw != null && !"composite".equalsIgnoreCase(String.valueOf(typeRaw))) {
        throw new TemplateException(where + ": type must be omitted when syntax is given");
      }
      type = PlaceholderDefinition.Type.COMPOSITE;
    } else if (typeRaw == null) {
      type = PlaceholderDefinition.Type.STRING;
    } else {
      try {
        type = PlaceholderDefinition.Type.valueOf(String.valueOf(typeRaw).trim().toUpperCase());
      } catch (IllegalArgumentException e) {
        throw new TemplateException(
            where + ": type must be one of long, int, double, boolean, string, enum; got \"" + typeRaw + "\"");
      }
      if (type == PlaceholderDefinition.Type.COMPOSITE) {
        throw new TemplateException(where + ": composite placeholders need a syntax");
      }
    }

    Double min = numberOrNull(resolver.resolveValue(map.get("min")), where + " min");
    Double max = numberOrNull(resolver.resolveValue(map.get("max")), where + " max");
    if (min != null && max != null && min > max) {
      throw new TemplateException(where + ": min " + min + " is greater than max " + max);
    }

    List<String> values = List.of();
    Object valuesRaw = resolver.resolveValue(map.get("values"));
    if (valuesRaw != null) {
      if (!(valuesRaw instanceof List<?> list)) {
        throw new TemplateException(where + ": values must be a list");
      }
      values = list.stream().map(String::valueOf).toList();
    }
    if (type == PlaceholderDefinition.Type.ENUM && values.isEmpty()) {
      throw new TemplateException(where + ": enum placeholders need values");
    }

    java.util.regex.Pattern pattern = null;
    Object patternRaw = resolver.resolveValue(map.get("pattern"));
    if (patternRaw != null) {
      try {
        pattern = java.util.regex.Pattern.compile(String.valueOf(patternRaw));
      } catch (java.util.regex.PatternSyntaxException e) {
        throw new TemplateException(where + ": invalid pattern: " + e.getMessage(), e);
      }
    }

    Map<String, PlaceholderDefinition> nested = parsePlaceholders(
        map.get("placeholders"), resolver, identity + ".placeholders", output);
    if (syntax != null) validateSyntax(syntax, nested, where + " syntax", output);

    PlaceholderDefinition.Repeat repeat = null;
    Object repeatRaw = map.get("repeat");
    if (repeatRaw != null) {
      Map<?, ?> repeatMap = requireMap(resolver.resolveValue(repeatRaw), where + " repeat");
      for (Object key : repeatMap.keySet()) {
        if (!key.equals("separator") && !key.equals("min") && !key.equals("max")) {
          throw new TemplateException(
              where + ": unknown repeat key \"" + key + "\" (expected separator, min, max)");
        }
      }
      Object separatorRaw = resolver.resolveValue(repeatMap.get("separator"));
      String separator = separatorRaw == null ? (output ? "\n" : "") : String.valueOf(separatorRaw);
      int repeatMin = intOrDefault(resolver.resolveValue(repeatMap.get("min")), 0, where + " repeat.min");
      Object repeatMaxRaw = resolver.resolveValue(repeatMap.get("max"));
      Integer repeatMax = repeatMaxRaw == null ? null : intOrDefault(repeatMaxRaw, 0, where + " repeat.max");
      if (repeatMin < 0 || (repeatMax != null && repeatMax < repeatMin)) {
        throw new TemplateException(where + ": repeat min/max are inconsistent (" + repeatMin + "/" + repeatMax + ")");
      }
      repeat = new PlaceholderDefinition.Repeat(separator, repeatMin, repeatMax);
    }

    boolean optional = Boolean.TRUE.equals(resolver.resolveValue(map.get("optional")));
    Object bindRaw = resolver.resolveValue(map.get("bind"));
    String bind = bindRaw == null ? null : String.valueOf(bindRaw);

    String sourcePath = null;
    Object sourceConstant = null;
    boolean hasSourceConstant = false;
    Object sourceRaw = map.get("source");
    if (sourceRaw instanceof String s && ReferenceResolver.isReference(s)) {
      sourceConstant = resolver.resolveReference(s, List.of()).value();
      hasSourceConstant = true;
    } else if (sourceRaw instanceof String s && s.startsWith("@@")) {
      // @@ is a literal @: the whole source is a constant string, not a runtime path
      sourceConstant = s.substring(1);
      hasSourceConstant = true;
    } else if (sourceRaw != null) {
      Object resolved = resolver.resolveValue(sourceRaw);
      if (resolved instanceof String s) {
        sourcePath = s;
      } else {
        sourceConstant = resolved;
        hasSourceConstant = true;
      }
    }

    return new PlaceholderDefinition(
        name, identity, type, min, max, values, pattern, syntax, nested, repeat,
        optional, bind, sourcePath, sourceConstant, hasSourceConstant);
  }

  private static Map<?, ?> requireMap(Object raw, String where) {
    if (raw instanceof Map<?, ?> map) return map;
    throw new TemplateException(where + " must be a YAML mapping, got "
        + (raw == null ? "nothing" : raw.getClass().getSimpleName() + " \"" + raw + "\""));
  }

  private static Double numberOrNull(Object raw, String where) {
    if (raw == null) return null;
    if (raw instanceof Number number) return number.doubleValue();
    throw new TemplateException(where + " must be a number, got \"" + raw + "\"");
  }

  private static int intOrDefault(Object raw, int fallback, String where) {
    if (raw == null) return fallback;
    if (raw instanceof Number number) return number.intValue();
    throw new TemplateException(where + " must be a number, got \"" + raw + "\"");
  }

  private static String readTemplate(Path path) {
    try {
      return Files.readString(path, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new TemplateException("Could not read template " + path.getFileName() + ": " + e.getMessage(), e);
    }
  }

  private static String readResource(String name) {
    try (InputStream in = TemplateSet.class.getResourceAsStream("/" + name)) {
      if (in == null) throw new TemplateException("Bundled template resource missing: " + name);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new TemplateException("Could not read bundled template " + name, e);
    }
  }
}
