package mc.jonomore.worldPregenerator.template;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The compiled {@code manhunt_template.yml}: literal output text with angle-bracket placeholders,
 * plus the placeholder definitions below the {@code ---} separator.
 *
 * <p>Rendering is textual — labels, ordering and comments in the template are the output. A
 * placeholder alone on a line renders its (possibly multi-line) block with the line's indentation
 * prefixed to every block line, and an absent optional placeholder removes its whole line.
 * Variadic placeholders render their block once per item, joined by the repeat separator.
 *
 * <p>Values come from, in order: a constant {@code source} resolved from an {@code @} reference,
 * a shared field captured by the input template (matched by definition identity, so an
 * {@code @}-referenced placeholder receives the captured value even under a new name), a
 * {@code source} path into the runtime values, or the runtime value bound to the placeholder's
 * name. Same-named input/output placeholders without a reference share nothing.
 */
public final class OutputTemplate {

  private final String text;
  private final Map<String, PlaceholderDefinition> placeholders;

  OutputTemplate(String text, Map<String, PlaceholderDefinition> placeholders) {
    this.text = text;
    this.placeholders = Map.copyOf(placeholders);
  }

  public Map<String, PlaceholderDefinition> placeholders() {
    return placeholders;
  }

  /**
   * @param context runtime values by bound name (seed, spawn-points, pregen-radius, worlds, ...)
   * @param sharedFields input captures by shared-field identity
   */
  public String render(Map<String, Object> context, Map<String, Object> sharedFields) {
    RenderState state = new RenderState(context, sharedFields == null ? Map.of() : sharedFields);
    return state.renderText(text, placeholders, Map.of());
  }

  private static final class RenderState {
    private final Map<String, Object> context;
    private final Map<String, Object> sharedFields;

    RenderState(Map<String, Object> context, Map<String, Object> sharedFields) {
      this.context = context;
      this.sharedFields = sharedFields;
    }

    String renderText(
        String templateText,
        Map<String, PlaceholderDefinition> definitions,
        Map<String, Object> scope) {
      boolean trailingNewline = templateText.endsWith("\n");
      String[] lines = templateText.split("\n", -1);
      List<String> rendered = new ArrayList<>();
      for (int i = 0; i < lines.length; i++) {
        String line = lines[i];
        if (i == lines.length - 1 && line.isEmpty() && trailingNewline) break;
        rendered.addAll(renderLine(line, definitions, scope));
      }
      String joined = String.join("\n", rendered);
      return trailingNewline && !joined.isEmpty() ? joined + "\n" : joined;
    }

    private List<String> renderLine(
        String line, Map<String, PlaceholderDefinition> definitions, Map<String, Object> scope) {
      Syntax syntax = Syntax.parse(line, "output template line");
      List<Syntax.Element.Placeholder> placeholders = syntax.placeholders();
      if (placeholders.isEmpty()) return List.of(unescape(line));
      if (placeholders.size() == 1 && isAloneOnLine(syntax)) {
        Syntax.Element.Placeholder placeholder = placeholders.getFirst();
        String block = renderPlaceholder(placeholder, definitions, scope);
        if (block == null) return List.of();
        String indent = leadingWhitespace(line);
        List<String> lines = new ArrayList<>();
        for (String blockLine : block.split("\n", -1)) {
          lines.add(blockLine.isEmpty() ? blockLine : indent + blockLine);
        }
        return lines;
      }
      StringBuilder out = new StringBuilder();
      for (Syntax.Element element : syntax.elements()) {
        if (element instanceof Syntax.Element.Literal literal) {
          out.append(literal.text());
        } else if (element instanceof Syntax.Element.Placeholder placeholder) {
          String value = renderPlaceholder(placeholder, definitions, scope);
          if (value != null) out.append(value);
        }
      }
      return List.of(out.toString());
    }

    private boolean isAloneOnLine(Syntax syntax) {
      for (Syntax.Element element : syntax.elements()) {
        if (element instanceof Syntax.Element.Literal literal && !literal.text().isBlank()) {
          return false;
        }
      }
      return true;
    }

    private String leadingWhitespace(String line) {
      int i = 0;
      while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
      return line.substring(0, i);
    }

