package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.options.OssieImporterOptions
import eu.neverblink.linkml.generator.{ImportWarnings, SchemaImporter}
import eu.neverblink.linkml.generator.util.{RelationshipClass, SourceName}
import eu.neverblink.linkml.generator.SchemaImporter.Result
import eu.neverblink.linkml.generator.importwarnings.*
import eu.neverblink.linkml.generator.ossie.expression.*
import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.runtime.{
  LinkmlAny,
  PlainText,
  PrefixMap,
  Reference,
  SchemaConversionException,
  Uri,
  UriCurieValidator,
}
import eu.neverblink.linkml.schemaview.{
  BaseName,
  Case,
  ClassName,
  ElementName,
  EnumName,
  SchemaCodec,
  SchemaView,
  SlotName,
  TypeName,
}
import eu.neverblink.linkml.validation.SchemaFatal
import eu.neverblink.linkml.yaml.{DecodeError, YamlInput}
import org.virtuslab.yaml.{Node, NodeOps}

import java.io.InputStream

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Reads an Apache Ossie (incubating) ontology and produces a LinkML schema.
  *
  * Anything LinkML can't express is listed in [[SchemaImporter.Result.warnings]].
  */
class OssieImporter extends SchemaImporter[OssieImporterOptions] {

  import OssieImporter.*

  override protected def defaultOptions: OssieImporterOptions = OssieImporterOptions()

  override def importWithWarnings(
      in: InputStream,
      options: OssieImporterOptions = OssieImporterOptions(),
  ): Result =
    Conversion(decode(readUtf8(in)), options).result

  /** The schema imports only `linkml:types`, which is built in. */
  override def load(
      schema: SchemaDefinition,
      options: OssieImporterOptions = OssieImporterOptions(),
  ): Either[Seq[SchemaFatal], SchemaView] =
    SchemaView.loadSchemaView(schema)

  /** Parse and decode an ontology document of any `OssieVersion`. Accepts JSON too, since JSON is
    * YAML.
    *
    * @throws SchemaConversionException
    *   if the document isn't YAML, or doesn't have the shape of an ontology
    */
  private def decode(input: String): OssieOntology =
    try
      YamlInput.decode(input)(OssieOntology.decode).fold(
        error => throw notReadable(error.msg),
        identity,
      )
    catch { case e: DecodeError => throw notReadable(e.getMessage) }

  private def notReadable(reason: String): SchemaConversionException =
    SchemaConversionException("Not a readable Ossie ontology: ".concat(reason))
}

object OssieImporter {

  /** The schema id of an ontology imported without [[OssieImporterOptions.schemaId]]. */
  private[ossie] def defaultSchemaId(ontologyName: SourceName): String = {
    val slug = ontologyName.base
    "https://example.org/" + (if slug.isEmpty then "ontology" else slug)
  }

  /** The LinkML type behind each of Ossie's built-in value types. */
  private val linkmlTypes: Map[ConceptName, TypeName] = Map(
    BuiltInConcept.boolean -> TypeName("boolean"),
    BuiltInConcept.date -> TypeName("date"),
    BuiltInConcept.dateTime -> TypeName("datetime"),
    BuiltInConcept.decimal -> TypeName("decimal"),
    BuiltInConcept.float -> TypeName("float"),
    BuiltInConcept.integer -> TypeName("integer"),
    BuiltInConcept.string -> TypeName("string"),
  )

  private val stringType = linkmlTypes(BuiltInConcept.string)

  private val linkmlNamespace = "https://w3id.org/linkml/"

  /** The class standing in for Ossie's `Any`, declared only when something actually refers to it.
    */
  private val anyClass = ClassName("Any")

  /** The URI that marks an element as LinkML's "anything". */
  private val anyUri = Uri(linkmlNamespace.concat("Any"))

  /** Ossie's `identify_by` key has no name of its own, so a compound key one is named after the
    * field.
    */
  private val uniqueKeyName = "identify_by"

  /** One ontology file import. */
  private final class Conversion(ontology: OssieOntology, options: OssieImporterOptions) {

    private val warnings = ImportWarnings()

    import warnings.warn

    /** Concept name to LinkML element name. */
    private val elementNames: Map[ConceptName, ElementName] = {
      val pairs = ontology.ontology.map(c => c.concept -> c.concept.className)
      val clashes = pairs.groupBy(_._2).filter(_._2.sizeIs > 1)
      if clashes.nonEmpty then
        throw SchemaConversionException(
          "Concepts that differ only in naming style cannot both be imported: " +
            clashes.toSeq.sortBy(_._1).map { (element, from) =>
              s"${from.map(_._1.verbatim).mkString(" and ")} would both become '$element'"
            }.mkString("; "),
        )
      pairs.toMap
    }

