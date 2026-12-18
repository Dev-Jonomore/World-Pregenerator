package mc.jonomore.worldPregenerator.template;

import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves {@code @file.yml#key.path} references between the YAML files deployed in the plugin
 * data folder ({@code config.yml}, {@code seeds_template.yml}, {@code manhunt_template.yml}, and
 * any other file placed there).
 *
 * <p>A reference counts only when it is the entire value: {@code source: "@config.yml#generation-radius"}
 * resolves, while {@code "radius is @config.yml#generation-radius"} is a plain string. {@code @@}
 * at the start of a value is a literal {@code @}. Paths are relative to the data folder and may
 * not escape it with {@code ..}. A referenced value that is itself a reference is followed, with
 * cycle detection; missing files, missing keys and cycles are load errors naming the chain.
 *
 * <p>For {@code manhunt_template.yml}, whose top half is literal output text, key paths resolve
 * against the placeholder-definitions document below the {@code ---} separator, so
 * {@code @manhunt_template.yml#placeholders.seed} works as expected.
 */
public final class ReferenceResolver {

  private static final Pattern REFERENCE = Pattern.compile("@([^#\\s]+)#(.+)");

  private final Path root;
  private final Map<Path, Object> documents = new HashMap<>();

  public ReferenceResolver(Path dataFolder) {
    this.root = dataFolder.toAbsolutePath().normalize();
  }

  /** A resolved reference: the value found, and the canonical {@code file#key.path} it came from. */
  public record Resolved(Object value, String canonical) {}

  public static boolean isReference(String value) {
    return value != null && !value.startsWith("@@") && REFERENCE.matcher(value).matches();
  }

  /**
   * Resolves a raw YAML value: a whole-value {@code @} reference is followed to its target,
   * {@code @@...} becomes a literal {@code @...}, and anything else is returned as-is.
   */
  public Object resolveValue(Object raw) {
    return resolveValue(raw, List.of());
  }

  Object resolveValue(Object raw, List<String> chain) {
    if (raw instanceof String s) {
      if (s.startsWith("@@")) return s.substring(1);
      if (isReference(s)) return resolveReference(s, chain).value();
    }
    return raw;
  }

  /**
   * Follows a reference (and any chain of references it points at) to the final value.
   *
   * @return the value and the canonical location of the final target; for placeholder
   *     definitions that canonical location is the shared-field identity
   */
  public Resolved resolveReference(String reference, List<String> chain) {
    Matcher matcher = REFERENCE.matcher(reference);
    if (!matcher.matches()) {
      throw new TemplateException("Not a reference: \"" + reference + "\" (expected @file.yml#key.path)");
    }
    String file = matcher.group(1);
    String keyPath = matcher.group(2);
    String canonical = file + "#" + keyPath;
    if (chain.contains(canonical)) {
      throw new TemplateException(
          "Reference cycle: " + String.join(" -> ", chain) + " -> " + canonical);
    }
    Object value = lookup(file, keyPath, chain, canonical);
    List<String> nextChain = new ArrayList<>(chain);
    nextChain.add(canonical);
    if (value instanceof String s && s.startsWith("@@")) {
      return new Resolved(s.substring(1), canonical);
    }
    if (value instanceof String s && isReference(s)) {
      return resolveReference(s, nextChain);
    }
    return new Resolved(value, canonical);
  }

  private Object lookup(String file, String keyPath, List<String> chain, String canonical) {
    Path path = root.resolve(file).normalize();
    if (!path.startsWith(root)) {
      throw new TemplateException(
          "Reference " + canonical + " escapes the plugin data folder"
              + (chain.isEmpty() ? "" : " (via " + String.join(" -> ", chain) + ")"));
    }
    Object document = loadDocument(path, canonical, chain);
    Object current = document;
    for (String key : keyPath.split("\\.")) {
      if (current instanceof Map<?, ?> map && map.containsKey(key)) {
        current = map.get(key);
      } else if (current instanceof List<?> list && key.matches("\\d+")
          && Integer.parseInt(key) < list.size()) {
        current = list.get(Integer.parseInt(key));
      } else {
        throw new TemplateException(
            "Reference " + canonical + ": no key \"" + key + "\" in " + file
                + (chain.isEmpty() ? "" : " (via " + String.join(" -> ", chain) + ")"));
      }
    }
    return current;
  }

  /** Loads (and caches) the YAML document a file contributes to reference lookups. */
  public Object loadDocument(Path path) {
    return loadDocument(path, path.getFileName().toString(), List.of());
  }

  private Object loadDocument(Path path, String canonical, List<String> chain) {
    Path normalized = path.toAbsolutePath().normalize();
    if (documents.containsKey(normalized)) return documents.get(normalized);
    if (!Files.isRegularFile(normalized)) {
      throw new TemplateException(
          "Reference " + canonical + ": file not found: " + normalized.getFileName()
              + (chain.isEmpty() ? "" : " (via " + String.join(" -> ", chain) + ")"));
    }
    String text;
    try {
      text = Files.readString(normalized, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new TemplateException("Could not read " + normalized.getFileName() + ": " + e.getMessage(), e);
    }
    Object document = parseDocument(text, normalized.getFileName().toString());
    documents.put(normalized, document);
    return document;
  }

  /**
   * Parses a deployed file's YAML. A file with a {@code ---} separator line whose lower half is
   * a definitions document (the output template) resolves keys against that lower half.
   */
  public static Object parseDocument(String text, String fileName) {
    String definitions = definitionsSection(text);
    if (definitions != null) {
      Object parsed = parseYaml(definitions, fileName);
      if (parsed instanceof Map<?, ?> map && map.containsKey("placeholders")) return parsed;
    }
    return parseYaml(text, fileName);
  }

  /** The text below the first line containing only {@code ---}, or null if there is none. */
  public static String definitionsSection(String text) {
    int[] split = separatorSplit(text);
    return split == null ? null : text.substring(split[1]);
  }

  /** The text above the first line containing only {@code ---}, or null if there is none. */
  public static String templateSection(String text) {
    int[] split = separatorSplit(text);
    return split == null ? null : text.substring(0, split[0]);
  }

  /** @return {start of separator line, start of line after it}, or null */
  private static int[] separatorSplit(String text) {
    int lineStart = 0;
    while (lineStart <= text.length()) {
      int lineEnd = text.indexOf('\n', lineStart);
      if (lineEnd < 0) lineEnd = text.length();
      String line = text.substring(lineStart, lineEnd).stripTrailing();
      if (line.equals("---")) {
        return new int[] {lineStart, Math.min(lineEnd + 1, text.length())};
      }
      if (lineEnd == text.length()) break;
      lineStart = lineEnd + 1;
    }
    return null;
  }

  public static Object parseYaml(String text, String fileName) {
    try {
      YamlConfigurationLoader loader = YamlConfigurationLoader.builder()
          .source(() -> new BufferedReader(new StringReader(text)))
          .build();
      return loader.load().raw();
    } catch (IOException e) {
      throw new TemplateException("Could not parse " + fileName + " as YAML: " + e.getMessage(), e);
    }
  }
}