    private String unescape(String line) {
      StringBuilder out = new StringBuilder();
      for (Syntax.Element element : Syntax.parse(line, "output template line").elements()) {
        if (element instanceof Syntax.Element.Literal literal) out.append(literal.text());
      }
      return out.toString();
    }

    /** @return rendered text, or null when an optional placeholder is absent */
    private String renderPlaceholder(
        Syntax.Element.Placeholder placeholder,
        Map<String, PlaceholderDefinition> definitions,
        Map<String, Object> scope) {
      if (placeholder.name().equals("value") && !definitions.containsKey("value")) {
        Object value = scope.get("value");
        if (value == null) throw new TemplateException("<value> has no value to render");
        return formatScalar(value);
      }
      PlaceholderDefinition definition = definitions.get(placeholder.name());
      if (definition == null) {
        throw new TemplateException("Output template uses undefined placeholder <" + placeholder.name() + ">");
      }
      Object value = resolveValue(definition, scope);
      if (value == null) {
        if (definition.optional()) return null;
        throw new TemplateException(
            "No value for <" + definition.name() + "> (identity " + definition.identity()
                + "); give it a source, capture it in the input template and reference that"
                + " definition with @, or mark it optional");
      }
      if (definition.repeat() != null) {
        if (!(value instanceof List<?> items)) {
          throw new TemplateException(
              "<" + definition.name() + "...> needs a list value, got " + value.getClass().getSimpleName());
        }
        PlaceholderDefinition.Repeat repeat = definition.repeat();
        if (items.size() < repeat.min() || (repeat.max() != null && items.size() > repeat.max())) {
          throw new TemplateException(
              "<" + definition.name() + "...> needs "
                  + (repeat.max() == null ? "at least " + repeat.min() : repeat.min() + "-" + repeat.max())
                  + " item(s), got " + items.size());
        }
        if (items.isEmpty()) return definition.optional() ? null : "";
        List<String> blocks = new ArrayList<>();
        for (Object item : items) blocks.add(renderSingle(definition, item, scope));
        return String.join(repeat.separator(), blocks);
      }
      return renderSingle(definition, value, scope);
    }

    private String renderSingle(PlaceholderDefinition definition, Object value, Map<String, Object> scope) {
      if (definition.syntax() != null) {
        Map<String, Object> childScope = new LinkedHashMap<>(scope);
        if (value instanceof Map<?, ?> map) {
          for (Map.Entry<?, ?> entry : map.entrySet()) {
            childScope.put(String.valueOf(entry.getKey()), entry.getValue());
          }
        }
        childScope.put("value", value);
        String rendered = renderText(definition.syntax().raw(), definition.placeholders(), childScope);
        return rendered.endsWith("\n") ? rendered.substring(0, rendered.length() - 1) : rendered;
      }
      definition.checkDomain(value);
      return formatScalar(value);
    }

    private Object resolveValue(PlaceholderDefinition definition, Map<String, Object> scope) {
      if (definition.hasSourceConstant()) return definition.sourceConstant();
      if (sharedFields.containsKey(definition.identity())) {
        return sharedFields.get(definition.identity());
      }
      if (definition.sourcePath() != null) {
        Object fromScope = lookupPath(scope, definition.sourcePath());
        if (fromScope != null) return fromScope;
        return lookupPath(context, definition.sourcePath());
      }
      Object fromScope = scope.get(definition.boundName());
      if (fromScope != null) return fromScope;
      return context.get(definition.boundName());
    }

    private Object lookupPath(Map<String, Object> root, String path) {
      Object current = root;
      for (String key : path.split("\\.")) {
        if (current instanceof Map<?, ?> map && map.containsKey(key)) {
          current = map.get(key);
        } else {
          return null;
        }
      }
      return current;
    }

    private String formatScalar(Object value) {
      if (value instanceof Number number) {
        if (number instanceof Double || number instanceof Float) {
          double d = number.doubleValue();
          if (!Double.isFinite(d)) {
            throw new TemplateException("Cannot render non-finite number " + d + " into manhunt.yml");
          }
          return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
        }
        if (number instanceof BigDecimal decimal) {
          return decimal.stripTrailingZeros().toPlainString();
        }
        return Long.toString(number.longValue());
      }
      if (value instanceof Boolean bool) return bool.toString();
      return yamlString(String.valueOf(value));
    }