    private val (valueTypes, entityTypes) =
      ontology.ontology.partition(_.conceptType == ConceptType.ValueType)

    private val (enumConcepts, typeConcepts) =
      valueTypes.partition(c => permissibleValues(c).isDefined)

    private val typeNames: Set[ElementName] = typeConcepts.map(c => elementNames(c.concept)).toSet

    private val conceptsByName: Map[ConceptName, Concept] =
      ontology.ontology.map(c => c.concept -> c).toMap

    /** The ontology's prefixes that the schema can declare as they are.
      *
      * `linkml` is taken, because the schema needs it for its own imports.
      */
    private val keptPrefixes: VectorMap[String, String] = {
      val b = VectorMap.newBuilder[String, String]
      ontology.prefixes.foreach { e =>
        val p = e._1
        val ns = e._2
        if (!UriCurieValidator.isValidUri(ns))
          throw SchemaConversionException(
            s"The namespace '$ns' of the prefix '$p' isn't a valid IRI",
          )
        if (p != "linkml" || ns == linkmlNamespace) b.addOne(e)
      }
      b.result()
    }

    // The ontology's prefixes, then those of the metamodel, as when a LinkML schema is read
    private val reading = PrefixMap(overrides = ontology.prefixes, defaults = Prefixes.map)

    /** An `iri` as a LinkML URI.
      *
      * A QName is expanded with the ontology's prefixes, or else with those of the LinkML
      * metamodel, such as `skos`. Anything else must be a full IRI, such as `acme:Thing` when
      * `acme` isn't a prefix. A URI that a kept prefix covers is written as a CURIE.
      *
      * @throws SchemaConversionException
      *   if the `iri` is neither a full IRI nor a QName with a known prefix, such as `Person`
      */
    private def uriOf(iri: String): Uri = {
      val expanded = reading.expandOrNull(iri)
      val uri = if (expanded ne null) expanded else iri
      if (!UriCurieValidator.isValidUri(uri))
        throw SchemaConversionException(
          s"The iri '$iri' is neither a full IRI nor a QName with a declared prefix",
        )
      Uri(uri)
    }

    private val schemaId: String = {
      val id = options.schemaId.getOrElse(defaultSchemaId(SourceName(ontology.name)))
      if (!UriCurieValidator.isValidUri(id))
        throw SchemaConversionException(s"The schema id '$id' isn't a valid URI")
      id
    }

    /** The namespace of the schema's elements that have no `iri`. */
    private lazy val namespace: String = SchemaCodec.defaultNamespace(schemaId, None, Map.empty)

    def result: Result = Result(schema, warnings.report)

    private def schema: SchemaDefinition = {
      ontology.requires.foreach(e => warn(OntologyWideExpression(expression = e)))
      ontology.ontologyMappings.foreach { m =>
        val name = m match {
          case Node.MappingNode(entries, _) =>
            entries.collectFirst { case (Node.ScalarNode("name", _), Node.ScalarNode(n, _)) => n }
          case _ => None
        }
        warn(OntologyMapping(mappingName = name.getOrElse("(no name)")))
      }
      // Ranks keep the order of the concepts, which would otherwise be by name.
      val entityClasses = entityTypes.zipWithIndex.map((c, i) => classOf(c, i + 1))
      val classes = entityClasses ++ relationshipClasses.zipWithIndex.map((c, i) =>
        c.copy(rank = Some(entityClasses.size + i + 1)),
      )
      // Only a range can refer to Any, and the class is declared only when one does.
      val any = Option.when(
        classes.exists(_.attributes.values.exists(_.range.contains(Reference(anyClass)))) &&
          !classes.exists(_.name == anyClass),
      )(ClassDefinition(name = anyClass, classUri = Some(anyUri)))

      val schema = SchemaDefinition(
        id = Uri(schemaId),
        name = ontology.name,
        description = ontology.description.map(PlainText.apply),
        prefixes = VectorMap(
          "linkml" -> Prefix("linkml", Uri(linkmlNamespace)),
        ) ++ keptPrefixes.map((p, ns) => p -> Prefix(p, Uri(ns))),
        defaultRange = Some(Reference("string")),
        imports = Seq(Uri(linkmlNamespace.concat("types"))),
        extensions = aiContext,
        classes = byName(classes ++ any),
        enums = byName(enumConcepts.zipWithIndex.map((c, i) => enumOf(c, i + 1))),
        types = byName(typeConcepts.zipWithIndex.map((c, i) => typeOf(c, i + 1))),
      )
      checkUndeclared(schema)
      schema
    }

