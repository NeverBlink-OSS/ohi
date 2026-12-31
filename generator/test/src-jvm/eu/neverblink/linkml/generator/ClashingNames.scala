package eu.neverblink.linkml.generator

import eu.neverblink.linkml.generator.DocumentModels.Model
import eu.neverblink.linkml.schemaview.{Case, SchemaIssues, SchemaView}
import eu.neverblink.linkml.tests.{CatalogueImporter, ModelCatalogue}

import _root_.scala.collection.mutable

/** Test models with names that clash with types used in generated code, such as `Option`.
  *
  * The names come from the generated code itself, so new types are tested automatically.
  */
object ClashingNames {

  /** Catalogue models, each with extra classes, enums and types that clash with its generated code.
    *
    * To save time, each line of code is tested only in the first model that has it. Models with no
    * new lines are skipped. See: [[Code.shapes]].
    *
    * @param generate
    *   runs the generator on a schema
    * @param extraNames
    *   names to add to the first models, once as each kind of element
    * @param generated
    *   other names that the generator makes from the schema
    * @param types
    *   whether the generator outputs schema types
    */
  def catalogue(
      generate: SchemaView => Iterable[String],
      extraNames: Set[String] = Set.empty,
      generated: Set[String] = Set.empty,
      types: Boolean = false,
  ): Seq[Model] = {
    val kinds = if types then 4 else 3
    val seen = mutable.HashSet.empty[String]
    // `escapingEdges` would add more names than one constructor can have parameters
    ModelCatalogue.all.filter(_.name != "escapingEdges")
      .map(e => Code(e, generate(e.model), generated))
      .sortBy(c => (-c.shapes.size, c.entry.name))
      .map(c => (c, c.shapes.filter(seen.add).flatMap(typeName.findAllIn).filter(c.names)))
      .filter((_, names) => names.nonEmpty)
      .zipWithIndex.map { case ((code, names), index) =>
        val extra = if index < kinds then extraNames.filterNot(code.fromSchema) else Set.empty
        withNames(
          code.entry,
          names ++ extra,
          name =>
            // The next model uses the same name for another kind of element
            Kind.fromOrdinal(Math.floorMod(name.hashCode + index, kinds)),
        )
      }
  }

  private enum Kind {
    case Class, ClassToo, Enum, Type
  }

  /** The generated code of a model. */
  private final class Code(
      val entry: ModelCatalogue.Entry,
      files: Iterable[String],
      generated: Set[String],
  ) {
    private val sv = entry.model

    private val own: Set[String] = ((Seq(sv.root.name, "ClashUser") ++ sv.classes.keys ++
      sv.enums.keys ++ sv.types.collect { case (name, t) if !t.isPrimitive => name })
      .map(n => pascal(n.toString).toLowerCase) ++ generated.map(_.toLowerCase)).toSet

    /** Whether a name comes from the schema, such as `PersonImpl` and `AnyPerson` for a class
      * `Person`.
      */
    def fromSchema(name: String): Boolean = {
      val lower = name.toLowerCase
      own.exists(o => lower.startsWith(o) || lower.endsWith(o))
    }

    /** Lines of code, without comments and string contents. */
    private lazy val lines: Set[String] = files.flatMap(_.linesIterator).map(_.trim)
      .filterNot(l => l.startsWith("*") || l.startsWith("/") || l.startsWith("# "))
      .map(string.replaceAllIn(_, "_")).toSet

    /** Type names that don't come from the schema. */
    lazy val names: Set[String] = lines.flatMap(typeName.findAllIn)
      .filter(n => pascal(n) == n && !fromSchema(n))

    /** [[lines]] with at least one of the [[names]]. Other words are replaced with `_`. */
    lazy val shapes: Set[String] = lines
      .map(word.replaceAllIn(_, m => if names(m.matched) then m.matched else "_"))
      .filter(l => typeName.findAllIn(l).exists(names))
  }

  private def withNames(
      entry: ModelCatalogue.Entry,
      names: Set[String],
      kindOf: String => Kind,
  ): Model = {
    val byKind = names.toSeq.sorted.distinctBy(_.toLowerCase).groupBy(kindOf)
    val classes = byKind.getOrElse(Kind.Class, Nil) ++ byKind.getOrElse(Kind.ClassToo, Nil)
    val enums = byKind.getOrElse(Kind.Enum, Nil)
    val types = byKind.getOrElse(Kind.Type, Nil)

    // One slot for each range and form
    def slots(names: Seq[String], forms: String => Seq[String]): String =
      names.flatMap { name =>
        forms(name).zipWithIndex.map((form, i) =>
          s"      ${name.toLowerCase}_$i: {range: \"$name\"$form}\n",
        )
      }.mkString
    val classForms = Seq(
      "",
      ", multivalued: true",
      ", inlined: true",
      ", inlined: true, required: true",
      ", multivalued: true, inlined: true",
      ", multivalued: true, inlined_as_list: true",
    )
    val extra = SchemaIssues.orThrow(
      SchemaView.loadSchemaViewFromString(
        s"""id: https://example.org/clash/
           |name: clash
           |default_prefix: https://example.org/clash/
           |imports: [linkml:types]
           |slots:
           |  clash_id: {identifier: true, range: string}
           |  clash_label: {range: string}
           |  clash_note: {range: string}
           |classes:
           |  ClashUser:
           |    abstract: true
           |    attributes:
           |      kind: {designates_type: true, range: string}
           |${slots(classes, _ => classForms)}
           |${slots(enums, n => Seq(s", ifabsent: '$n(left)'", ", multivalued: true"))}
           |${slots(types, _ => Seq("", ", multivalued: true"))}
           |  ClashUserOne: {is_a: ClashUser}
           |  ClashUserTwo: {is_a: ClashUser, attributes: {more: {range: integer}}}
           |${classes.map(n =>
            s"  \"$n\": {slots: [clash_id, clash_label, clash_note]}\n" +
              s"  ClashUser$n: {is_a: \"$n\"}\n",
          ).mkString}
           |enums:
           |  ClashUserKind: {permissible_values: {a: {}}}
           |${enums.map(n => s"  \"$n\": {permissible_values: {left: {}, \"$n\": {}}}\n").mkString}
           |types:
           |  clash_text: {typeof: string}
           |${types.map(n => s"  \"$n\": {typeof: string}\n").mkString}""".stripMargin,
      ),
    ).root
    val root = entry.model.root
    val withExtra = root.copy(
      imports = (root.imports ++ extra.imports).distinct,
      classes = root.classes ++ extra.classes,
      enums = root.enums ++ extra.enums,
      types = root.types ++ extra.types,
      slotDefinitions = root.slotDefinitions ++ extra.slotDefinitions,
    )
    Model(
      s"${entry.name}WithClashingNames",
      SchemaIssues.orThrow(SchemaView.loadSchemaView(withExtra, CatalogueImporter, entry.path)),
      Nil,
      Nil,
    )
  }

  private val typeName = "\\b[A-Z][A-Za-z0-9]*\\b".r
  private val word = "[A-Za-z0-9_$]+".r
  private val string = "\"(?:[^\"\\\\]|\\\\.)*\"".r

  private def pascal(name: String): String = Case.baseToPascal(Case.base(name))
}