    /**
     * Renders a string as a YAML scalar. Plain when that round-trips unchanged (so default
     * output like {@code world_0}, {@code minecraft:village_snowy} and {@code NORTHEAST} stays
     * byte-identical), double-quoted when plain would be misread: a {@code " #"} comment cut,
     * {@code ": "} starting a mapping, a leading indicator such as {@code *ref}, flow
     * indicators, or a value YAML would resolve as boolean/null/number instead of a string.
     */
    private static String yamlString(String s) {
      if (!needsQuoting(s)) return s;
      StringBuilder out = new StringBuilder(s.length() + 2).append('"');
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        switch (c) {
          case '"' -> out.append("\\\"");
          case '\\' -> out.append("\\\\");
          case '\n' -> out.append("\\n");
          case '\r' -> out.append("\\r");
          case '\t' -> out.append("\\t");
          default -> {
            if (c < 0x20 || (c >= 0x7f && c <= 0x9f)) {
              out.append(String.format("\\x%02x", (int) c));
            } else if (c == 0x2028 || c == 0x2029 || c == 0xfeff) {
              out.append(String.format("\\u%04x", (int) c));
            } else out.append(c);
          }
        }
      }
      return out.append('"').toString();
    }

    private static boolean needsQuoting(String s) {
      if (s.isEmpty()) return true;
      if (s.charAt(0) == ' ' || s.charAt(0) == '\t'
          || s.charAt(s.length() - 1) == ' ' || s.charAt(s.length() - 1) == '\t') return true;
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        if (c < 0x20 || (c >= 0x7f && c <= 0x9f)
            || c == 0x2028 || c == 0x2029 || c == 0xfeff) return true;
        // Flow indicators break a scalar placed inside { } / [ ] in the template
        if (c == '[' || c == ']' || c == '{' || c == '}' || c == ',') return true;
        if (c == '#' && i > 0 && (s.charAt(i - 1) == ' ' || s.charAt(i - 1) == '\t')) return true;
        if (c == ':' && i + 1 < s.length() && (s.charAt(i + 1) == ' ' || s.charAt(i + 1) == '\t')) {
          return true;
        }
      }
      if (s.endsWith(":")) return true;
      // Merge/value keys and document markers resolve to special YAML tags, not strings
      if (s.equals("<<") || s.equals("=") || s.equals("---") || s.equals("...")
          || s.startsWith("--- ") || s.startsWith("... ")) return true;
      char first = s.charAt(0);
      if ("#&*!|>'\"%@`".indexOf(first) >= 0) return true;
      if ((first == '-' || first == '?' || first == ':')
          && (s.length() == 1 || s.charAt(1) == ' ' || s.charAt(1) == '\t')) return true;
      String lower = s.toLowerCase(java.util.Locale.ROOT);
      return switch (lower) {
        case "true", "false", "yes", "no", "on", "off", "y", "n",
             "null", "~", ".inf", "-.inf", "+.inf", ".nan" -> true;
        // YAML 1.1 implicit types SnakeYAML resolves: numbers (incl. signed hex/binary,
        // sexagesimal like 1:30) and timestamps (2026-12-17, 2001-12-15T02:59:43.1Z)
        default -> lower.matches("[-+]?(\\d[\\d_]*)(\\.[\\d_]*)?([e][-+]?\\d+)?")
            || lower.matches("[-+]?\\.[\\d_]+([e][-+]?\\d+)?")
            || lower.matches("[-+]?0x[0-9a-f_]+")
            || lower.matches("[-+]?0b[01_]+")
            || lower.matches("[-+]?0o[0-7_]+")
            || lower.matches("[-+]?[1-9][\\d_]*(:[0-5]?\\d)+(\\.\\d*)?")
            || lower.matches("\\d{4}-\\d{1,2}-\\d{1,2}"
                + "([t ]\\d{1,2}:\\d{2}:\\d{2}(\\.\\d*)?([ ]?[-+]\\d{1,2}(:\\d{2})?|z)?)?");
      };
    }
  }
}