    /** The ontology's `ai_context`, as the `extensions` metaslot in LinkML. Its tag is the URI in
      * the schema's default namespace, which reading the written schema gives for `ai_context`.
      */
    private def aiContext: Map[String, ExtensionImpl] =
      ontology.aiContext.map { node =>
        val tag = Uri(namespace.concat("ai_context"))
        "ai_context" -> ExtensionImpl(extensionTag = tag, extensionValue = LinkmlAny(node.asYaml))
      }.toMap

    /** The concepts that the ontology refers to but doesn't declare. */
    private val undeclared = mutable.LinkedHashSet.empty[ConceptName]

    /** The element of a concept. A concept that the ontology doesn't declare keeps its name, so
      * that validation reports it.
      */
    private def elementOf(concept: ConceptName): ElementName =
      elementNames.getOrElse(
        concept, {
          undeclared.addOne(concept)
          // The user knows the concept by this name
          // scalafix:off TypedNames
          ElementName(concept.verbatim)
          // scalafix:on TypedNames
        },
      )

    /** Fails if an undeclared concept has the name of an element, as references to it would then
      * mean that element. `U91cdu91cf` is the element of the concept `重量`, for example.
      */
    private def checkUndeclared(schema: SchemaDefinition): Unit = {
      val names = schema.classes.keySet ++ schema.enums.keySet ++ schema.types.keySet
      undeclared.map(_.verbatim).find(names).foreach { name =>
        val source = elementNames.collectFirst { case (c, e) if e == name => c.verbatim }
        throw SchemaConversionException(
          s"The ontology refers to the concept '$name' but doesn't declare it. The importer gives " +
            s"that name to ${source.fold("a relationship")(c => s"the concept '$c'")}",
        )
      }
    }

    /** The name in the source, if the element's name differs. */
    private def aliasOf(source: SourceName, name: ElementName): Option[String] =
      Option.when(name != source.verbatim)(source.verbatim)

    private def classOf(concept: Concept, rank: Int): ClassDefinition = {
      // The generator lists mixins before `is_a`, so the last entry is the one that was `is_a`.
      // Extending Any says nothing, so it's omitted.
      val parents = concept.extendsConcepts
        .filterNot(_ == BuiltInConcept.any)
        .map(elementOf)
      val declared = concept.relationships.map(r => r.name -> r).toMap
      val conceptRef = Ref(concept.concept)
      // Only `Concept.relationship` over a relationship of this concept says something LinkML can.
      val required = expressions(concept.concept.verbatim, concept.requires).flatMap {
        case (Expression.Member(r, relationship), _)
            if r == conceptRef && declared.contains(relationship) =>
          Some(relationship)
        case (_, text) =>
          cannotExpress(concept.concept.verbatim, text)
          None
      }.toSet
      notRead(concept.concept.verbatim, concept.derivedBy)

      // An identifier made only of inherited relationships is left to the concept declaring them.
      val inherited = inheritedRelationships(concept)
      val unknownKeys = concept.identifyBy.filterNot(n => declared.contains(n) || inherited(n))
      if (unknownKeys.nonEmpty)
        warn(
          UnknownIdentifierRelationships(
            concept = concept.concept.verbatim,
            identifyBy = concept.identifyBy.map(_.verbatim),
          ),
        )
      val identifier = concept.identifyBy match {
        case Seq(only) if declared.get(only).exists(canIdentify) => Some(only)
        case _ => None
      }
      val compoundKey = Option.when(
        identifier.isEmpty && concept.identifyBy.exists(declared.contains) && unknownKeys.isEmpty,
      )(
        UniqueKey(
          uniqueKeyName = uniqueKeyName,
          uniqueKeySlots = concept.identifyBy.map(name => Reference(name.base)),
        ),
      )

      val slotClashes = concept.relationships.map(_.name).distinct.groupBy(_.base)
        .filter(_._2.sizeIs > 1)
      if slotClashes.nonEmpty then
        throw SchemaConversionException(
          s"Relationships of ${concept.concept.verbatim} that differ only in naming style cannot both be " +
            "imported: " + slotClashes.toSeq.sortBy(_._1).map { (slot, from) =>
              s"${from.map(_.verbatim).mkString(" and ")} would both become '$slot'"
            }.mkString("; "),
        )

      val name = ClassName.narrow(elementNames(concept.concept))
      ClassDefinition(
        name = name,
        alias = aliasOf(concept.concept, name),
        rank = Some(rank),
        classUri = concept.iri.map(uriOf),
        description = concept.description.map(PlainText.apply),
        isA = parents.lastOption.map(Reference.apply),
        mixins = parents.dropRight(1).map(Reference.apply),
        attributes = VectorMap.from(
          concept.relationships.zipWithIndex.map((r, i) =>
            attributeOf(
              concept.concept,
              name,
              r,
              required(r.name),
              identifier.contains(r.name),
              i + 1,
            ),
          ),
        ),
        uniqueKeys = compoundKey.map(uniqueKeyName -> _).toMap,
      )
    }

