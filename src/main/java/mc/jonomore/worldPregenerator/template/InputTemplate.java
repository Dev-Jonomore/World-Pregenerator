package mc.jonomore.worldPregenerator.template;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The compiled seeds-line template from {@code seeds_template.yml}: a syntax line plus the
 * definition of every placeholder in it.
 *
 * <p>Matching is literal-driven with backtracking: text outside angle brackets must appear
 * exactly (except whitespace, which is flexible), and each placeholder captures the text up to
 * the next literal, then is parsed and domain-checked against its definition. Variadic
 * {@code <name...>} placeholders capture a list split by the definition's repeat separator.
 */
public final class InputTemplate {

  private final Syntax syntax;
  private final Map<String, PlaceholderDefinition> placeholders;

  InputTemplate(Syntax syntax, Map<String, PlaceholderDefinition> placeholders) {
    this.syntax = syntax;
    this.placeholders = Map.copyOf(placeholders);
  }

  public Syntax syntax() {
    return syntax;
  }

  public Map<String, PlaceholderDefinition> placeholders() {
    return placeholders;
  }

  /** Captured values from one seeds line, by placeholder name and by shared-field identity. */
  public record Captures(Map<String, Object> byName, Map<String, Object> byIdentity) {}

  /**
   * Parses one seeds line.
   *
   * @throws TemplateException naming the placeholder or literal that failed and its position
   */
  public Captures parse(String line) {
    String input = line.trim();
    Matcher matcher = new Matcher(input);
    Map<String, Object> captures = new LinkedHashMap<>();
    if (!matcher.match(syntax.elements(), 0, 0, captures, placeholders)) {
      throw matcher.failure(input);
    }
    Map<String, Object> byIdentity = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : captures.entrySet()) {
      PlaceholderDefinition definition = placeholders.get(entry.getKey());
      if (definition != null) byIdentity.put(definition.identity(), entry.getValue());
    }
    return new Captures(Map.copyOf(captures), Map.copyOf(byIdentity));
  }

  /** Backtracking matcher over one line; tracks the farthest failure for error messages. */
  private static final class Matcher {
    private final String input;
    private int farthest = -1;
    private String farthestMessage;
    private Throwable farthestCause;

    Matcher(String input) {
      this.input = input;
    }

    TemplateException failure(String line) {
      String detail = farthestMessage != null
          ? farthestMessage + " at position " + Math.max(farthest, 0)
          : "line does not match the seeds template";
      return new TemplateException(detail + " in line: " + line, farthestCause);
    }

    private void record(int pos, String message, Throwable cause) {
      if (pos > farthest) {
        farthest = pos;
        farthestMessage = message;
        farthestCause = cause;
      }
    }

    boolean match(
        List<Syntax.Element> elements,
        int index,
        int pos,
        Map<String, Object> captures,
        Map<String, PlaceholderDefinition> definitions) {
      if (index == elements.size()) {
        if (pos == input.length()) return true;
        record(pos, "unexpected trailing text \"" + input.substring(pos) + "\"", null);
        return false;
      }
      Syntax.Element element = elements.get(index);
      if (element instanceof Syntax.Element.Literal literal) {
        int end = Syntax.matchLiteral(input, pos, literal.text());
        if (end < 0) {
          record(pos, "expected \"" + literal.text().trim() + "\"", null);
          return false;
        }
        return match(elements, index + 1, end, captures, definitions);
      }
      Syntax.Element.Placeholder placeholder = (Syntax.Element.Placeholder) element;
      PlaceholderDefinition definition = definitions.get(placeholder.name());
      if (placeholder.variadic()) {
        return matchRepeat(elements, index, pos, captures, definitions, definition, new ArrayList<>());
      }
      for (int end : candidateEnds(elements, index, pos)) {
        Object value;
        try {
          value = parseValue(definition, input.substring(pos, end), pos);
        } catch (TemplateException e) {
          record(pos, e.getMessage(), e.getCause());
          continue;
        }
        captures.put(placeholder.name(), value);
        if (match(elements, index + 1, end, captures, definitions)) return true;
        captures.remove(placeholder.name());
      }
      if (definition.optional()) {
        return match(elements, index + 1, pos, captures, definitions);
      }
      return false;
    }

    private boolean matchRepeat(
        List<Syntax.Element> elements,
        int index,
        int pos,
        Map<String, Object> captures,
        Map<String, PlaceholderDefinition> definitions,
        PlaceholderDefinition definition,
        List<Object> items) {
      PlaceholderDefinition.Repeat repeat = definition.repeat();
      String name = ((Syntax.Element.Placeholder) elements.get(index)).name();
      boolean canGrow = repeat.max() == null || items.size() < repeat.max();
      if (canGrow) {
        for (int end : itemCandidateEnds(elements, index, pos, repeat.separator())) {
          Object item;
          try {
            item = parseValue(definition, input.substring(pos, end), pos);
          } catch (TemplateException e) {
            record(pos, e.getMessage(), e.getCause());
            continue;
          }
          items.add(item);
          // Prefer consuming another item when the separator follows
          int separatorEnd = Syntax.matchLiteral(input, end, repeat.separator());
          if (separatorEnd >= 0
              && matchRepeat(elements, index, separatorEnd, captures, definitions, definition, items)) {
            return true;
          }
          if (items.size() >= repeat.min()) {
            captures.put(name, List.copyOf(items));
            if (match(elements, index + 1, end, captures, definitions)) return true;
            captures.remove(name);
          }
          items.removeLast();
        }
      }
      if (items.size() >= repeat.min() && items.size() > 0) {
        // Reached only when growing further failed above; the caller already tried finishing
        return false;
      }
      if (repeat.min() == 0 && items.isEmpty()) {
        captures.put(name, List.of());
        if (match(elements, index + 1, pos, captures, definitions)) return true;
        captures.remove(name);
      }
      if (items.size() < repeat.min()) {
        record(pos, "<" + name + "...> needs at least " + repeat.min() + " item(s)", null);
      }
      return false;
    }

    /**
     * Where a placeholder's capture may end: at each occurrence of the following literal, at the
     * end of input when the placeholder is last, or anywhere when another placeholder follows.
     */
    private List<Integer> candidateEnds(List<Syntax.Element> elements, int index, int pos) {
      List<Integer> ends = new ArrayList<>();
      if (index + 1 == elements.size()) {
        ends.add(input.length());
      } else if (elements.get(index + 1) instanceof Syntax.Element.Literal literal) {
        for (int p = pos; p <= input.length(); p++) {
          if (Syntax.matchLiteral(input, p, literal.text()) >= 0) ends.add(p);
        }
        if (ends.isEmpty()) ends.add(input.length());
      } else {
        for (int p = pos; p <= input.length(); p++) ends.add(p);
      }
      return ends;
    }

    /** Where a repeated item may end: at the separator, at the following literal, or at input end. */
    private List<Integer> itemCandidateEnds(
        List<Syntax.Element> elements, int index, int pos, String separator) {
      List<Integer> ends = new ArrayList<>();
      for (int p = pos; p <= input.length(); p++) {
        boolean atSeparator = Syntax.matchLiteral(input, p, separator) >= 0;
        boolean atNext = index + 1 < elements.size()
            && elements.get(index + 1) instanceof Syntax.Element.Literal literal
            && Syntax.matchLiteral(input, p, literal.text()) >= 0;
        if (atSeparator || atNext || p == input.length()) ends.add(p);
      }
      return ends;
    }

    private Object parseValue(PlaceholderDefinition definition, String text, int pos) {
      if (definition.type() != PlaceholderDefinition.Type.COMPOSITE) {
        return definition.parseScalar(text);
      }
      String trimmed = text.trim();
      Matcher nested = new Matcher(trimmed);
      Map<String, Object> captures = new LinkedHashMap<>();
      if (!nested.match(definition.syntax().elements(), 0, 0, captures, definition.placeholders())) {
        TemplateException failure = nested.failure(trimmed);
        record(pos, failure.getMessage(), failure.getCause());
        throw new TemplateException(
            "<" + definition.name() + "> does not match \"" + definition.syntax().raw()
                + "\": " + failure.getMessage(),
            failure.getCause());
      }
      return captures;
    }
  }
}
