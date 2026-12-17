package mc.jonomore.worldPregenerator.template;

/**
 * A template could not be loaded, a seeds line did not match the input template, or the output
 * template could not be rendered. Extends {@link IllegalArgumentException} so seed-line failures
 * keep the type callers already catch for malformed lines.
 */
public class TemplateException extends IllegalArgumentException {

  public TemplateException(String message) {
    super(message);
  }

  public TemplateException(String message, Throwable cause) {
    super(message, cause);
  }
}