    /** The names of the relationships a concept gets from the concepts it extends. */
    private def inheritedRelationships(concept: Concept): Set[SourceName] = {
      val seen = collection.mutable.Set(concept.concept)
      def walk(c: Concept): Iterator[SourceName] =
        c.extendsConcepts.iterator.filter(seen.add).flatMap(conceptsByName.get).flatMap { parent =>
          parent.relationships.iterator.map(_.name) ++ walk(parent)
        }
      walk(concept).toSet
    }

    /** Whether a relationship can become LinkML's `identifier`, which has to be a single-valued
      * scalar. Others have to go through `unique_keys` instead.
      */
    private def canIdentify(relationship: Relationship): Boolean =
      relationship.multiplicity.contains(Multiplicity.OneToOne) &&
        relationship.roles.headOption.map(_.concept).exists(c =>
          linkmlTypes.contains(c) || elementNames.get(c).exists(typeNames),
        )

    /** A relationship belongs to its concept, which plays its first role: Ossie names it
      * `Concept.relationship`. So without an `iri`, its URI includes the class name, and the class
      * is its domain.
      */
    private def attributeOf(
        conceptName: ConceptName,
        className: ClassName,
        relationship: Relationship,
        required: Boolean,
        identifier: Boolean,
        rank: Int,
    ): (SlotName, SlotDefinition) = {
      val name = SlotName.from(relationship.name.base)
      val owner = s"${conceptName.verbatim}.${relationship.name.verbatim}"
      notRead(owner, relationship.derivedBy)
      if relationship.roles.sizeIs > 1 then
        return name -> heldRelationship(owner, className, relationship, required, rank)
      val role = relationship.roles.headOption
      val constraints = constraintsOf(
        owner,
        Ref(role.fold(SourceName(""))(_.ref)),
        relationship.requires,
        role.exists(r => holdsIntegers(r.concept)),
      )
      val unary = relationship.roles.isEmpty
      val first = relationship.verbalizes.headOption
      val read = if unary then None else first.flatMap(Verbalization.parseWithRest)
      // A first verbalization that goes on after the second concept, such as `{Aircraft} has
      // {Integer} seats`, is kept in `aliases` too, as the title is only part of it.
      val partly = read.exists(_._2.nonEmpty)
      // Try to get a title from the verbalization, but only if it is not empty
      // and not the same as the space-cased relationship name.
      val title =
        (if unary then first.flatMap(Verbalization.unaryPhrase) else read.map(_._1.phrase))
          .filter(phrase => phrase.nonEmpty && phrase != relationship.name.words)

      name -> SlotDefinition(
        name = name,
        rank = Some(rank),
        alias = aliasOf(relationship.name, name),
        slotUri = Some(relationship.iri.map(uriOf).getOrElse(Uri(s"$namespace$className.$name"))),
        domain = Some(Reference(className)),
        title = title.map(PlainText.apply),
        aliases = relationship.verbalizes
          .drop(if partly then 0 else 1)
          .map(v => PlainText(Verbalization.plain(v))),
        description = relationship.description.map(PlainText.apply),
        range =
          if unary then Some(Reference(linkmlTypes(BuiltInConcept.boolean)))
          else role.map(r => Reference(rangeOf(r.concept))),
        multivalued = !unary && relationship.multiplicity.isEmpty,
        required = required,
        identifier = identifier,
        minimumValue = constraints.minimumValue,
        maximumValue = constraints.maximumValue,
        minimumLength = constraints.minimumLength,
        maximumLength = constraints.maximumLength,
        pattern = constraints.pattern,
      )
    }

