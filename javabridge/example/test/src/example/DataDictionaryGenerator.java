package example;

import eu.neverblink.linkml.metamodel.javaapi.Annotation;
import eu.neverblink.linkml.metamodel.javaapi.ClassDefinition;
import eu.neverblink.linkml.metamodel.javaapi.SchemaDefinition;
import eu.neverblink.linkml.metamodel.javaapi.SlotDefinition;
import java.util.Map;
import java.util.Objects;

/**
 * Writes a data dictionary: a line for each attribute of each concrete class. An example of a
 * custom generator in Java that doesn't need scala.Option, MODULE$ or CollectionConverters.
 */
final class DataDictionaryGenerator {
  /** The annotation with the name to write for a class or slot. */
  static final String LABEL = "https://example.org/people/datadict_label";

  private DataDictionaryGenerator() {}

  static String generate(SchemaDefinition schema) {
    var out = new StringBuilder();
    for (ClassDefinition cls : schema.getClasses().values()) {
      if (cls.getAbstract_()) continue;
      Object classLabel = label(cls.getAnnotations(), cls.getName());
      for (SlotDefinition slot : cls.getAttributes().values()) {
        out.append(classLabel)
            .append(',').append(label(slot.getAnnotations(), slot.getName()))
            .append(',').append(Objects.requireNonNullElse(slot.getRange(), "string"))
            .append(',').append(slot.getRequired())
            .append(',').append(Objects.requireNonNullElse(slot.getDescription(), ""))
            .append('\n');
      }
    }
    return out.toString();
  }

  /** The value of the annotation {@link #LABEL}, or {@code name} if there is none. */
  private static Object label(Map<String, Annotation> annotations, String name) {
    if (annotations == null || !annotations.containsKey(LABEL)) return name;
    return annotations.get(LABEL).getValue();
  }
}
