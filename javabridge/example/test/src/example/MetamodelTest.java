package example;

import static org.junit.jupiter.api.Assertions.*;

import eu.neverblink.linkml.generator.erdiagram.ErDiagramGenerator;
import eu.neverblink.linkml.generator.options.javaapi.ErDiagramGeneratorOptions;
import eu.neverblink.linkml.generator.options.javaapi.ErDiagramGeneratorOptionsBuilder;
import eu.neverblink.linkml.generator.options.javaapi.PruningMode;
import eu.neverblink.linkml.metamodel.javaapi.*;
import eu.neverblink.linkml.schemaview.FileSystemImporter$;
import eu.neverblink.linkml.schemaview.SchemaView;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Uses the metamodel and the generator options from Java, as custom generators do. */
class MetamodelTest {
  private static final eu.neverblink.linkml.metamodel.SchemaDefinition SCHEMA =
      SchemaDefinitionBuilder.create()
          .id("https://example.org/people")
          .name("people")
          .addPrefixes("ex", "https://example.org/")
          .defaultRange("string")
          .addTypes(
              TypeDefinitionBuilder.create()
                  .name("string")
                  .base("str")
                  .typeUri("http://www.w3.org/2001/XMLSchema#string")
                  .build())
          .addClasses(
              ClassDefinitionBuilder.create()
                  .name("Person")
                  .treeRoot(true)
                  .addAnnotations(DataDictionaryGenerator.LABEL, "A person")
                  .attributes(
                      List.of(
                          SlotDefinitionBuilder.create()
                              .name("id")
                              .identifier(true)
                              .required(true)
                              .build(),
                          SlotDefinitionBuilder.create()
                              .name("full_name")
                              .range("string")
                              .description("First and last name")
                              .addAnnotations(DataDictionaryGenerator.LABEL, "Name")
                              .build()))
                  .build())
          .addClasses(ClassDefinitionBuilder.create().name("Thing").abstract_(true).build())
          .build();

  @Test
  void buildsASchema() {
    var read = SchemaDefinition.of(SCHEMA);
    assertEquals(
        "A person,id,string,true,\nA person,Name,string,false,First and last name\n",
        DataDictionaryGenerator.generate(read));
    // Some lists and maps have been read, so this is a copy
    assertEquals(SCHEMA, read.toScala());
    assertEquals(SCHEMA, SchemaDefinitionBuilder.from(SCHEMA).build());
  }

  @Test
  void runsAGenerator() {
    var options =
        ErDiagramGeneratorOptionsBuilder.create().pruningMode(PruningMode.TREE_ROOT).build();
    assertEquals(PruningMode.TREE_ROOT, ErDiagramGeneratorOptions.of(options).getPruningMode());
    assertNull(ErDiagramGeneratorOptions.of(options).getTreeRoot());

    var loaded = SchemaView.loadSchemaView(SCHEMA, FileSystemImporter$.MODULE$, "");
    assertTrue(loaded.isRight(), loaded::toString);
    var out = new java.io.ByteArrayOutputStream();
    new ErDiagramGenerator(loaded.toOption().get()).writeTo(out, options);
    assertTrue(out.toString().contains("Person"), out.toString());
  }

  /** The Scala generator makes this class a trait, so `new` needs its case class. */
  @Test
  void enumExpression() {
    var expression = new EnumExpressionImpl();
    expression.setCodeSet("ex:colors");
    var slot = new SlotDefinition();
    slot.setName("color");
    slot.setEnumRange(expression);
    EnumExpression range = SlotDefinition.of(slot.toScala()).getEnumRange();
    assertEquals("ex:colors", range.getCodeSet());

    var definition = new EnumDefinition();
    definition.setName("Color");
    definition.setCodeSet("ex:colors");
    range = EnumExpression.of(definition.toScala());
    assertEquals("Color", assertInstanceOf(EnumDefinition.class, range).getName());
  }
}