    private val relationshipClasses = mutable.ArrayBuffer.empty[ClassDefinition]

    /** Adds a class with a slot for each role, and returns the slot that holds it. A `ManyToOne`
      * with two roles is a dictionary keyed by the first.
      *
      * If exactly one role is not a value type, it is the object and the other slots have no role,
      * as in `{Person} knows {Person:other} since {Date}`. Otherwise the last role is the object
      * and the others are `OTHER_ROLE`. `Any` is not a value type, as it can hold entities.
      */
    private def heldRelationship(
        owner: String,
        className: ClassName,
        relationship: Relationship,
        required: Boolean,
        rank: Int,
    ): SlotDefinition = {
      val name = SlotName.from(relationship.name.base)
      relationship.requires.foreach(cannotExpress(owner, _))
      val keyed =
        relationship.multiplicity.contains(Multiplicity.ManyToOne) && relationship.roles.sizeIs == 2
      if !keyed then
        relationship.multiplicity.foreach(m =>
          warn(NaryMultiplicity(owner = owner, multiplicity = m.toString)),
        )
      val taken = mutable.Set.empty[BaseName]
      val entities = relationship.roles.indices.filterNot { i =>
        val concept = relationship.roles(i).concept
        BuiltInConcept.valueTypes(concept) ||
        conceptsByName.get(concept).exists(_.conceptType == ConceptType.ValueType)
      }
      val obj = if entities.sizeIs == 1 then entities.head else relationship.roles.size - 1
      val ends = relationship.roles.zipWithIndex.map { (r, i) =>
        val base = r.ref.base
        val role = Option.when(i == obj)(RelationalRoleEnum.Object)
          .orElse(Option.unless(entities.sizeIs == 1)(RelationalRoleEnum.OtherRole))
        // A slot without a role that is named subject or predicate would get that role
        val renamed = role.isEmpty && (base == "subject" || base == "predicate")
        val slot = Iterator.from(if renamed then 2 else 1)
          .map(n => if n == 1 then base else s"${base}_$n").find(n => taken.add(Case.base(n))).get
        val alias =
          (if renamed then Some(r.name.fold(base)(_.verbatim)) else r.name.map(_.verbatim))
            .filter(_ != slot)
        RelationshipClass.end(slot, rangeOf(r.concept), RelationalRoleEnum.Object)
          .copy(relationalRole = role, alias = alias, key = keyed && i == 0)
      }
      val names = (elementNames.values ++ relationshipClasses.map(_.name)).map(Case.base).toSet
      val base = RelationshipClass.nameOf(className, name)
      val cls = Iterator.from(1).map(n => if n == 1 then base else ClassName(s"$base$n")).find(n =>
        !names(Case.base(n)),
      ).get
      relationshipClasses += RelationshipClass(cls, ends, ranked = true).copy(
        aliases = relationship.verbalizes.map(v => PlainText(Verbalization.plain(v))),
      )
      RelationshipClass.held(name, cls, multivalued = true, asList = !keyed).copy(
        rank = Some(rank),
        alias = aliasOf(relationship.name, name),
        slotUri = Some(relationship.iri.map(uriOf).getOrElse(Uri(s"$namespace$className.$name"))),
        domain = Some(Reference(className)),
        description = relationship.description.map(PlainText.apply),
        required = required,
      )
    }

    private def enumOf(concept: Concept, rank: Int): EnumDefinition = {
      warnAboutValueType(concept)
      val name = EnumName.narrow(elementNames(concept.concept))
      EnumDefinition(
        name = name,
        alias = aliasOf(concept.concept, name),
        rank = Some(rank),
        enumUri = concept.iri.map(uriOf),
        description = concept.description.map(PlainText.apply),
        permissibleValues = SourceName.permissibleValues(permissibleValues(concept).getOrElse(Nil)),
      )
    }

