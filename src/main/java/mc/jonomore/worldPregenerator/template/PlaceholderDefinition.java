package mc.jonomore.worldPregenerator.template;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * One placeholder's definition: its type and domain, optional nested syntax, repetition, and
 * where its value comes from.
 *
 * <p>{@code identity} is the canonical location of the definition, e.g.
 * {@code seeds_template.yml#placeholders.structure}. Two placeholders whose definitions resolve
 * to the same identity — because one references the other with {@code @file#key.path} — are the
 * same shared field: a value captured for one is the value rendered for the other. Same-named
 * placeholders with different identities are independent fields.
 *
 * @param name the placeholder name as written in this template (may differ from the canonical
 *     definition's name when the definition is referenced under a new name)
 * @param identity canonical definition location; the shared-field key
 * @param type value type; {@link Type#COMPOSITE} when {@code syntax} is present
 * @param min inclusive numeric lower bound, or null
 * @param max inclusive numeric upper bound, or null
 * @param values allowed values for {@link Type#ENUM}, empty otherwise
 * @param pattern full-match pattern for string/enum values, or null
 * @param syntax nested syntax for composite values, or null for scalars
 * @param placeholders definitions for the placeholders used inside {@code syntax}
 * @param repeat repetition rules for variadic placeholders, or null
 * @param optional whether the placeholder may be absent
 * @param bind internal field this placeholder binds to (e.g. {@code seed}, {@code spawn-points}),
 *     or null to bind by name
 * @param sourcePath dot-separated path into the runtime values an output placeholder reads, or
 *     null
 * @param sourceConstant a constant output value (typically resolved from an {@code @} reference
 *     such as {@code "@config.yml#generation-radius"}), or null when {@code hasSourceConstant}
 *     is false
 * @param hasSourceConstant whether {@code sourceConstant} is set
 */
public record PlaceholderDefinition(
    String name,
    String identity,
    Type type,
    Double min,
    Double max,
    List<String> values,
    Pattern pattern,
    Syntax syntax,
    Map<String, PlaceholderDefinition> placeholders,
    Repeat repeat,
    boolean optional,
    String bind,
    String sourcePath,
    Object sourceConstant,
    boolean hasSourceConstant
) {

  public enum Type { LONG, INT, DOUBLE, BOOLEAN, STRING, ENUM, COMPOSITE }

  /**
   * @param separator literal between repeated items; whitespace in it is flexible when parsing
   * @param min minimum item count
   * @param max maximum item count, or null for unbounded
   */
  public record Repeat(String separator, int min, Integer max) {}

  public PlaceholderDefinition {
    values = values == null ? List.of() : List.copyOf(values);
    placeholders = placeholders == null ? Map.of() : Map.copyOf(placeholders);
  }

  /** The internal field name: {@code bind} when set, otherwise the placeholder name. */
  public String boundName() {
    return bind != null ? bind : name;
  }

  /**
   * Parses and domain-checks a captured scalar.
   *
   * @throws TemplateException if the text isn't a valid value for this definition; numeric
   *     failures carry the {@link NumberFormatException} as cause
   */
  public Object parseScalar(String text) {
    String trimmed = text.trim();
    Object value;
    try {
      value = switch (type) {
        case LONG -> {
          if (!trimmed.matches("-?\\d+")) throw new NumberFormatException("not a long: " + trimmed);
          yield Long.parseLong(trimmed);
        }
        case INT -> {
          if (!trimmed.matches("-?\\d+")) throw new NumberFormatException("not an int: " + trimmed);
          yield Integer.parseInt(trimmed);
        }
        case DOUBLE -> {
          double parsed = Double.parseDouble(trimmed);
          if (!Double.isFinite(parsed)) throw new NumberFormatException("not a finite double: " + trimmed);
          yield parsed;
        }
        case BOOLEAN -> {
          if (trimmed.equalsIgnoreCase("true")) yield Boolean.TRUE;
          if (trimmed.equalsIgnoreCase("false")) yield Boolean.FALSE;
          throw new TemplateException("<" + name + "> must be true or false, got \"" + trimmed + "\"");
        }
        case STRING -> {
          if (trimmed.isEmpty()) throw new TemplateException("<" + name + "> must not be empty");
          yield trimmed;
        }
        case ENUM -> {
          if (!values.contains(trimmed)) {
            throw new TemplateException(
                "<" + name + "> must be one of " + values + ", got \"" + trimmed + "\"");
          }
          yield trimmed;
        }
        case COMPOSITE -> throw new TemplateException("<" + name + "> is composite, not a scalar");
      };
    } catch (NumberFormatException e) {
      throw new TemplateException(
          "<" + name + "> is not a valid " + type.name().toLowerCase() + ": \"" + trimmed + "\"", e);
    }
    checkDomain(value);
    return value;
  }

  /** Domain-checks an already-typed value (captured, or about to be rendered). */
  public void checkDomain(Object value) {
    if (value instanceof Number number) {
      double d = number.doubleValue();
      if (min != null && d < min) {
        throw new TemplateException("<" + name + "> must be at least " + formatBound(min) + ", got " + value);
      }
      if (max != null && d > max) {
        throw new TemplateException("<" + name + "> must be at most " + formatBound(max) + ", got " + value);
      }
    }
    if (type == Type.ENUM && value instanceof String s && !values.contains(s)) {
      throw new TemplateException("<" + name + "> must be one of " + values + ", got \"" + s + "\"");
    }
    if (pattern != null && value instanceof String s && !pattern.matcher(s).matches()) {
      throw new TemplateException(
          "<" + name + "> must match /" + pattern.pattern() + "/, got \"" + s + "\"");
    }
  }

  private static String formatBound(double bound) {
    return bound == Math.rint(bound) ? Long.toString((long) bound) : Double.toString(bound);
  }
}
