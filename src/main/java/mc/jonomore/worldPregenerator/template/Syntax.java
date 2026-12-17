package mc.jonomore.worldPregenerator.template;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A compiled template syntax string: literal text interleaved with {@code <placeholder>} and
 * variadic {@code <placeholder...>} references.
 *
 * <p>Everything outside angle brackets is literal. The escapes {@code \<}, {@code \>},
 * {@code \@}, {@code \\}, {@code \n} and {@code \t} produce the escaped character; a backslash
 * before anything else is a load error so typos don't silently change meaning.
 */
public final class Syntax {

  public sealed interface Element {
    record Literal(String text) implements Element {}

    record Placeholder(String name, boolean variadic) implements Element {}
  }

  private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");

  private final String raw;
  private final List<Element> elements;

  private Syntax(String raw, List<Element> elements) {
    this.raw = raw;
    this.elements = List.copyOf(elements);
  }

  public String raw() {
    return raw;
  }

  public List<Element> elements() {
    return elements;
  }

  public List<Element.Placeholder> placeholders() {
    List<Element.Placeholder> result = new ArrayList<>();
    for (Element element : elements) {
      if (element instanceof Element.Placeholder placeholder) result.add(placeholder);
    }
    return result;
  }

  /**
   * @param raw the syntax string from a template file
   * @param where description of where the syntax came from, for error messages
   */
  public static Syntax parse(String raw, String where) {
    List<Element> elements = new ArrayList<>();
    StringBuilder literal = new StringBuilder();
    int i = 0;
    while (i < raw.length()) {
      char c = raw.charAt(i);
      if (c == '\\') {
        if (i + 1 >= raw.length()) {
          throw new TemplateException(where + ": trailing backslash in syntax \"" + raw + "\"");
        }
        char escaped = raw.charAt(i + 1);
        switch (escaped) {
          case '<', '>', '@', '\\' -> literal.append(escaped);
          case 'n' -> literal.append('\n');
          case 't' -> literal.append('\t');
          default -> throw new TemplateException(
              where + ": unknown escape \\" + escaped + " in syntax \"" + raw + "\"");
        }
        i += 2;
      } else if (c == '<') {
        int close = raw.indexOf('>', i);
        if (close < 0) {
          throw new TemplateException(where + ": unclosed placeholder in syntax \"" + raw + "\"");
        }
        String inside = raw.substring(i + 1, close);
        boolean variadic = inside.endsWith("...");
        String name = variadic ? inside.substring(0, inside.length() - 3) : inside;
        if (!NAME.matcher(name).matches()) {
          throw new TemplateException(
              where + ": invalid placeholder <" + inside + "> in syntax \"" + raw + "\"");
        }
        if (!literal.isEmpty()) {
          elements.add(new Element.Literal(literal.toString()));
          literal.setLength(0);
        }
        elements.add(new Element.Placeholder(name, variadic));
        i = close + 1;
      } else {
        literal.append(c);
        i++;
      }
    }
    if (!literal.isEmpty()) elements.add(new Element.Literal(literal.toString()));
    return new Syntax(raw, elements);
  }

  /**
   * Matches a literal against input at {@code pos}. A run of whitespace in the literal matches
   * any amount of input whitespace, including none; every other character must match exactly.
   *
   * @return the position just past the match, or -1 if the literal doesn't match there
   */
  public static int matchLiteral(String input, int pos, String literal) {
    int i = pos;
    int j = 0;
    while (j < literal.length()) {
      char c = literal.charAt(j);
      if (Character.isWhitespace(c)) {
        while (j < literal.length() && Character.isWhitespace(literal.charAt(j))) j++;
        while (i < input.length() && Character.isWhitespace(input.charAt(i))) i++;
      } else {
        if (i >= input.length() || input.charAt(i) != c) return -1;
        i++;
        j++;
      }
    }
    return i;
  }
}