    private def typeOf(concept: Concept, rank: Int): TypeDefinition = {
      val constraints = constraintsOf(
        concept.concept.verbatim,
        Ref(concept.concept),
        concept.requires,
        holdsIntegers(concept.concept),
      )
      warnAboutValueType(concept)
      concept.extendsConcepts.drop(1).foreach { p =>
        warn(ExtraValueTypeParent(concept = concept.concept.verbatim, parent = p.verbatim))
      }
      // There is no LinkML type for Ossie's Any. We write `base: Any`, which LinkML does not
      // recognize, and the Ossie generator turns an unrecognized base back into Any.
      val overAny = concept.extendsConcepts.headOption.contains(BuiltInConcept.any)
      val name = TypeName.narrow(elementNames(concept.concept))
      TypeDefinition(
        name = name,
        alias = aliasOf(concept.concept, name),
        rank = Some(rank),
        description = concept.description.map(PlainText.apply),
        typeUri = concept.iri.map(uriOf).orElse(Option.when(overAny)(anyUri)),
        typeof = Option.unless(overAny)(
          Reference(concept.extendsConcepts.headOption.fold(stringType)(baseOf)),
        ),
        base = Option.when(overAny)(BuiltInConcept.any.verbatim),
        minimumValue = constraints.minimumValue,
        maximumValue = constraints.maximumValue,
        minimumLength = constraints.minimumLength,
        maximumLength = constraints.maximumLength,
        pattern = constraints.pattern,
      )
    }

    /** The type a value type is based on. */
    private def baseOf(concept: ConceptName): TypeName =
      linkmlTypes.getOrElse(
        concept, {
          val element = elementOf(concept)
          if typeNames.contains(element) then TypeName.narrow(element)
          else {
            warn(NonValueTypeBase(concept = concept.verbatim))
            stringType
          }
        },
      )

    /** The LinkML range for the concept playing a role. */
    private def rangeOf(concept: ConceptName): ElementName =
      if concept == BuiltInConcept.any then anyClass
      else linkmlTypes.getOrElse(concept, elementOf(concept))

    /** Warns about what a value type has that neither an enum nor a type can hold. */
    private def warnAboutValueType(concept: Concept): Unit = {
      notRead(concept.concept.verbatim, concept.derivedBy)
      concept.relationships.foreach { r =>
        warn(
          ValueTypeRelationship(
            concept = concept.concept.verbatim,
            relationship = r.name.verbatim,
          ),
        )
      }
      if (concept.identifyBy.nonEmpty)
        warn(
          ValueTypeIdentifier(
            concept = concept.concept.verbatim,
            identifyBy = concept.identifyBy.map(_.verbatim),
          ),
        )
    }

    /** The values a value type allows, if it is the enumerated kind. */
    private def permissibleValues(concept: Concept): Option[Seq[String]] =
      concept.requires match {
        case Seq(only) =>
          Expression.parse(only).collect {
            case Expression.InList(r, values) if r == Ref(concept.concept) => values.map(_.value)
          }
        case _ => None
      }

    /** The expressions that can be read, each with its text. Warns about the others.
      *
      * @param owner
      *   The concept or relationship the expressions belong to, for the warning
      */
    private def expressions(
        owner: String,
        texts: Seq[String],
    ): Seq[(expression.Expression, String)] =
      texts.flatMap { text =>
        val parsed = Expression.parse(text)
        if parsed.isEmpty then warn(UnreadableExpression(owner = owner, expression = text))
        parsed.map(_ -> text)
      }

    /** The constraints that expressions place on `ref`. Warns about the expressions that are not
      * one.
      *
      * @param integer
      *   whether `ref` is an integer, which makes `>` and `<` bounds LinkML can state
      */
    private def constraintsOf(
        owner: String,
        ref: Ref,
        texts: Seq[String],
        integer: Boolean,
    ): Constraints = {
      val read = expressions(owner, texts)
      val (constraints, unused) = Constraints.from(ref, read.map(_._1), integer)
      // Expressions that read the same are interchangeable, so each unused one takes the first
      // text left that reads like it.
      val left = collection.mutable.ArrayBuffer.from(read)
      unused.foreach { e =>
        val i = left.indexWhere(_._1 == e)
        cannotExpress(owner, left.remove(i)._2)
      }
      constraints
    }

    /** Whether a concept's values are integers: `Integer`, or a value type based on it. */
    private def holdsIntegers(concept: ConceptName, seen: Set[ConceptName] = Set.empty): Boolean =
      concept == BuiltInConcept.integer || !seen(concept) && conceptsByName.get(concept).exists {
        c =>
          c.conceptType == ConceptType.ValueType &&
          c.extendsConcepts.headOption.exists(holdsIntegers(_, seen + concept))
      }

    private def cannotExpress(owner: String, text: String): Unit =
      warn(UnimplementedExpression(owner = owner, expression = text))

    private def notRead(owner: String, derivedBy: Seq[String]): Unit =
      derivedBy.foreach(e => warn(Derivation(owner = owner, expression = e)))
  }

  private def byName[T <: Element](elements: Seq[T]): Map[String, T] =
    VectorMap.from(elements.map(e => e.name -> e))
}
