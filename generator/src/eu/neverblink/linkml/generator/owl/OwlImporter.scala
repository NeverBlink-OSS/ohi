package eu.neverblink.linkml.generator.owl

import java.util.Locale
import eu.neverblink.linkml.generator.options.{
  NameStyle,
  OwlImportConfig,
  OwlImporterOptions,
  RdfFormat,
  SomeValuesFrom,
}
import eu.neverblink.linkml.generator.{ImportWarnings, SchemaImporter}
import eu.neverblink.linkml.generator.SchemaImporter.Result
import eu.neverblink.linkml.generator.importwarnings.*
import eu.neverblink.linkml.generator.util.{RelationshipClass, SourceName, full}
import eu.neverblink.linkml.generator.util.Datatypes.{builtInTypes, derivedTypes}
import eu.neverblink.linkml.generator.owl.Axiom.*
import eu.neverblink.linkml.generator.owl.ClassExpr.Bound
import eu.neverblink.linkml.generator.owl.OwlAnnotationReader.Documentation
import eu.neverblink.linkml.generator.owl.OwlAxiomIndex.*
import eu.neverblink.linkml.generator.owl.config.OwlImportConfigs.{
  classStyle,
  datatypeMap,
  importMap,
  permissibleValueStyle,
  prefixMap,
  slotStyle,
  someValuesFromStyle,
}
import eu.neverblink.linkml.generator.owl.OwlImportNames.*
import eu.neverblink.linkml.metamodel.{Annotation as _, *}
import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.schemaview.{
  AliasedName,
  Case,
  ClassName,
  ElementName,
  FileSystemImporter,
  Importer,
  LinkmlPattern,
  MapImporter,
  SchemaView,
  SlotName,
  SlotView,
  ValueText,
}
import eu.neverblink.linkml.validation.{SchemaFatal, SchemaImportError, SchemaParseError}

import java.io.InputStream

import scala.collection.immutable.VectorMap
import scala.collection.mutable
import scala.util.control.NonFatal

/** Reads an OWL ontology (Turtle or N-Triples) and turns it into a LinkML schema.
  *
  * It reverses [[OwlGenerator]]. Use [[OwlImportConfig]] to adjust it for ontologies written in
  * other styles. In short:
  *   - Classes become classes. One named parent becomes `is_a`, preferring one in the class's own
  *     namespace. The rest become `mixins`.
  *   - Object and data properties become top-level slots. `rdfs:domain` adds the slot to a class.
  *     Restrictions add it too and narrow it with `slot_usage`.
  *   - A class defined by `owl:oneOf`, or made of individuals, becomes an enum.
  *   - Datatypes become types, and datatype restrictions become their constraints.
  *   - Annotations become documentation metaslots, see [[config.OwlImportConfigs.defaultMetadata]].
  *
  * Anything LinkML can't express is listed in [[SchemaImporter.Result.warnings]]. If it is about a
  * class, it also goes in that class's `notes`.
  *
  * @param schemas
  *   Loads the LinkML schemas that the config maps `owl:imports` to, unless the options have them.
  *   Their terms are then referenced by name instead of being copied into the schema.
  * @param base
  *   Location of the output schema, used to resolve relative `imports`.
  */
class OwlImporter(schemas: Importer = FileSystemImporter, base: String = "")
    extends SchemaImporter[OwlImporterOptions] {
  import OwlImporter.*

  override protected def defaultOptions: OwlImporterOptions = OwlImporterOptions()

  override def importWithWarnings(
      in: InputStream,
      options: OwlImporterOptions = OwlImporterOptions(),
  ): Result = {
    val graph = Graph.Builder()
    options.inputFormat match {
      case RdfFormat.Ttl => TurtleParser.parse(in, graph)
      case RdfFormat.Nt => NTriplesParser.parse(in, graph)
    }
    val namespaces = graph.namespaces
    val read = OwlRdfReader.read(graph.result())
    // Document prefixes override those from `sh:declare`. LinkML has no empty prefix, so skip it.
    val prefixes = Vector.newBuilder[(String, String)]
    prefixes.addAll(read.ontology.prefixes)
    namespaces.foreach(n => if (n.prefix.nonEmpty) prefixes.addOne(n.prefix -> n.name))
    importOntology(read.ontology.copy(prefixes = prefixes.result()), options, read.unparsed)
  }

  /** Loads the schemas that `owl:imports` map to the same way the import did. */
  override def load(
      schema: SchemaDefinition,
      options: OwlImporterOptions = OwlImporterOptions(),
  ): Either[Seq[SchemaFatal], SchemaView] =
    SchemaView.loadSchemaView(schema, importerOf(options), base)

  def importTriples(
      triples: IndexedSeq[Triple],
      config: OwlImportConfig = OwlImportConfig(),
  ): Result =
    importTriples(triples, OwlImporterOptions(config = Some(config)))

  def importTriples(triples: IndexedSeq[Triple], options: OwlImporterOptions): Result = {
    val read = OwlRdfReader.read(triples)
    importOntology(read.ontology, options, read.unparsed)
  }

  def importOntology(
      ontology: Ontology,
      config: OwlImportConfig = OwlImportConfig(),
      unparsed: Seq[Triple] = Nil,
  ): Result = importOntology(ontology, OwlImporterOptions(config = Some(config)), unparsed)

  def importOntology(
      ontology: Ontology,
      options: OwlImporterOptions,
      unparsed: Seq[Triple],
  ): Result = Conversion(ontology, options, importerOf(options), base, unparsed).result

  /** Reads the schemas that `owl:imports` map to. */
  private def importerOf(options: OwlImporterOptions): Importer =
    if (options.schemas.isEmpty) schemas
    else MapImporter.from(options.schemas.valuesIterator.map(f => f.path -> f.content))
}

object OwlImporter {

  /** Properties in these namespaces are documentation, even when the ontology declares them. */
  private val metadataVocabularies: Set[String] = Set(
    "http://www.w3.org/1999/02/22-rdf-syntax-ns#",
    "http://www.w3.org/2000/01/rdf-schema#",
    "http://www.w3.org/2002/07/owl#",
    "http://www.w3.org/2004/02/skos/core#",
    "http://purl.org/dc/terms/",
    "http://purl.org/dc/elements/1.1/",
    "http://purl.org/vocab/vann/",
    "http://purl.org/pav/",
    "http://www.w3.org/ns/shacl#",
    "http://creativecommons.org/ns#",
    "http://www.geneontology.org/formats/oboInOwl#",
  )

  private val owlNs = "http://www.w3.org/2002/07/owl#"
  private val vann = "http://purl.org/vocab/vann/"

  private val notationProperty = "http://www.w3.org/2004/02/skos/core#notation"

  /** Namespaces with a `domainIncludes` and a `rangeIncludes` like Schema.org's: Schema.org, DCMI,
    * gist, CWRC and OLCA.
    */
  private val includesNamespaces = Seq(
    "http://schema.org/",
    "https://schema.org/",
    "http://purl.org/dc/dcam/",
    "https://w3id.org/semanticarts/ns/ontology/gist/",
    "http://sparql.cwrc.ca/ontologies/cwrc#",
    "http://www.lingvoj.org/olca#",
  )

  private[owl] val rangeIncludes = includesNamespaces.map(ns => FullIri(ns + "rangeIncludes")).toSet

  private val domainIncludes = includesNamespaces.map(ns => FullIri(ns + "domainIncludes")).toSet

  /** The datatype facets LinkML can express, on a type or in a range. */
  private val typeFacets: Set[FullIri] = Set(
    XmlSchema.minInclusive.full,
    XmlSchema.maxInclusive.full,
    XmlSchema.minLength.full,
    XmlSchema.maxLength.full,
    XmlSchema.pattern.full,
  )

  private val regexMeta = "\\^$.|?*+()[]{}"

  /** A LinkML pattern that matches exactly one of the values. */
  private def alternationOf(values: Seq[Literal | LanguageLiteral]): String = {
    val sb = java.lang.StringBuilder("^(")
    var first = true
    values.foreach { v =>
      if (!first) sb.append('|')
      first = false
      val value = literalValue(v)
      var i = 0
      while (i < value.length) {
        val c = value.charAt(i)
        if (regexMeta.indexOf(c) >= 0) sb.append('\\')
        sb.append(c)
        i += 1
      }
    }
    sb.append(")$").toString
  }

  private def literalValue(v: Literal | LanguageLiteral): String = v match {
    case l: Literal => l.value
    case l: LanguageLiteral => l.value
  }

  private def literalType(v: Literal | LanguageLiteral): FullIri = v match {
    case l: Literal => l.datatype.full
    case _: LanguageLiteral => Rdf.langString.full
  }

  private def isStandardVocabulary(iri: FullIri): Boolean =
    iri.startsWith("http://www.w3.org/1999/02/22-rdf-syntax-ns#") ||
      iri.startsWith("http://www.w3.org/2000/01/rdf-schema#") || iri.startsWith(owlNs)

  /** The IRI without a trailing `#` and then a trailing `/`. */
  private def withoutSeparator(iri: String): String = {
    var end = iri.length
    if (end > 0 && iri.charAt(end - 1) == '#') end -= 1
    if (end > 0 && iri.charAt(end - 1) == '/') end -= 1
    iri.substring(0, end)
  }

  /** The part before the first `:`, or the whole text if it has none. */
  private def beforeColon(text: String): String = {
    val i = text.indexOf(':')
    if (i < 0) text else text.substring(0, i)
  }

  /** Stands for a missing or unreadable length facet. */
  private val noLength: Int = Int.MinValue

  /** The slot fields that an OWL range maps to. */
  private final case class SlotRange(
      range: Option[String] = None,
      anyOf: Seq[String] = Nil,
      minimumValue: Option[String] = None,
      maximumValue: Option[String] = None,
      minimumLength: Option[Int] = None,
      maximumLength: Option[Int] = None,
      pattern: Option[String] = None,
      data: Boolean = false,
  ) {

    /** True if this is a plain class, enum or type, so it can go in an `any_of`. */
    def isOneElement: Boolean =
      range.isDefined && anyOf.isEmpty && minimumValue.isEmpty && maximumValue.isEmpty &&
        minimumLength.isEmpty && maximumLength.isEmpty && pattern.isEmpty
  }

  /** A mapping with the key it is sorted by. */
  private final class KeyedMapping(val key: String, val mapping: UriOrCurie)

  private val byKey: java.util.Comparator[KeyedMapping] = (a, b) => a.key.compareTo(b.key)

  /** A property's kind, and its place in the order of properties. */
  private final class PropertyInfo(var kind: EntityKind) {
    var order: Int = Int.MaxValue
  }

  /** The members of an enum by its class IRI, and whether the members are classes. */
  private type EnumMembers = (members: collection.Seq[FullIri], classes: Boolean)

  /** The `is_a` parent of an element, or `null` if it has none, and its mixins, by name. */
  private type Parents = (isA: ElementName, mixins: collection.Seq[ElementName])

  private final class Conversion(
      ontology: Ontology,
      options: OwlImporterOptions,
      schemas: Importer,
      base: String,
      unparsed: Seq[Triple],
  ) {
    private val config = {
      val config = options.config.getOrElse(OwlImportConfig())
      if (options.schemaId.isDefined) config.copy(schemaId = options.schemaId) else config
    }

    private val warnings = ImportWarnings()

    import warnings.warn

    private val index = OwlAxiomIndex(ontology.axioms)
    import index.*

    private val wellKnownClasses = Set(owlNs + "Thing", owlNs + "Nothing", Rdfs.Resource.full)

    private def isDatatype(iri: FullIri): Boolean =
      isDeclared(iri, EntityKind.Datatype) || OwlRdfReader.isBuiltInDatatype(iri)

    /** Entries of an index, or an empty sequence if there are none. */
    private def entriesOf[A](
        index: OwlAxiomIndex.Entries[A],
        key: FullIri,
    ): collection.IndexedSeq[A] = {
      val entries = index.getOrElse(key, null)
      if (entries ne null) entries else Vector.empty
    }

    /** Classes that are declared or used. Declarations of RDF, RDFS and OWL terms are ignored
      * (FOAF, for example, declares `rdfs:Class`).
      */
    private val allClasses: mutable.ArrayBuffer[FullIri] = {
      val out = mutable.ArrayBuffer.empty[FullIri]
      val seen = mutable.HashSet.empty[FullIri]
      def add(c: FullIri): Unit =
        if (seen.add(c) && !wellKnownClasses(c) && !isDatatype(c)) out.addOne(c)
      axioms.foreach {
        case d: Declaration =>
          if (d.kind == EntityKind.Class && !isStandardVocabulary(d.iri)) add(d.iri)
        case _ =>
      }
      expressions.foreach(e => foreachClassIn(e)(add))
      // Classes named by `schema:domainIncludes` and `schema:rangeIncludes`
      axioms.foreach {
        case AnnotationAssertion(p, a, _) =>
          if (domainIncludes(a.property)) {
            if (entriesOf(domains, p).forall(e => isVacuous(e.domain))) {
              included(p, domainIncludes).foreach(add)
            }
          } else if (rangeIncludes(a.property)) {
            if (entriesOf(ranges, p).forall(e => isVacuous(e.range))) {
              included(p, rangeIncludes).foreach(add)
            }
          }
        case _ =>
      }
      out
    }

    /** The values of `includes` on `p`. None if one is an RDF, RDFS or OWL term other than a
      * datatype, such as `owl:Ontology`: OWL 2 DL can't use it as a class.
      */
    private def included(p: FullIri, includes: Set[FullIri]): Seq[FullIri] = {
      val out = Vector.newBuilder[FullIri]
      var usable = true
      entriesOf(annotationsOf, p).foreach { a =>
        if (includes(a.property)) a.value match {
          case i: Iri =>
            val iri = i.full
            if (isStandardVocabulary(iri) && !isDatatype(iri) && !wellKnownClasses(iri)) {
              usable = false
            }
            out.addOne(iri)
          case _ =>
        }
      }
      if (usable) out.result() else Nil
    }

    /** The ontology IRI without a trailing `#` or `/`, or `null` if it has none. */
    private val ontologyNamespace: String =
      if (ontology.iri.isDefined) withoutSeparator(ontology.iri.get) else null

    /** True if the namespace is the ontology IRI, ignoring a trailing `#` or `/`. */
    private def isOntologyNamespace(namespace: String): Boolean =
      (ontologyNamespace ne null) && withoutSeparator(namespace) == ontologyNamespace

    /** Each property's kind, taken from its declaration or else from how it is used, and its place
      * in [[properties]].
      */
    private val propertyKinds = mutable.HashMap.empty[FullIri, PropertyInfo]

    /** The kind of a property, or `null` if it is not one. */
    private def kindOf(p: FullIri): EntityKind = {
      val info = propertyKinds.getOrElse(p, null)
      if (info ne null) info.kind else null
    }

    /** The properties in [[propertyKinds]], in order. */
    private val properties = mutable.ArrayBuffer.empty[FullIri]

    {
      val order = mutable.ArrayBuffer.empty[FullIri]
      def put(p: FullIri, kind: EntityKind): Unit = {
        val info = propertyKinds.getOrElse(p, null)
        if (info ne null) info.kind = kind
        else {
          propertyKinds.update(p, PropertyInfo(kind))
          order.addOne(p)
        }
      }
      axioms.foreach {
        case d: Declaration =>
          if (d.kind == EntityKind.ObjectProperty || d.kind == EntityKind.DataProperty) {
            put(d.iri, d.kind)
          }
        case _ =>
      }
      // The used properties, and those used as a data property somewhere.
      val used = mutable.HashSet.empty[FullIri]
      val usedAsData = mutable.HashSet.empty[FullIri]
      def use(p: FullIri, data: Boolean): Unit = {
        used.addOne(p)
        if (data) usedAsData.addOne(p)
      }
      expressions.foreach(e => foreachPropertyIn(e)(use))
      axioms.foreach {
        case a: Range => use(a.property, a.range.isInstanceOf[DataRange])
        case a: Domain => use(a.property, false)
        case a: Characteristic => use(a.property, false)
        case a: InverseProperties => use(a.first, false)
        // An undeclared subproperty, like Hydra's `writeable`, has its parent's kind.
        case a: SubPropertyOf =>
          use(a.sub, kindOf(a.sup) == EntityKind.DataProperty)
        case _ =>
      }
      // Undeclared properties are added in order of their IRIs. That order doesn't depend on the
      // order of the axioms, so the OWL generated from the schema gives the same schema.
      // Hydra gives its datatype `Rfc6570Template` a range, which doesn't make it a property.
      val undeclared = mutable.ArrayBuffer.empty[FullIri]
      used.foreach { p =>
        if (
          !propertyKinds.contains(p) && !isDeclared(p, EntityKind.AnnotationProperty) &&
          !isDeclared(p, EntityKind.Datatype)
        ) undeclared.addOne(p)
      }
      val sorted = undeclared.toArray
      java.util.Arrays.sort(sorted, Ordering.String)
      sorted.foreach { p =>
        put(p, if (usedAsData(p)) EntityKind.DataProperty else EntityKind.ObjectProperty)
      }
      // An undeclared parent property gets its child's kind, so the child can keep it as a parent.
      // Skip parents used as annotations, or they would end up with two kinds.
      val annotationProperties = mutable.HashSet.empty[FullIri]
      annotationsOf.valuesIterator.foreach(_.foreach(a => annotationProperties.addOne(a.property)))
      ontology.annotations.foreach(a => annotationProperties.addOne(a.property))
      val added = mutable.ArrayBuffer.empty[(property: FullIri, kind: EntityKind)]
      while ({
        added.clear()
        axioms.foreach {
          case a: SubPropertyOf =>
            val sup = a.sup
            if (!propertyKinds.contains(sup)) {
              val kind = kindOf(a.sub)
              if (
                (kind ne null) && kind != EntityKind.AnnotationProperty &&
                !isDeclared(sup, EntityKind.AnnotationProperty) && !annotationProperties(sup)
              ) added.addOne((property = sup, kind = kind))
            }
          case _ =>
        }
        added.foreach(e => if (!propertyKinds.contains(e.property)) put(e.property, e.kind))
        added.nonEmpty
      }) ()
      // Keep the ontology's own annotation properties only if it says something about them. A bare
      // declaration is usually just there for OWL 2 DL.
      val described = mutable.HashSet.empty[FullIri]
      described.addAll(annotationsOf.keysIterator)
      axioms.foreach {
        case a: SubPropertyOf => described.addOne(a.sub)
        case a: Domain => described.addOne(a.property)
        case a: Range => described.addOne(a.property)
        case _ =>
      }
      // Skip metadata vocabulary properties, unless the ontology is that vocabulary (e.g. SKOS).
      def ownAnnotationProperty(iri: FullIri) =
        !propertyKinds.contains(iri) && described(iri) && {
          val ns = namespaceOf(iri)
          !metadataVocabularies.contains(ns) || isOntologyNamespace(ns)
        }
      axioms.foreach {
        case d: Declaration =>
          if (d.kind == EntityKind.AnnotationProperty && ownAnnotationProperty(d.iri)) {
            put(d.iri, EntityKind.AnnotationProperty)
          }
        case _ =>
      }
      // RDF, RDFS and OWL properties are defined by their specs, so they never become slots.
      order.foreach { p =>
        if (isStandardVocabulary(p)) propertyKinds.remove(p)
        else {
          propertyKinds(p).order = properties.length
          properties.addOne(p)
        }
      }
    }

    // Enums

    /** Enums by class IRI, with their members and whether the members are classes. */
    private val enumMembers = mutable.HashMap.empty[FullIri, EnumMembers]

    /** The classes in [[enumMembers]], in order. */
    private val enumClasses = mutable.ArrayBuffer.empty[FullIri]

    private def addEnum(c: FullIri, members: collection.Seq[FullIri], classes: Boolean): Unit = {
      if (!enumMembers.contains(c)) enumClasses.addOne(c)
      enumMembers.update(c, (members = members, classes = classes))
    }

    {
      allClasses.foreach { c =>
        val entry = entriesOf(equivalents, c).find(_.other.isInstanceOf[ClassExpr.OneOf])
        if (entry.isDefined) {
          take(entry.get.axiom)
          addEnum(c, entry.get.other.asInstanceOf[ClassExpr.OneOf].individuals, classes = false)
        }
      }
      // A union of plain subclasses becomes an enum whose values are those classes.
      allClasses.foreach { c =>
        if (!enumMembers.contains(c)) {
          val entry = entriesOf(equivalents, c).find { e =>
            e.other match {
              case u: ClassExpr.UnionOf =>
                u.operands.forall {
                  case n: ClassExpr.Named => isPlainSubclass(n.iri, c)
                  case _ => false
                }
              case _ => false
            }
          }
          if (entry.isDefined) {
            take(entry.get.axiom)
            val members = mutable.ArrayBuffer.empty[FullIri]
            entry.get.other.asInstanceOf[ClassExpr.UnionOf].operands.foreach {
              case n: ClassExpr.Named => members.addOne(n.iri)
              case _ =>
            }
            members.foreach(m => subClassOf(m).foreach(e => take(e.axiom)))
            addEnum(c, members, classes = true)
          }
        }
      }
      if (config.enumsFromIndividuals) {
        val usedAsRange = mutable.HashSet.empty[FullIri]
        def useAsRange(f: Filler): Unit = f match {
          case n: ClassExpr.Named => usedAsRange.addOne(n.iri)
          case _ =>
        }
        ranges.valuesIterator.foreach(_.foreach(e => useAsRange(e.range)))
        expressions.foreach {
          case e: ClassExpr.AllValuesFrom => useAsRange(e.filler)
          case e: ClassExpr.SomeValuesFrom => useAsRange(e.filler)
          case _ =>
        }
        // Schema.org gives ranges with `schema:rangeIncludes`.
        annotationsOf.valuesIterator.foreach(_.foreach { a =>
          if (rangeIncludes(a.property)) {
            a.value match {
              case i: Iri => usedAsRange.addOne(i.full)
              case _ =>
            }
          }
        })
        val members = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
        classAssertions.foreach { a =>
          a.cls match {
            case n: ClassExpr.Named =>
              members.getOrElseUpdate(n.iri, mutable.ArrayBuffer.empty).addOne(a.individual)
            case _ =>
          }
        }
        // Subclasses of a range count too. E.g. Schema.org's `USNonprofitType` is a subclass of
        // `NonprofitType`, which is used as a range.
        def hasNamedAncestorUsedAsRange(c: FullIri): Boolean = {
          val seen = mutable.HashSet.empty[FullIri]
          val stack = mutable.ArrayBuffer(c)
          var found = false
          while (!found && stack.nonEmpty) {
            val sups = entriesOf(subClassOf, stack.remove(stack.length - 1))
            var i = 0
            while (!found && i < sups.length) {
              sups(i).sup match {
                case n: ClassExpr.Named =>
                  if (seen.add(n.iri)) {
                    found = usedAsRange(n.iri)
                    stack.addOne(n.iri)
                  }
                case _ =>
              }
              i += 1
            }
          }
          found
        }
        val classes = members.keysIterator.toArray
        java.util.Arrays.sort(classes, Ordering.String)
        classes.foreach { c =>
          if (
            !enumMembers.contains(c) &&
            (usedAsRange(c) || hasNamedAncestorUsedAsRange(c)) && isOnlyASet(c)
          ) {
            val individuals = mutable.ArrayBuffer.empty[FullIri]
            val seen = mutable.HashSet.empty[FullIri]
            members(c).foreach(i => if (seen.add(i)) individuals.addOne(i))
            addEnum(c, individuals, classes = false)
          }
        }
      }
    }

    /** True if the only thing said about `m` is that it is a subclass of `c`. */
    private def isPlainSubclass(m: FullIri, c: FullIri): Boolean = {
      val sups = subClassOf.getOrElse(m, null)
      (sups ne null) && sups.length == 1 && (sups(0).sup match {
        case n: ClassExpr.Named => n.iri == c
        case _ => false
      }) && !namedSubclasses.contains(m) && !domainClasses(m) && !inEquivalence(m)
    }

    /** True if nothing is said about the class's members, so it can become an enum. Named parents
      * are allowed, and so are equivalent named classes, which just become mappings.
      */
    private def isOnlyASet(c: FullIri): Boolean =
      entriesOf(subClassOf, c).forall(_.sup.isInstanceOf[ClassExpr.Named]) &&
        !namedSubclasses.contains(c) && !domainClasses(c) && !inExpressionEquivalence(c)

    /** Individuals that are values of an enum. */
    private val enumIndividuals = mutable.HashSet.empty[FullIri]

    /** Classes that are values of an enum. */
    private val enumClassMembers = mutable.HashSet.empty[FullIri]

    enumMembers.valuesIterator.foreach { m =>
      (if (m.classes) enumClassMembers else enumIndividuals).addAll(m.members)
    }

    /** If the IRI is also a permissible value (as in Schema.org and D3FEND), its `skos:notation`
      * belongs to the value, so it is left out here.
      */
    /** The property a restriction is on, or `null` for another expression. */
    private def restricted(e: ClassExpr): PropertyRef = e match {
      case x: ClassExpr.AllValuesFrom => x.property
      case x: ClassExpr.SomeValuesFrom => x.property
      case x: ClassExpr.HasValue => x.property
      case x: ClassExpr.Cardinality => x.property
      case _ => null
    }

    /** The text of a literal, or `null` for an IRI or blank node. */
    private def literalText(n: Node): String = n match {
      case l: Literal => l.value
      case l: LanguageLiteral => l.value
      case _ => null
    }

    private def termDocumentation(iri: FullIri): Documentation =
      if (!enumIndividuals(iri)) reader.documentation(iri)
      else {
        val annotations = mutable.ArrayBuffer.empty[Annotation]
        entriesOf(annotationsOf, iri)
          .foreach(a => if (a.property != notationProperty) annotations.addOne(a))
        reader.documentation(annotations)
      }

    private val classes: mutable.ArrayBuffer[FullIri] = {
      val out = mutable.ArrayBuffer.empty[FullIri]
      allClasses.foreach(c =>
        if (!enumMembers.contains(c) && !enumClassMembers.contains(c)) out.addOne(c),
      )
      out
    }

    // Datatypes

    /** The ontology's and the config's prefixes, as prefix and namespace. */
    private val configPrefixes: mutable.ArrayBuffer[(String, String)] = {
      val prefixes = mutable.ArrayBuffer.from(ontology.prefixes)
      config.prefixMap.foreach(prefixes.addOne)
      prefixes
    }

    /** The datatypes in the config without a known prefix. They can still be IRIs that the ontology
      * uses, such as `<acme:Code>`.
      */
    private val unresolvedTypes = mutable.LinkedHashSet.empty[FullIri]

    private val configuredTypes: mutable.HashMap[FullIri, String] = {
      val types = mutable.HashMap.empty[FullIri, String]
      config.datatypeMap.foreachEntry { (k, v) =>
        var iri = expandOrNull(k, configPrefixes)
        if (iri eq null) {
          iri = FullIri(k)
          unresolvedTypes.addOne(iri)
        }
        types.update(iri, v)
      }
      types
    }

    /** Datatypes that are declared, defined or used in a range, minus those LinkML already has. */
    private val datatypes: mutable.ArrayBuffer[FullIri] = {
      val out = mutable.ArrayBuffer.empty[FullIri]
      val seen = mutable.HashSet.empty[FullIri]
      def add(d: FullIri): Unit =
        // ODRL puts classes in data ranges. Those stay classes.
        if (
          seen.add(d) && d != Rdfs.Literal.full && !builtInTypes.contains(d) &&
          !configuredTypes.contains(d) && !isDeclared(d, EntityKind.Class)
        ) out.addOne(d)
      axioms.foreach {
        case d: Declaration => if (d.kind == EntityKind.Datatype) add(d.iri)
        case _ =>
      }
      axioms.foreach {
        case a: Range => foreachDatatypeIn(a.range)(add)
        case a: DatatypeDefinition =>
          add(a.datatype)
          foreachDatatypeIn(a.range)(add)
        case _ =>
      }
      expressions.foreach(e => foreachDatatypeIn(e)(add))
      unresolvedTypes.foreach { t =>
        if (!seen(t)) warn(UnresolvedConfigTerm(option = "datatypes", term = t))
      }
      out
    }

    // Every datatype is a set of literals, so `rdfs:subClassOf rdfs:Literal` says nothing.
    subClassOf.foreachEntry { (d, sups) =>
      if (isDatatype(d)) {
        sups.foreach { e =>
          e.sup match {
            case n: ClassExpr.Named => if (n.iri == Rdfs.Literal.full) take(e.axiom)
            case _ =>
          }
        }
      }
    }

    /** The parent datatype of a datatype, from `rdfs:subClassOf`, or `null` if it has none. */
    private def parentDatatype(iri: FullIri): FullIri = {
      val sups = entriesOf(subClassOf, iri)
      var parent: FullIri = null
      var i = 0
      while ((parent eq null) && i < sups.length) {
        val e = sups(i)
        e.sup match {
          case n: ClassExpr.Named =>
            if (n.iri != Rdfs.Literal.full && isDatatype(n.iri)) {
              take(e.axiom)
              parent = n.iri
            }
          case _ =>
        }
        i += 1
      }
      parent
    }

    // Prefixes and names

    private val naming = {
      val ownTerms = mutable.ArrayBuffer.empty[FullIri]
      def own(t: FullIri): Unit = if (isDeclared(t)) ownTerms.addOne(t)
      classes.foreach(own)
      enumClasses.foreach(own)
      properties.foreach(own)
      val allTerms = mutable.ArrayBuffer.empty[FullIri]
      allTerms.addAll(allClasses)
      allTerms.addAll(properties)
      allTerms.addAll(datatypes)
      enumClasses.foreach(e => allTerms.addAll(enumMembers(e).members))
      annotationsOf.valuesIterator.foreach(_.foreach(a => allTerms.addOne(a.property)))
      ontology.annotations.foreach(a => allTerms.addOne(a.property))
      OwlImportNames(ontology, config, ownTerms, allTerms, warn)
    }
    import naming.{curie, defaultNamespace, ensurePrefix, explicitIri, names, slotNames, uri}

    /** The LinkML schemas that `owl:imports` map to, for the schema's `imports`, sorted. */
    private val importRefs: Array[String] = {
      val importMap = config.importMap
      val refs = mutable.HashSet.empty[String]
      ontology.imports.foreach { i =>
        val ref = importMap.getOrElse(i, null)
        if (ref ne null) refs.addOne(ref)
        else warn(UnmappedImport(importIri = i))
      }
      val sorted = refs.toArray
      java.util.Arrays.sort(sorted, Ordering.String)
      sorted
    }

    /** An import from the config, with a CURIE expanded as if the schema was loaded: with the
      * config's prefixes, the prefixes that the schema can declare, and those of the metamodel.
      */
    private def importOf(ref: String): UriOrCurie = UriOrCurie.expanded(ref, importPrefixes)

    private lazy val importPrefixes: PrefixMap = {
      val overrides = Vector.newBuilder[(String, String)]
      overrides.addAll(config.prefixMap)
      overrides.addAll(naming.all)
      PrefixMap(overrides = overrides.result(), defaults = Prefixes.map)
    }

    /** The mappings of both sequences without duplicates, in the order of their CURIEs. */
    private def sorted(
        mappings: collection.Seq[UriOrCurie],
        more: collection.Seq[UriOrCurie],
    ): Seq[UriOrCurie] = {
      val seen = mutable.HashSet.empty[String]
      val items = mutable.ArrayBuffer.empty[KeyedMapping]
      def add(m: UriOrCurie): Unit = {
        val iri = UriOrCurie.asUri(m).iri
        if (seen.add(iri)) items.addOne(KeyedMapping(curie(iri, record = false), m))
      }
      mappings.foreach(add)
      more.foreach(add)
      val array = items.toArray
      // A stable sort, so mappings with the same CURIE keep their order.
      java.util.Arrays.sort(array, byKey)
      val out = Vector.newBuilder[UriOrCurie]
      array.foreach(e => out.addOne(e.mapping))
      out.result()
    }

    /** Slot ranges from the imported schemas, by slot IRI. */
    private val importedRanges = mutable.HashMap.empty[FullIri, SlotRange]

    /** Slots of each class in the imported schemas, by class IRI. */
    private val importedSlots = mutable.HashMap.empty[FullIri, mutable.HashSet[FullIri]]

    /** Terms defined in the imported schemas, by IRI, with their kind and name. The schema refers
      * to them by that name instead of defining its own.
      */
    private val imported = mutable.HashMap.empty[FullIri, (group: NameGroup, name: ElementName)]

    importRefs.foreach { ref =>
      val reason = addTermsOf(ref)
      if (reason ne null) {
        warn(UnreadableImportedSchema(schemaRef = ref, reason = reason))
      }
    }

    /** Adds the terms of an imported schema to [[imported]], or returns why it can't be read. */
    private def addTermsOf(ref: String): String = {
      val prefixes = VectorMap.newBuilder[String, Prefix]
      config.prefixMap.foreachEntry((p, ns) => prefixes.addOne(p -> Prefix(p, Uri(ns))))
      val root = SchemaDefinition(
        id = Uri("urn:linkml-scala:owl-import"),
        name = "owl_import",
        prefixes = prefixes.result(),
        imports = Seq(importOf(ref)),
      )
      try
        SchemaView.loadImports(root, base, schemas).fold(
          {
            case e: SchemaImportError => e.reason
            case e: SchemaParseError => e.parserMessage
          },
          loaded => {
            val sv = SchemaView(root +: loaded)
            def own(el: eu.neverblink.linkml.schemaview.ElementView[?, ?]) =
              !el.definingSchema.id.original.startsWith("https://w3id.org/linkml/")
            sv.slotDefinitions.valuesIterator.foreach { s =>
              if (own(s)) {
                val it = s.ancestorsWithSelf.iterator
                var found = false
                while (!found && it.hasNext) {
                  val e = it.next().slot
                  if (e.range.isDefined || e.anyOf.nonEmpty) {
                    found = true
                    val anyOf = Vector.newBuilder[String]
                    e.anyOf.foreach(x => if (x.range.isDefined) anyOf.addOne(x.range.get.value))
                    importedRanges.update(
                      s.uriStr,
                      SlotRange(range = e.range.map(_.value), anyOf = anyOf.result()),
                    )
                  }
                }
              }
            }
            sv.classes.valuesIterator.foreach { c =>
              if (own(c)) {
                val slots = mutable.HashSet.empty[FullIri]
                c.derivedAttributes.valuesIterator.foreach(a => slots.addOne(a.uriStr))
                importedSlots.update(c.uriStr, slots)
              }
            }
            sv.classes.valuesIterator.foreach { c =>
              if (own(c)) imported.update(c.uriStr, (group = NameGroup.Class, name = c.name))
            }
            sv.enums.valuesIterator.foreach { e =>
              if (own(e)) imported.update(e.uriStr, (group = NameGroup.Class, name = e.name))
            }
            sv.types.valuesIterator.foreach { t =>
              if (own(t)) imported.update(t.uriStr, (group = NameGroup.Type, name = t.name))
            }
            sv.slotDefinitions.valuesIterator.foreach { s =>
              if (own(s)) imported.update(s.uriStr, (group = NameGroup.Slot, name = s.name))
            }
            null
          },
        )
      catch { case e: Throwable if NonFatal(e) => String.valueOf(e.getMessage) }
    }

    imported.foreachEntry((iri, term) => naming.reserve(iri, term.name, term.group))

    {
      val classesAndEnums = mutable.ArrayBuffer.from(classes)
      classesAndEnums.addAll(enumClasses)
      naming.name(classesAndEnums, NameGroup.Class, config.classStyle)
      naming.name(properties, NameGroup.Slot, config.slotStyle)
      naming.name(datatypes, NameGroup.Type, NameStyle.Keep)
    }

    // Without an ontology IRI, use the namespace
    private val schemaId =
      if (config.schemaId.isDefined) config.schemaId.get
      else if (ontology.iri.isDefined) ontology.iri.get
      else naming.defaultNamespace.stripSuffix("#").stripSuffix(":")

    private val reader = {
      // Sorted by IRI, so the order of the axioms doesn't matter.
      val subPropertiesOf = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      superProperties.foreachEntry { (sub, entries) =>
        entries.foreach { e =>
          subPropertiesOf.getOrElseUpdate(e.sup, mutable.ArrayBuffer.empty).addOne(sub)
        }
      }
      subPropertiesOf.valuesIterator.foreach(_.sortInPlace()(using Ordering.String))
      // DC terms has no ontology IRI. Its schema id is its namespace, which then becomes the
      // ontology IRI in the generated OWL.
      def isOntology(iri: String) =
        (iri ne null) && (isOntologyNamespace(iri) || ontology.versionIri.contains(iri) ||
          withoutSeparator(iri) == withoutSeparator(schemaId))
      OwlAnnotationReader(
        annotationsOf,
        ontology.annotations,
        config,
        naming,
        subPropertiesOf,
        isOntology,
      )
    }
    import reader.documentation

    // Types

    private lazy val types: mutable.ArrayBuffer[TypeDefinition] = {
      val out = mutable.ArrayBuffer.empty[TypeDefinition]
      datatypes.foreach(iri => if (!imported.contains(iri)) out.addOne(typeOf(iri)))
      out
    }

    private def typeOf(iri: FullIri): TypeDefinition = {
      val name = names(iri)
      val doc = documentation(iri)
      ensurePrefix(iri)
      var typeof: String = null
      var facets: Seq[(FullIri, Literal)] = Nil
      var valuePattern: String = null
      val definition = datatypeDefinitions.getOrElse(iri, null)
      if (definition eq null) {
        val parent = parentDatatype(iri)
        typeof =
          if (parent ne null) typeNameFor(parent) else derivedTypes.getOrElse(iri, "string")
      } else {
        take(definition)
        definition.range match {
          case r: DataRange.Restriction =>
            typeof = typeNameFor(r.datatype)
            facets = r.facets
          case r: DataRange.Datatype => typeof = typeNameFor(r.iri)
          // N possible literal values. We express this as a regex in LinkML.
          case r: DataRange.OneOf if r.values.nonEmpty =>
            val first = literalType(r.values.head)
            typeof =
              if (r.values.forall(v => literalType(v) == first)) typeNameFor(first) else "string"
            valuePattern = alternationOf(r.values)
          case other =>
            val feature = unimplementedFeature(other)
            if (feature ne null) {
              warn(
                UnimplementedDatatypeDefinition(
                  datatype = iri,
                  definition = render(other),
                  feature = feature,
                ),
              )
            } else warn(InexpressibleDatatypeDefinition(datatype = iri, definition = render(other)))
            typeof = "string"
        }
      }
      val seen = mutable.HashSet.empty[FullIri]
      facets.foreach { f =>
        if (seen.add(f._1) && !typeFacets(f._1)) {
          if (f._1 == XmlSchema.length.full) {
            warn(
              UnimplementedDatatypeFacet(
                datatype = name,
                facet = short(f._1),
                feature = lengthFeature,
              ),
            )
          } else warn(InexpressibleDatatypeFacet(datatype = name, facet = short(f._1)))
        }
      }
      val minimum = facetValue(facets, XmlSchema.minInclusive)
      val maximum = facetValue(facets, XmlSchema.maxInclusive)
      val minimumLength = lengthFacet(facets, XmlSchema.minLength)
      val maximumLength = lengthFacet(facets, XmlSchema.maxLength)
      val pattern = facetValue(facets, XmlSchema.pattern)
      doc.metadata.applyTo(
        TypeDefinition(
          name = name,
          alias = naming.alias(iri, NameGroup.Type),
          typeUri =
            if (definition ne null) explicitIri(iri, NameGroup.Type) else Some(uri(iri)),
          typeof = Some(Reference(typeof)),
          annotations = doc.annotations,
        ).copy(
          minimumValue = if (minimum ne null) Some(LinkmlAny(minimum)) else None,
          maximumValue = if (maximum ne null) Some(LinkmlAny(maximum)) else None,
          minimumLength = if (minimumLength != noLength) Some(minimumLength) else None,
          maximumLength = if (maximumLength != noLength) Some(maximumLength) else None,
          pattern =
            if (pattern ne null) Some(LinkmlPattern.fromXsd(pattern).linkml)
            else if (valuePattern ne null) Some(valuePattern)
            else None,
        ),
      )
    }

    /** The value of the first facet of a kind, or `null` if there is none. */
    private def facetValue(facets: Seq[(FullIri, Literal)], which: Iri): String = {
      val it = facets.iterator
      while (it.hasNext) {
        val f = it.next()
        if (f._1 == which.value) return f._2.value
      }
      null
    }

    /** The first length facet of a kind, or [[noLength]] if there is none or it is no number. */
    private def lengthFacet(facets: Seq[(FullIri, Literal)], which: Iri): Int = {
      val value = facetValue(facets, which)
      if (value eq null) noLength
      else {
        val n = value.strip.toIntOption
        if (n.isDefined) n.get else noLength
      }
    }

    private def typeNameFor(iri: FullIri): String = {
      var name = configuredTypes.getOrElse(iri, null)
      if (name eq null) name = builtInTypes.getOrElse(iri, null)
      if (name eq null) name = names.getOrElse(iri, null)
      if (name eq null) "string" else name
    }

    // Ranges

    private def any(data: Boolean): SlotRange = SlotRange(range = Some(anyClass), data = data)

    /** The slot range for a range or restriction filler, or `null` if LinkML can't express it. */
    private def slotRange(f: Filler): SlotRange = f match {
      case n: ClassExpr.Named =>
        if (wellKnownClasses(n.iri)) any(false)
        else {
          val name = names.getOrElse(n.iri, null)
          if (name ne null) SlotRange(range = Some(name)) else null
        }
      case d: DataRange.Datatype =>
        if (d.iri == Rdfs.Literal.full) any(true)
        // ODRL puts classes in data ranges. LinkML can't express that so it maps back to OWL.
        else if (isDeclared(d.iri, EntityKind.Class)) null
        else SlotRange(range = Some(typeNameFor(d.iri)), data = true)
      case r: DataRange.Restriction =>
        if (!r.facets.forall(f => typeFacets(f._1))) null
        else {
          val facets = r.facets
          val minimum = facetValue(facets, XmlSchema.minInclusive)
          val maximum = facetValue(facets, XmlSchema.maxInclusive)
          val minimumLength = lengthFacet(facets, XmlSchema.minLength)
          val maximumLength = lengthFacet(facets, XmlSchema.maxLength)
          val pattern = facetValue(facets, XmlSchema.pattern)
          SlotRange(
            range = Some(typeNameFor(r.datatype)),
            minimumValue = if (minimum ne null) Some(minimum) else None,
            maximumValue = if (maximum ne null) Some(maximum) else None,
            minimumLength = if (minimumLength != noLength) Some(minimumLength) else None,
            maximumLength = if (maximumLength != noLength) Some(maximumLength) else None,
            pattern = if (pattern ne null) Some(LinkmlPattern.fromXsd(pattern).linkml) else None,
            data = true,
          )
        }
      case u: ClassExpr.UnionOf => unionRange(u.operands, data = false)
      case u: DataRange.UnionOf => unionRange(u.operands, data = true)
      case _ => null
    }

    /** An `any_of` of the alternatives, or `null` if one is not a plain class, enum or type. */
    private def unionRange(alternatives: Seq[Filler], data: Boolean): SlotRange = {
      val anyOf = Vector.newBuilder[String]
      val it = alternatives.iterator
      while (it.hasNext) {
        val r = slotRange(it.next())
        if ((r eq null) || !r.isOneElement) return null
        anyOf.addOne(r.range.get)
      }
      SlotRange(anyOf = anyOf.result(), data = data)
    }

    /** The LinkML metaslots for `xsd:length`, which the importer doesn't write yet. */
    private val lengthFeature = "`minimum_length` and `maximum_length`"

    /** The LinkML metaslot for a restriction that requires a value of a union of classes. */
    private val hasMember = "`has_member`"

    /** The LinkML metaslots that could express a range or restriction filler that [[slotRange]]
      * can't read yet, in Markdown code, or `null` if LinkML can't express it.
      */
    private def unimplementedFeature(f: Filler): String = f match {
      case _: ClassExpr.Named => "`range`"
      // ODRL puts classes in data ranges, which LinkML can't say.
      case d: DataRange.Datatype => if (isDeclared(d.iri, EntityKind.Class)) null else "`range`"
      case r: DataRange.Restriction =>
        if (r.facets.forall(f => typeFacets(f._1) || f._1 == XmlSchema.length.full)) lengthFeature
        else null
      case u: ClassExpr.UnionOf => ifAllExpressible(u.operands, "`any_of`")
      case u: DataRange.UnionOf => ifAllExpressible(u.operands, "`any_of`")
      case i: ClassExpr.IntersectionOf => ifAllExpressible(i.operands, "`all_of`")
      case i: DataRange.IntersectionOf => ifAllExpressible(i.operands, "`all_of`")
      case c: ClassExpr.ComplementOf => ifAllExpressible(Seq(c.operand), "`none_of`")
      case c: DataRange.ComplementOf => ifAllExpressible(Seq(c.operand), "`none_of`")
      case _: ClassExpr.OneOf => "an enum"
      case o: DataRange.OneOf => if (o.values.isEmpty) null else "an enum"
      // A restriction used as a range, or inside another filler, is an anonymous class.
      // A LinkML slot's range can express an anonymous class with `range_expression`,
      // which puts the restriction in its `slot_conditions`.
      // However, this can only work when a slot is created by the importer,
      // otherwise it's inexpressible.
      case e: ClassExpr.SomeValuesFrom => onSlot(e.property, "`range_expression`")
      case e: ClassExpr.AllValuesFrom => onSlot(e.property, "`range_expression`")
      case e: ClassExpr.HasValue => onSlot(e.property, "`range_expression`")
      case e: ClassExpr.Cardinality => onSlot(e.property, "`range_expression`")
      case e: ClassExpr.HasSelf => onSlot(e.property, "`range_expression`")
    }

    private def ifAllExpressible(operands: Seq[Filler], feature: String): String =
      if (operands.forall(o => (slotRange(o) ne null) || (unimplementedFeature(o) ne null))) feature
      else null

    /** `feature` if a restriction on the property could be a condition on its slot, in the
      * `slot_conditions` of an anonymous class, or `null` if the property is an inverse or not a
      * slot.
      */
    private def onSlot(property: PropertyRef, feature: String): String =
      if (!property.inverse && propertyKinds.contains(property.iri)) feature else null

    /** The LinkML metaslots that could express a superclass that `buildClass` can't read yet, in
      * Markdown code, or `null` if LinkML can't express it.
      */
    private def superclassFeature(expr: ClassExpr): String = expr match {
      case u: ClassExpr.UnionOf => if (u.operands.forall(isClassExpression)) "`any_of`" else null
      case c: ClassExpr.ComplementOf => if (isClassExpression(c.operand)) "`none_of`" else null
      // `x p x` is the same for `p` and its inverse.
      case e: ClassExpr.HasSelf =>
        if (propertyKinds.contains(e.property.iri)) "`locally_reflexive`" else null
      case _ => null
    }

    /** Whether a LinkML anonymous class expression, with `slot_conditions` for the restrictions,
      * can say the same.
      */
    private def isClassExpression(expr: ClassExpr): Boolean = expr match {
      case _: ClassExpr.Named => true
      case e: ClassExpr.IntersectionOf => e.operands.forall(isClassExpression)
      case e: ClassExpr.UnionOf => e.operands.forall(isClassExpression)
      case e: ClassExpr.ComplementOf => isClassExpression(e.operand)
      case _: ClassExpr.OneOf => false
      case e: ClassExpr.SomeValuesFrom => onSlot(e.property, "") ne null
      case e: ClassExpr.AllValuesFrom => onSlot(e.property, "") ne null
      case e: ClassExpr.HasValue => onSlot(e.property, "") ne null
      case e: ClassExpr.Cardinality => onSlot(e.property, "") ne null
      case e: ClassExpr.HasSelf => propertyKinds.contains(e.property.iri)
    }

    /** The range of each property, before any class restrictions. */
    private lazy val slotRanges: mutable.HashMap[FullIri, SlotRange] = {
      val out = mutable.HashMap.empty[FullIri, SlotRange]
      properties.foreach { p =>
        val stated = entriesOf(ranges, p)
        val included = if (stated.forall(e => isVacuous(e.range))) includedRange(p) else null
        var range: SlotRange = null
        if (included ne null) {
          stated.foreach(e => take(e.axiom))
          range = included
        } else if (stated.length == 1) {
          val e = stated.head
          if (isVacuous(e.range) && hasKnownParent(p)) {
            // Drop it: the subproperty inherits its parent's range, which this repeats or widens.
            take(e.axiom)
          } else {
            range = slotRange(e.range)
            if (range ne null) take(e.axiom)
            else {
              // Reported here, so not again as an unused axiom.
              take(e.axiom)
              val feature = unimplementedFeature(e.range)
              if (feature ne null) {
                warn(
                  UnimplementedRange(
                    property = slotNames(p),
                    rangeExpression = render(e.range),
                    feature = feature,
                  ),
                )
              } else
                warn(InexpressibleRange(property = slotNames(p), rangeExpression = render(e.range)))
            }
          }
        } else if (stated.length > 1) {
          warn(
            SeveralRanges(property = slotNames(p), ranges = stated.map(e => render(e.range)).toSeq),
          )
          // The warning lists them all, so none is reported again as an unused axiom.
          stated.foreach(e => take(e.axiom))
          range = slotRange(stated.head.range)
        }
        val data = propertyKinds(p).kind == EntityKind.DataProperty
        if (
          (range eq null) && !data && stated.forall(e => isVacuous(e.range)) && !hasKnownParent(p)
        )
          range = inverseRange(p)
        out.update(
          p,
          if (range ne null) range
          // Leave the range empty so a subproperty inherits it from its parent.
          else if (hasKnownParent(p)) SlotRange(data = data)
          else any(data),
        )
      }
      out
    }

    /** The range from the domain of the property's inverse, or `null`. */
    private def inverseRange(p: FullIri): SlotRange = {
      val inverse = inverseOf.getOrElse(p, null)
      if (inverse eq null) null
      else
        classesInDomain(inverse) match {
          case Seq() => null
          case Seq(one) => slotRange(ClassExpr.Named(one))
          case several => unionRange(several.map(ClassExpr.Named(_)), data = false)
        }
    }

    /** The range from `schema:rangeIncludes`, read like a union in `rdfs:range`, or `null`. The
      * generated OWL has the annotation too.
      */
    private def includedRange(p: FullIri): SlotRange = {
      val alternatives = included(p, rangeIncludes).map { iri =>
        if (isDatatype(iri)) DataRange.Datatype(iri) else ClassExpr.Named(iri)
      }
      alternatives match {
        case Seq() => null
        case Seq(one) => slotRange(one)
        case several =>
          unionRange(several, data = several.forall(_.isInstanceOf[DataRange.Datatype]))
      }
    }

    /** Whether any ancestor of the property gives it a range other than `Any`. All parents count,
      * not only the first, so the answer doesn't depend on the order of the axioms.
      */
    private def inheritsRange(p: FullIri): Boolean = {
      val seen = mutable.HashSet(p)
      val todo = mutable.Stack(p)
      while (todo.nonEmpty) {
        entriesOf(superProperties, todo.pop()).foreach { e =>
          if (propertyKinds.contains(e.sup) && seen.add(e.sup)) {
            val imported = importedRanges.getOrElse(e.sup, null)
            val own = if (imported ne null) imported else slotRanges(e.sup)
            if (own.anyOf.nonEmpty || own.range.exists(_ != anyClass)) return true
            if (own.range.isEmpty) todo.push(e.sup)
          }
        }
      }
      false
    }

    private def hasKnownParent(p: FullIri): Boolean =
      entriesOf(superProperties, p).exists(e => propertyKinds.contains(e.sup))

    private def isVacuous(f: Filler): Boolean = f match {
      case n: ClassExpr.Named => wellKnownClasses(n.iri)
      case d: DataRange.Datatype => d.iri == Rdfs.Literal.full
      case _ => false
    }

    /** The property's own range, or else the first one it inherits from a parent. */
    private def effectiveRange(p: FullIri): SlotRange = {
      val seen = mutable.HashSet.empty[FullIri]
      var property = p
      while (true) {
        val imported = importedRanges.getOrElse(property, null)
        val own = if (imported ne null) imported else slotRanges(property)
        if (own.range.isDefined || own.anyOf.nonEmpty || !seen.add(property)) return own
        val sup = entriesOf(superProperties, property).find(e => propertyKinds.contains(e.sup))
        if (sup.isEmpty) return own
        property = sup.get.sup
      }
      null
    }

    // Slots

    /** The inverse of each property, in both directions. */
    private lazy val inverseOf: mutable.HashMap[FullIri, FullIri] = {
      val out = mutable.HashMap.empty[FullIri, FullIri]
      inverses.foreach { a =>
        take(a)
        out.update(a.first, a.second)
        out.update(a.second, a.first)
      }
      out
    }

    /** The property of a restriction that allows at most one plain string, `p max 1 xsd:string`, if
      * the range of the property is `langstring`, or `null` otherwise. The OWL generator writes
      * this for a single-valued `langstring` slot, as a text in several languages is one literal
      * per language.
      */
    private def plainTextLimit(expr: ClassExpr): FullIri = expr match {
      case c: ClassExpr.Cardinality =>
        if (
          c.bound == Bound.Max && c.n == 1 && !c.property.inverse &&
          c.filler.contains(DataRange.Datatype(XmlSchema.string.full)) && {
            val r = slotRanges.getOrElse(c.property.iri, null)
            (r ne null) && r.range.contains("langstring")
          }
        ) c.property.iri
        else null
      case _ => null
    }

    /** The `langstring` properties that are single-valued, see [[plainTextLimit]]. */
    private lazy val singleTexts: mutable.HashSet[FullIri] = {
      val out = mutable.HashSet.empty[FullIri]
      subClassOf.valuesIterator.foreach(_.foreach { e =>
        val p = plainTextLimit(e.sup)
        if (p ne null) out.addOne(p)
      })
      out
    }

    private lazy val slots: mutable.ArrayBuffer[SlotDefinition] = {
      val out = mutable.ArrayBuffer.empty[SlotDefinition]
      properties.foreach(p => if (!imported.contains(p)) out.addOne(slotOf(p)))
      out
    }

    private def slotOf(p: FullIri): SlotDefinition = {
      val kind = propertyKinds(p).kind
      val name = slotNames(p)
      val doc = documentation(p)
      var characteristics = 0
      entriesOf(characteristicsOf, p)
        .foreach(a => characteristics |= 1 << take(a).characteristic.ordinal)
      def has(c: PropertyCharacteristic): Boolean = (characteristics & (1 << c.ordinal)) != 0
      val range = slotRanges(p)
      val parents = mutable.ArrayBuffer.empty[FullIri]
      entriesOf(superProperties, p).foreach { e =>
        val known = propertyKinds.contains(e.sup)
        take(e.axiom)
        if (known) parents.addOne(e.sup)
        else warn(UnsupportedSuperproperty(property = name, superproperty = short(e.sup)))
      }
      val chosen = chooseParents(p, parents, slotNames)
      // LinkML slots inherit `multivalued`, and `false` cannot override it.
      val inheritsMultivalued = config.multivalued && parents.exists(sup => !isFunctional(sup))
      if (inheritsMultivalued && has(PropertyCharacteristic.Functional)) {
        warn(FunctionalSubproperty(property = name))
      }
      // `domain` takes one class. With a union or several domains, the slot is added to each
      // class instead (see `slotsByDomain`).
      val domains = entriesOf(index.domains, p)
      var domain: Option[Reference[ClassDefinition]] = None
      val domainIt = domains.iterator
      while (domain.isEmpty && domainIt.hasNext) {
        domainIt.next().domain match {
          case n: ClassExpr.Named =>
            if (names.contains(n.iri) && classParents.contains(n.iri)) {
              domain = Some(Reference[ClassDefinition](names(n.iri)))
            }
          case _ =>
        }
      }
      var domainOf: Seq[Reference[ClassDefinition]] = Nil
      val unionIt = domains.iterator
      var foundUnion = false
      while (!foundUnion && unionIt.hasNext) {
        unionIt.next().domain match {
          case u: ClassExpr.UnionOf =>
            if (
              u.operands.forall {
                case n: ClassExpr.Named => classParents.contains(n.iri)
                case _ => false
              }
            ) {
              foundUnion = true
              val refs = Vector.newBuilder[Reference[ClassDefinition]]
              u.operands.foreach {
                case n: ClassExpr.Named => refs.addOne(Reference[ClassDefinition](names(n.iri)))
                case _ =>
              }
              domainOf = refs.result()
            }
          case _ =>
        }
      }
      if (has(PropertyCharacteristic.InverseFunctional)) {
        // `unique_keys` treat the values of a multivalued slot together, not one by one.
        if (isFunctional(p) || !config.multivalued) {
          warn(UnimplementedInverseFunctionalProperty(property = name))
        } else warn(InexpressibleInverseFunctionalProperty(property = name))
      }
      entriesOf(chains, p).foreach { a =>
        take(a)
        val chain = java.lang.StringBuilder()
        a.chain.foreach { r =>
          if (chain.length > 0) chain.append(" o ")
          chain.append(render(ClassExpr.Named(r.iri)))
        }
        warn(UnimplementedPropertyChain(property = name, chain = chain.toString))
      }
      val equivalent = mutable.ArrayBuffer.empty[FullIri]
      entriesOf(equivalentProperties, p).foreach { e =>
        take(e.axiom)
        equivalent.addOne(e.other)
      }
      // The property kind that the range implies.
      val inferred = if (range.data) EntityKind.DataProperty else EntityKind.ObjectProperty
      val implements: FullIri =
        if (kind == EntityKind.AnnotationProperty) Owl.get("AnnotationProperty").full
        // Mark a data property explicitly unless its range is a type. `Any` or an inherited
        // range doesn't show that it is a data property.
        else if (
          kind == EntityKind.DataProperty && (!range.data || range.range.forall(_ == anyClass))
        ) Owl.get("DatatypeProperty").full
        else if (kind == EntityKind.ObjectProperty && inferred != kind) {
          Owl.get("ObjectProperty").full
        } else null
      val slotUri = explicitIri(p, NameGroup.Slot)
      val declaredRange =
        if (kind == EntityKind.AnnotationProperty) {
          // No range, or a vacuous one such as `rdfs:Literal`, maps to `Any`. It has to be set
          // explicitly, as a missing range means the schema's `default_range`, `string`.
          val stated = ranges.getOrElse(p, null)
          val r = if ((stated ne null) && stated.nonEmpty) slotRange(stated.head.range) else null
          if ((r ne null) && r.range.isDefined) Some(Reference(r.range.get))
          else Some(Reference(anyClass))
        } else if (range.range.isDefined) Some(Reference(range.range.get))
        else if (range.anyOf.isEmpty && !inheritsRange(p)) {
          // A subproperty is left without a range only to inherit a real one from a parent.
          // Otherwise it would get the schema's `default_range`, `string`, so state `Any`.
          Some(Reference(anyClass))
        } else None
      val anyOf = Vector.newBuilder[AnonymousSlotExpression]
      range.anyOf.foreach(r => anyOf.addOne(AnonymousSlotExpression(range = Some(Reference(r)))))
      val inverse = inverseOf.getOrElse(p, null)
      val definition = doc.metadata.applyTo(
        SlotDefinition(
          name = name,
          alias = naming.alias(p, NameGroup.Slot),
          slotUri = slotUri,
          range = declaredRange,
          anyOf = anyOf.result(),
          multivalued = kind != EntityKind.AnnotationProperty &&
            (inheritsMultivalued || config.multivalued &&
              !has(PropertyCharacteristic.Functional) && !singleTexts(p)),
          domain = domain,
          domainOf = domainOf,
          inverse =
            if ((inverse ne null) && slotNames.contains(inverse))
              Some(Reference(slotNames(inverse)))
            else None,
          isA = if (chosen.isA ne null) Some(Reference(chosen.isA)) else None,
          mixins = references(chosen.mixins),
          transitive = has(PropertyCharacteristic.Transitive),
          symmetric = has(PropertyCharacteristic.Symmetric),
          asymmetric = has(PropertyCharacteristic.Asymmetric),
          reflexive = has(PropertyCharacteristic.Reflexive),
          irreflexive = has(PropertyCharacteristic.Irreflexive),
          implements = if (implements ne null) Vector(uri(implements)) else Nil,
          annotations = doc.annotations,
        ).copy(
          minimumValue = range.minimumValue.map(LinkmlAny(_)),
          maximumValue = range.maximumValue.map(LinkmlAny(_)),
          minimumLength = range.minimumLength,
          maximumLength = range.maximumLength,
          pattern = range.pattern,
        ),
      )
      val equivalentUris = mutable.ArrayBuffer.empty[UriOrCurie]
      equivalent.foreach { e =>
        ensurePrefix(e)
        equivalentUris.addOne(uri(e))
      }
      definition.copy(exactMappings = sorted(doc.metadata.exactMappings, equivalentUris))
    }

    private def references[A](names: collection.Seq[String]): Seq[Reference[A]] = {
      val out = Vector.newBuilder[Reference[A]]
      names.foreach(n => out.addOne(Reference[A](n)))
      out.result()
    }

    /** Splits named parents into `is_a` and `mixins`. `is_a` prefers a parent in the child's
      * namespace. The parents are sorted, those in the child's namespace first. `kindNames` are the
      * names of the child's kind.
      */
    private def chooseParents(
        child: FullIri,
        parents: collection.Seq[FullIri],
        kindNames: collection.Map[FullIri, ElementName] = names,
    ): Parents = {
      val childNamespace = namespaceOf(child)
      val seen = mutable.HashSet.empty[FullIri]
      val same = mutable.ArrayBuffer.empty[FullIri]
      val other = mutable.ArrayBuffer.empty[FullIri]
      parents.foreach { p =>
        if (seen.add(p) && kindNames.contains(p)) {
          (if (namespaceOf(p) == childNamespace) same else other).addOne(p)
        }
      }
      var isA: ElementName = null
      val mixins = mutable.ArrayBuffer.empty[ElementName]

      def add(p: FullIri): Unit =
        if (isA eq null) isA = kindNames(p) else mixins.addOne(kindNames(p))

      same.sortInPlace().foreach(add)
      other.sortInPlace().foreach(add)
      (isA = isA, mixins = mixins)
    }

    /** The `is_a` parent of an element, by name, or `null` if it has none. */
    private def isAOf(child: FullIri, parents: collection.Seq[FullIri]): ElementName =
      chooseParents(child, parents).isA

    // Classes

    /** Parents of a class that can be inferred from an axiom other than `rdfs:subClassOf`.
      *
      * A class defined by an intersection is a subclass of each named conjunct, and the members of
      * a union or a disjoint union are subclasses of the class they define.
      */
    private lazy val impliedParents: mutable.HashMap[FullIri, mutable.ArrayBuffer[FullIri]] = {
      val out = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      def add(child: FullIri, parent: FullIri): Unit =
        if (
          child != parent && names.contains(parent) && !enumMembers.contains(parent) &&
          !wellKnownClasses(parent)
        ) {
          val parents = out.getOrElseUpdate(child, mutable.ArrayBuffer.empty)
          if (!parents.contains(parent)) parents.addOne(parent)
        }
      classes.foreach { c =>
        if (!enumMembers.contains(c)) {
          entriesOf(equivalents, c).foreach { e =>
            e.other match {
              // Manager = Staff and (manages some Team): every manager is a staff member.
              case x: ClassExpr.IntersectionOf =>
                x.operands.foreach {
                  case n: ClassExpr.Named => add(c, n.iri)
                  case _ =>
                }
              // Vehicle = Car or Truck: every car is a vehicle.
              case x: ClassExpr.UnionOf =>
                x.operands.foreach {
                  case n: ClassExpr.Named => add(n.iri, c)
                  case _ =>
                }
              case _ =>
            }
          }
          // Color disjointUnionOf (Red Green): every red thing is a color.
          val union = disjointUnions.getOrElse(c, null)
          if (union ne null) {
            union.operands.foreach {
              case n: ClassExpr.Named => add(n.iri, c)
              case _ =>
            }
          }
        }
      }
      out
    }

    /** The named parents of each class, minus any that would create a cycle. */
    private lazy val classParents: mutable.HashMap[FullIri, mutable.ArrayBuffer[FullIri]] = {
      val raw = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      classes.foreach { c =>
        val parents = mutable.ArrayBuffer.empty[FullIri]
        def add(p: FullIri): Unit = if (!parents.contains(p)) parents.addOne(p)
        entriesOf(subClassOf, c).foreach { e =>
          e.sup match {
            case n: ClassExpr.Named =>
              val p = n.iri
              if (names.contains(p) && p != c && !enumMembers.contains(p)) {
                take(e.axiom)
                add(p)
              } else if (wellKnownClasses(p)) {
                // Every class is a subclass of owl:Thing anyway.
                take(e.axiom)
              }
            case _ =>
          }
        }
        entriesOf(impliedParents, c).foreach(add)
        raw.update(c, parents)
      }
      // Equivalent classes are subclasses of each other. LinkML doesn't allow cycles, so drop any
      // parent that leads back to the child.
      val out = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      def reaches(from: FullIri, target: FullIri): Boolean = {
        val seen = mutable.HashSet.empty[FullIri]
        val stack = mutable.ArrayBuffer(from)
        while (stack.nonEmpty) {
          val x = stack.remove(stack.length - 1)
          if (x == target) return true
          if (seen.add(x)) {
            val parents = out.getOrElse(x, null)
            if (parents ne null) stack.addAll(parents)
          }
        }
        false
      }
      classes.foreach { c =>
        val parents = mutable.ArrayBuffer.empty[FullIri]
        raw(c).foreach { p =>
          if (reaches(p, c)) {
            warn(SubclassCycle(className = names(c), parent = names(p)))
          } else parents.addOne(p)
        }
        out.update(c, parents)
      }
      out
    }

    /** The children of each class by IRI, by `is_a` only (not mixins). */
    private lazy val childrenOf: mutable.HashMap[FullIri, mutable.ArrayBuffer[FullIri]] = {
      val out = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      classes.foreach { k =>
        val parentName = isAOf(k, classParents(k))
        if (parentName ne null) {
          out.getOrElseUpdate(naming.iriOf(parentName), mutable.ArrayBuffer.empty).addOne(k)
        }
      }
      out
    }

    /** The `is_a` parent shared by all the classes, or `null` if there is none. */
    private def commonParent(members: collection.Seq[FullIri]): FullIri =
      if (members.isEmpty) null
      else {
        val first = isAOf(members.head, classParents(members.head))
        if ((first ne null) && members.forall(m => isAOf(m, classParents(m)) == first)) {
          naming.iriOf(first)
        } else null
      }

    /** Compares properties by their place in [[properties]]. Others come last. */
    private val byPropertyOrder: java.util.Comparator[FullIri] = (a, b) =>
      Integer.compare(orderOf(a), orderOf(b))

    private def orderOf(p: FullIri): Int = {
      val info = propertyKinds.getOrElse(p, null)
      if (info ne null) info.order else Int.MaxValue
    }

    /** Slots attached to a class through `rdfs:domain`, or `schema:domainIncludes` for a property
      * without one. A property without either uses the range of its inverse, or else the domain of
      * its nearest superproperty. We don't set the slot's `domain` in those cases, so the generated
      * OWL stays the same.
      */
    private lazy val slotsByDomain: mutable.HashMap[FullIri, mutable.ArrayBuffer[FullIri]] = {
      val out = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      val ownDomains = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      def attach(c: FullIri, p: FullIri): Unit =
        if (classParents.contains(c)) {
          out.getOrElseUpdate(c, mutable.ArrayBuffer.empty).addOne(p)
          ownDomains.getOrElseUpdate(p, mutable.ArrayBuffer.empty).addOne(c)
        }
      properties.foreach { p =>
        val stated = entriesOf(domains, p)
        stated.foreach { e =>
          e.domain match {
            case n: ClassExpr.Named =>
              take(e.axiom)
              if (!wellKnownClasses(n.iri)) {
                if (stated.length > 1) {
                  warn(
                    SeveralDomains(property = slotNames(p), domain = names.getOrElse(n.iri, n.iri)),
                  )
                }
                attach(n.iri, p)
              }
            case u: ClassExpr.UnionOf if u.operands.forall(_.isInstanceOf[ClassExpr.Named]) =>
              take(e.axiom)
              u.operands.foreach(o => attach(o.asInstanceOf[ClassExpr.Named].iri, p))
            case other =>
              take(e.axiom)
              warn(InexpressibleDomain(property = slotNames(p), domainExpression = render(other)))
          }
        }
        // Read like a union in `rdfs:domain`
        if (stated.forall(e => isVacuous(e.domain))) {
          included(p, domainIncludes).foreach(c => if (!wellKnownClasses(c)) attach(c, p))
        }
      }
      // The range of a property is the domain of its inverse.
      properties.foreach { p =>
        val inverse = inverseOf.getOrElse(p, null)
        if ((inverse ne null) && !ownDomains.contains(p)) {
          classesInRange(inverse).foreach(c => attach(c, p))
        }
      }
      properties.foreach { p =>
        if (!ownDomains.contains(p)) {
          inheritedDomains(p, ownDomains).foreach { c =>
            out.getOrElseUpdate(c, mutable.ArrayBuffer.empty).addOne(p)
          }
        }
      }
      out
    }

    /** The named classes in the `rdfs:range` of `p`, or else in its `schema:rangeIncludes`. Of
      * several ranges, the first, as in `slotRanges`.
      */
    private def classesInRange(p: FullIri): Seq[FullIri] = {
      val stated = entriesOf(ranges, p)
      if (stated.forall(e => isVacuous(e.range))) {
        included(p, rangeIncludes).filter(c => !isDatatype(c) && !wellKnownClasses(c))
      } else namedClasses(stated.head.range)
    }

    /** The named classes in the `rdfs:domain` of `p`, or else in its `schema:domainIncludes`. Of
      * several domains, the first named class or union of them, as for the slot's `domain`.
      */
    private def classesInDomain(p: FullIri): Seq[FullIri] = {
      val stated = entriesOf(domains, p)
      if (stated.forall(e => isVacuous(e.domain))) {
        included(p, domainIncludes).filter(c => !isDatatype(c) && !wellKnownClasses(c))
      } else stated.iterator.map(e => namedClasses(e.domain)).find(_.nonEmpty).getOrElse(Nil)
    }

    /** The class, or the classes of a union of named classes. None for anything else. */
    private def namedClasses(f: Filler): Seq[FullIri] = f match {
      case n: ClassExpr.Named if !wellKnownClasses(n.iri) => Seq(n.iri)
      case u: ClassExpr.UnionOf if u.operands.forall(_.isInstanceOf[ClassExpr.Named]) =>
        u.operands.map(_.asInstanceOf[ClassExpr.Named].iri)
      case _ => Nil
    }

    /** Domain classes of the nearest superproperties of `p` that have a domain. */
    private def inheritedDomains(
        p: FullIri,
        ownDomains: collection.Map[FullIri, collection.Seq[FullIri]],
    ): collection.Seq[FullIri] = {
      val found = mutable.LinkedHashSet.empty[FullIri]
      val seen = mutable.HashSet(p)
      var level = Vector(p)
      while (found.isEmpty && level.nonEmpty) {
        val next = Vector.newBuilder[FullIri]
        level.foreach { q =>
          entriesOf(superProperties, q).foreach { e =>
            if (propertyKinds.contains(e.sup) && seen.add(e.sup)) {
              val domains = ownDomains.getOrElse(e.sup, null)
              if (domains ne null) found.addAll(domains) else next.addOne(e.sup)
            }
          }
        }
        level = next.result()
      }
      found.toSeq
    }

    /** The restriction that gives a slot its range in a class, by class and slot name. */
    private val rangeRestrictions = mutable.HashMap.empty[(String, String), String]

    private lazy val classDefinitions: mutable.ArrayBuffer[ClassDefinition] = {
      val out = mutable.ArrayBuffer.empty[ClassDefinition]
      classes.foreach(c => if (!imported.contains(c)) out.addOne(buildClass(c)))
      out
    }

    private def buildClass(c: FullIri): ClassDefinition = {
      val name = names(c)
      val doc = termDocumentation(c)
      val parents = classParents(c)
      val chosen = chooseParents(c, parents)
      val notes = mutable.ArrayBuffer.empty[String]
      val usage = mutable.HashMap.empty[SlotName, SlotDefinition]
      val usageOrder = mutable.ArrayBuffer.empty[SlotName]
      val attached = mutable.ArrayBuffer.empty[FullIri]
      val attachedSet = mutable.HashSet.empty[FullIri]
      def attach(p: FullIri): Unit = if (attachedSet.add(p)) attached.addOne(p)
      entriesOf(slotsByDomain, c).foreach(attach)
      var isAbstract = false
      val exact = mutable.ArrayBuffer.empty[UriOrCurie]
      val disjoint = mutable.ArrayBuffer.empty[ElementName]

      /** Warns with `unimplemented` if LinkML could express it with `feature`, or `inexpressible`
        * if `feature` is `null`. Keeps the expression in the notes.
        */
      def unsupported(
          expr: ClassExpr,
          feature: String,
          unimplemented: (String, String) => ImportWarning,
          inexpressible: String => ImportWarning,
      ): Unit = {
        val text = render(expr)
        warn(if (feature ne null) unimplemented(text, feature) else inexpressible(text))
        notes.addOne(s"OWL: $text")
      }

      def restrict(p: FullIri, f: SlotDefinition => SlotDefinition): Unit = {
        attach(p)
        val n = slotNames(p)
        val before = usage.getOrElse(n, null)
        val changed = f(if (before ne null) before else SlotDefinition(name = n))
        // A cardinality of at least one says that it is required, and the generator writes only
        // the cardinality.
        val after =
          if (
            changed.required && (changed.exactCardinality.exists(_ > 0) ||
              changed.minimumCardinality.exists(_ > 0))
          ) changed.copy(required = false)
          else changed
        if (after != SlotDefinition(name = n)) {
          if (before eq null) usageOrder.addOne(n)
          usage.update(n, after)
        }
      }

      /** True if the filler adds nothing to the property's own range. */
      def coversRange(p: FullIri, filler: Filler): Boolean = filler match {
        case n: ClassExpr.Named if wellKnownClasses(n.iri) => true
        case d: DataRange.Datatype if d.iri == Rdfs.Literal.full => true
        case other =>
          val own = effectiveRange(p).copy(data = false)
          val widened = own.copy(
            minimumValue = None,
            maximumValue = None,
            minimumLength = None,
            maximumLength = None,
            pattern = None,
          )
          val r = slotRange(other)
          (r ne null) && {
            val narrowed = r.copy(data = false)
            narrowed == own || narrowed == widened
          }
      }

      /** True if the expressions are exactly the class's children, so the children cover it. */
      def isUnionOfChildren(ops: Seq[ClassExpr]): Boolean =
        ops.forall(_.isInstanceOf[ClassExpr.Named]) && {
          val members = mutable.HashSet.empty[FullIri]
          ops.foreach(o => members.addOne(o.asInstanceOf[ClassExpr.Named].iri))
          val children = mutable.HashSet.empty[FullIri]
          children.addAll(entriesOf(childrenOf, c))
          members == children
        }

      /** True if the slot holds at most one value, so a max cardinality of 1 adds nothing. */
      def singleValuedSlot(p: FullIri) = isFunctional(p) || !config.multivalued

      def superclass(expr: ClassExpr): Unit = expr match {
        case _: ClassExpr.Named => // handled with the parents
        case e: ClassExpr.IntersectionOf => e.operands.foreach(superclass)
        case e: ClassExpr.AllValuesFrom
            if !e.property.inverse && propertyKinds.contains(e.property.iri) =>
          val p = e.property.iri
          if (coversRange(p, e.filler)) attach(p)
          else {
            val r = slotRange(e.filler)
            if (r ne null) {
              rangeRestrictions.update((name, slotNames(p)), render(expr))
              val anyOf = Vector.newBuilder[AnonymousSlotExpression]
              r.anyOf.foreach(x =>
                anyOf.addOne(AnonymousSlotExpression(range = Some(Reference(x)))),
              )
              val narrowedAnyOf = anyOf.result()
              restrict(
                p,
                s =>
                  s.copy(
                    range = r.range.map(Reference(_)),
                    anyOf = narrowedAnyOf,
                    minimumValue = r.minimumValue.map(LinkmlAny(_)),
                    maximumValue = r.maximumValue.map(LinkmlAny(_)),
                    minimumLength = r.minimumLength,
                    maximumLength = r.maximumLength,
                    pattern = r.pattern,
                  ),
              )
            } else {
              // The class has the slot, even if LinkML can't say what the restriction says.
              attach(p)
              unsupported(
                expr,
                unimplementedFeature(e.filler),
                (e, f) => UnimplementedRestriction(className = name, expression = e, feature = f),
                e => InexpressibleRestriction(className = name, expression = e),
              )
            }
          }
        case e: ClassExpr.SomeValuesFrom
            if !e.property.inverse && propertyKinds.contains(e.property.iri) =>
          val p = e.property.iri
          if (coversRange(p, e.filler)) restrict(p, _.copy(required = true))
          else {
            val r = slotRange(e.filler)
            val style = config.someValuesFromStyle
            if ((r ne null) && style == SomeValuesFrom.Range) {
              rangeRestrictions.update((name, slotNames(p)), render(expr))
              restrict(p, _.copy(required = true, range = r.range.map(Reference(_))))
            } else if ((r ne null) && style == SomeValuesFrom.Required && r.range.isDefined) {
              restrict(p, withMember(_, r.range))
            } else {
              attach(p)
              unsupported(
                expr,
                if (r ne null) hasMember else unimplementedFeature(e.filler),
                (e, f) => UnimplementedRestriction(className = name, expression = e, feature = f),
                e => InexpressibleRestriction(className = name, expression = e),
              )
            }
          }
        // The slot is single-valued already, see `singleTexts`
        case _ if plainTextLimit(expr) ne null =>
        case e: ClassExpr.Cardinality
            if !e.property.inverse && propertyKinds.contains(e.property.iri) =>
          val p = e.property.iri
          val filler = e.filler
          if (filler.isDefined && !coversRange(p, filler.get)) {
            val r = slotRange(filler.get)
            if ((r ne null) && config.someValuesFromStyle == SomeValuesFrom.Range) {
              rangeRestrictions.update((name, slotNames(p)), render(expr))
              cardinality(p, e.bound, e.n, singleValuedSlot(p), restrict)
              restrict(p, _.copy(range = r.range.map(Reference(_))))
            } else if ((r ne null) && e.bound == Bound.Min && e.n == 1 && r.range.isDefined) {
              restrict(p, withMember(_, r.range))
            } else if (e.bound == Bound.Min && e.n == 0) {
              // `min 0` says nothing about the values.
              attach(p)
            } else {
              attach(p)
              unsupported(
                expr,
                // At least one is `has_member`. LinkML can't count the values of one class.
                if (e.bound != Bound.Min || e.n != 1) null
                else if (r ne null) hasMember
                else unimplementedFeature(filler.get),
                (e, f) =>
                  UnimplementedQualifiedCardinality(className = name, expression = e, feature = f),
                e => InexpressibleQualifiedCardinality(className = name, expression = e),
              )
            }
          } else cardinality(p, e.bound, e.n, singleValuedSlot(p), restrict)
        case e: ClassExpr.HasValue
            if !e.property.inverse && propertyKinds.contains(e.property.iri) =>
          val p = e.property.iri
          val text = e.value match {
            case i: Iri =>
              val value = enumValueText(p, i.full)
              if (value ne null) value else i.value
            case l: Literal => l.value
            case l: LanguageLiteral => l.value
          }
          restrict(p, _.copy(equalsString = Some(text)))
        case e: ClassExpr.UnionOf if isUnionOfChildren(e.operands) => isAbstract = true
        case other =>
          unsupported(
            other,
            superclassFeature(other),
            (e, f) => UnimplementedSuperclass(className = name, expression = e, feature = f),
            e => InexpressibleSuperclass(className = name, expression = e),
          )
      }

      entriesOf(subClassOf, c).foreach { e =>
        if (!e.sup.isInstanceOf[ClassExpr.Named]) {
          take(e.axiom)
          superclass(e.sup)
          // The generator writes these metaslots as annotations on the restrictions
          val p = restricted(e.sup)
          if ((p ne null) && !p.inverse && propertyKinds.contains(p.iri)) {
            e.axiom.annotations.foreach { a =>
              val text = literalText(a.value)
              a.property match {
                case OwlGenerator.relationalRole =>
                  RelationshipClass.role(text).foreach(r =>
                    restrict(p.iri, _.copy(relationalRole = Some(r))),
                  )
                case OwlGenerator.key if text == "true" =>
                  restrict(p.iri, _.copy(key = true))
                case OwlGenerator.inlined if text == "true" =>
                  restrict(p.iri, _.copy(inlined = true))
                case OwlGenerator.inlinedAsList if text == "true" =>
                  restrict(p.iri, _.copy(inlinedAsList = true))
                case _ =>
              }
            }
          }
        }
      }
      entriesOf(equivalents, c).foreach { e =>
        take(e.axiom)
        e.other match {
          case n: ClassExpr.Named =>
            ensurePrefix(n.iri)
            exact.addOne(uri(n.iri))
          case u: ClassExpr.UnionOf if isUnionOfChildren(u.operands) => isAbstract = true
          case expr =>
            // Keep it as a superclass. LinkML can't say that it is also a sufficient condition.
            warn(EquivalentClassDefinition(className = name, expression = render(expr)))
            superclass(expr)
        }
      }
      val childList = entriesOf(childrenOf, c)
      val children = mutable.HashSet.empty[FullIri]
      children.addAll(childList)
      // A disjoint pair goes on the first class. A larger group goes on the parent if it is
      // exactly the parent's children, otherwise on each member.
      entriesOf(disjointByClass, c).foreach { a =>
        val ops = a.operands
        if (ops.length == 2) {
          ops(0) match {
            case first: ClassExpr.Named =>
              ops(1) match {
                case second: ClassExpr.Named =>
                  if (first.iri == c && classParents.contains(second.iri)) {
                    take(a)
                    disjoint.addOne(names(second.iri))
                  }
                case _ =>
              }
            case _ =>
          }
        } else if (ops.length > 2 && isOnEachMember(a)) {
          take(a)
          ops.foreach { o =>
            val m = o.asInstanceOf[ClassExpr.Named].iri
            if (m != c) disjoint.addOne(names(m))
          }
        }
      }
      // A group of exactly the children includes the first child, so only its groups are checked.
      val disjointChildren = (children.nonEmpty && entriesOf(disjointByClass, childList.head)
        .exists { a =>
          val ops = a.operands
          ops.length > 2 && {
            val members = mutable.HashSet.empty[FullIri]
            ops.foreach {
              case n: ClassExpr.Named => members.addOne(n.iri)
              case _ =>
            }
            val matches = members == children && children.size == ops.length
            if (matches) take(a)
            matches
          }
        }) || {
        val union = disjointUnions.getOrElse(c, null)
        (union ne null) && {
          take(union)
          isAbstract = true
          true
        }
      }
      val keys = mutable.ArrayBuffer.empty[collection.Seq[FullIri]]
      entriesOf(keysByClass, c).foreach { a =>
        if (a.properties.forall(slotNames.contains)) {
          take(a)
          keys.addOne(a.properties)
        }
      }

      // List only slots that no ancestor already has, here or in an imported schema.
      val ancestors = mutable.HashSet.empty[FullIri]
      val importedAncestorSlots = mutable.ArrayBuffer.empty[mutable.HashSet[FullIri]]
      val stack = mutable.ArrayBuffer.from(entriesOf(classParents, c))
      while (stack.nonEmpty) {
        val a = stack.remove(stack.length - 1)
        if (ancestors.add(a)) {
          val slots = importedSlots.getOrElse(a, null)
          if (slots ne null) importedAncestorSlots.addOne(slots)
          stack.addAll(entriesOf(classParents, a))
        }
      }
      def isInherited(p: FullIri): Boolean =
        entriesOf(domainClassesOf, p).exists(ancestors.contains) ||
          importedAncestorSlots.exists(_.contains(p))
      // In declaration order, which the generator keeps: a slot can come from `rdfs:domain` here
      // and from a restriction in the generated OWL.
      val own = mutable.ArrayBuffer.empty[FullIri]
      attached.foreach(p => if (!isInherited(p)) own.addOne(p))
      val ordered = own.toArray
      // A stable sort, so slots that are not properties keep their order.
      java.util.Arrays.sort(ordered, byPropertyOrder)
      val slotRefs = Vector.newBuilder[Reference[SlotDefinition]]
      ordered.foreach(p => slotRefs.addOne(Reference(slotNames(p))))
      // A key of one required, single-valued data property is the identifier, unless the class
      // could get another one from an ancestor with a key.
      val identifierKey = keys.indexWhere { key =>
        key.size == 1 && {
          val p = key.head
          kindOf(p) == EntityKind.DataProperty && singleValuedSlot(p) && !isInherited(p) &&
          usage.get(slotNames(p)).exists(_.required)
        }
      }
      if (identifierKey >= 0 && !ancestors.exists(a => entriesOf(keysByClass, a).nonEmpty))
        restrict(keys.remove(identifierKey).head, _.copy(identifier = true, required = false))
      val slotUsage = VectorMap.newBuilder[String, SlotDefinition]
      usageOrder.foreach(n => slotUsage.addOne(n -> usage(n)))
      val uniqueKeys = VectorMap.newBuilder[String, UniqueKey]
      var i = 0
      keys.map(_.map(slotNames)).foreach { slots =>
        val keyName = if (i == 0) s"${name}_key" else s"${name}_key_${i + 1}"
        uniqueKeys.addOne(
          keyName -> UniqueKey(uniqueKeyName = keyName, uniqueKeySlots = references(slots)),
        )
        i += 1
      }
      val classNotes = Vector.newBuilder[LocalizedText]
      classNotes.addAll(doc.metadata.notes)
      notes.foreach(n => classNotes.addOne(PlainText(n)))

      doc.metadata.applyTo(
        ClassDefinition(
          name = name,
          alias = naming.alias(c, NameGroup.Class),
          classUri = explicitIri(c, NameGroup.Class),
          isA = if (chosen.isA ne null) Some(Reference(chosen.isA)) else None,
          mixins = references(chosen.mixins),
          slots = slotRefs.result(),
          slotUsage = slotUsage.result(),
          `abstract` = isAbstract,
          representsRelationship = entriesOf(annotationsOf, c).exists(a =>
            a.property == OwlGenerator.representsRelationship && literalText(a.value) == "true",
          ),
          childrenAreMutuallyDisjoint = disjointChildren,
          disjointWith = references(disjoint),
          uniqueKeys = uniqueKeys.result(),
          annotations = doc.annotations,
        ),
      ).copy(
        exactMappings = sorted(doc.metadata.exactMappings, exact),
        notes = classNotes.result(),
      )
    }

    /** Whether a disjointness group of more than two named classes goes on each member: all members
      * are classes and the group is not exactly the children of their parent, which
      * `children_are_mutually_disjoint` on the parent covers. The answer is cached per axiom.
      */
    private def isOnEachMember(a: DisjointClasses): Boolean = {
      val known = onEachMember.get(a)
      if (known ne null) known.booleanValue
      else {
        val ops = a.operands
        val result = ops.forall(_.isInstanceOf[ClassExpr.Named]) && {
          val members = mutable.ArrayBuffer.empty[FullIri]
          ops.foreach(o => members.addOne(o.asInstanceOf[ClassExpr.Named].iri))
          // Members that became enums have no parents, so they are checked first.
          members.forall(classParents.contains) && {
            val p = commonParent(members)
            (p eq null) || {
              val siblings = mutable.HashSet.empty[FullIri]
              siblings.addAll(entriesOf(childrenOf, p))
              val memberSet = mutable.HashSet.empty[FullIri]
              memberSet.addAll(members)
              siblings != memberSet
            }
          }
        }
        onEachMember.put(a, java.lang.Boolean.valueOf(result))
        result
      }
    }

    private val onEachMember = java.util.IdentityHashMap[DisjointClasses, java.lang.Boolean]()

    /** The classes each property is attached to through `rdfs:domain`. */
    private lazy val domainClassesOf: mutable.HashMap[FullIri, mutable.ArrayBuffer[FullIri]] = {
      val out = mutable.HashMap.empty[FullIri, mutable.ArrayBuffer[FullIri]]
      slotsByDomain.foreachEntry { (c, properties) =>
        properties.foreach(p => out.getOrElseUpdate(p, mutable.ArrayBuffer.empty).addOne(c))
      }
      out
    }

    /** Adds "at least one value is a `range`" to a slot. Uses `has_member`, or an `all_of` entry if
      * `has_member` is already taken.
      */
    private def withMember(slot: SlotDefinition, range: Option[String]): SlotDefinition = {
      val member = AnonymousSlotExpression(range = range.map(Reference(_)))
      if (slot.hasMember.isEmpty) slot.copy(required = true, hasMember = Some(member))
      else if (slot.hasMember.contains(member) || slot.allOf.exists(_.hasMember.contains(member))) {
        slot
      } else slot.copy(allOf = slot.allOf :+ AnonymousSlotExpression(hasMember = Some(member)))
    }

    /** Turns a cardinality restriction into `slot_usage`, skipping what the slot already says. */
    private def cardinality(
        p: FullIri,
        bound: Bound,
        n: Int,
        functional: Boolean,
        restrict: (FullIri, SlotDefinition => SlotDefinition) => Unit,
    ): Unit = bound match {
      case Bound.Min =>
        if (n == 0) restrict(p, identity)
        else if (n == 1) restrict(p, _.copy(required = true))
        else restrict(p, _.copy(minimumCardinality = Some(n)))
      case Bound.Max =>
        if (n == 1 && functional) restrict(p, identity)
        else restrict(p, _.copy(maximumCardinality = Some(n)))
      case Bound.Exact =>
        if (n == 1) {
          if (functional) restrict(p, _.copy(required = true))
          else restrict(p, _.copy(required = true, maximumCardinality = Some(1)))
        } else restrict(p, _.copy(exactCardinality = Some(n)))
    }

    /** The individual's permissible value as it is in data (its alias, or else its text), if the
      * property's range is an enum that has it, or `null` otherwise.
      */
    private def enumValueText(p: FullIri, individual: FullIri): AliasedName = {
      val range = slotRanges.getOrElse(p, null)
      if ((range eq null) || range.range.isEmpty) null
      else {
        val e = enumByName.getOrElse(ElementName(range.range.get), null)
        if ((e ne null) && enumMemberSet(e).contains(individual))
          permissibleValueInData(e, individual)
        else null
      }
    }

    /** Enums by name. */
    private lazy val enumByName: mutable.HashMap[ElementName, FullIri] = {
      val out = mutable.HashMap.empty[ElementName, FullIri]
      enumClasses.foreach { e =>
        val name = names.getOrElse(e, null)
        if (name ne null) out.getOrElseUpdate(name, e)
      }
      out
    }

    /** The members of each enum, as a set. */
    private val enumMemberSets = mutable.HashMap.empty[FullIri, mutable.HashSet[FullIri]]

    private def enumMemberSet(e: FullIri): mutable.HashSet[FullIri] =
      enumMemberSets.getOrElseUpdate(e, mutable.HashSet.from(enumMembers(e).members))

    // Enums

    /** Permissible value texts by enum and member. */
    private lazy val pvTexts = mutable.HashMap.empty[FullIri, mutable.HashMap[FullIri, ValueText]]

    /** Original texts of the encoded permissible values, by enum and member. */
    private lazy val pvAliases = mutable.HashMap.empty[(FullIri, FullIri), AliasedName]

    /** Permissible value text: the `skos:notation` (where the generator writes it), else a label
      * that the IRI was built from (as `gen-owl` does), else the IRI's local name. A text with the
      * same base name as an earlier value of the enum gets a number, as element names do.
      */
    private def permissibleValueText(e: FullIri, member: FullIri): ValueText =
      pvTexts.getOrElseUpdate(e, permissibleValueTexts(e))(member)

    private def permissibleValueInData(e: FullIri, member: FullIri): AliasedName = {
      val text = permissibleValueText(e, member)
      pvAliases.getOrElse((e, member), AliasedName(text.verbatim))
    }

    private def permissibleValueTexts(e: FullIri): mutable.HashMap[FullIri, ValueText] = {
      val texts = mutable.HashMap.empty[FullIri, ValueText]
      val bases = mutable.HashSet.empty[String]
      // An empty base name is an error of its own, which a number would hide.
      def free(text: String) = {
        val base = Case.base(text)
        base.isEmpty || bases.add(base)
      }
      enumMembers(e).members.foreach { member =>
        val source = SourceName(ownText(e, member))
        val encoded = source.isEncoded
        val own: String =
          if (encoded) styled(source, config.permissibleValueStyle) else source.verbatim
        var text = own
        var n = 2
        while (!free(text)) {
          text = own + '_' + n
          n += 1
        }
        if (text != own) warn(RenamedPermissibleValue(iri = member, text = text))
        else if (encoded) pvAliases.update((e, member), AliasedName(source.verbatim))
        texts.update(member, ValueText(text))
      }
      texts
    }

    private def ownText(e: FullIri, member: FullIri): String = {
      val annotations = entriesOf(annotationsOf, member)
      var text: String = null
      annotations.foreach { a =>
        if ((text eq null) && a.property == notationProperty) {
          a.value match {
            case l: Literal => text = l.value
            case _ =>
          }
        }
      }
      if (text eq null) {
        annotations.foreach { a =>
          if ((text eq null) && a.property == Rdfs.label.full) {
            a.value match {
              case l: Literal => if (defaultMeaning(e, l.value) == member) text = l.value
              case _ =>
            }
          }
        }
      }
      if (text ne null) text
      else {
        val local = localName(member)
        if (local.isEncoded) local.verbatim else styled(local, config.permissibleValueStyle)
      }
    }

    private def defaultMeaning(e: FullIri, text: String): FullIri =
      Uri.synthetic(
        defaultNamespace,
        Case.baseToPascal(Case.base(names(e))) + "." + Case.base(text).toUpperCase(Locale.ROOT),
      ).iri

    private lazy val enums: mutable.ArrayBuffer[EnumDefinition] = {
      val out = mutable.ArrayBuffer.empty[EnumDefinition]
      enumClasses.foreach(e => if (!imported.contains(e)) out.addOne(buildEnum(e)))
      out
    }

    private def buildEnum(e: FullIri): EnumDefinition = {
      val members = enumMembers(e)
      val name = names(e)
      val doc = termDocumentation(e)
      val values = VectorMap.newBuilder[String, PermissibleValue]
      members.members.foreach { m =>
        val text = permissibleValueText(e, m).verbatim
        val alias = pvAliases.get((e, m))
        val notation = Literal(alias.getOrElse(text))
        val annotations = mutable.ArrayBuffer.empty[Annotation]
        entriesOf(annotationsOf, m).foreach { a =>
          if (a.property != notationProperty || a.value != notation) annotations.addOne(a)
        }
        val pvDoc = documentation(annotations)
        if (members.classes) entriesOf(subClassOf, m).foreach(s => take(s.axiom))
        else {
          entriesOf(assertionsByIndividual, m).foreach { a =>
            a.cls match {
              case n: ClassExpr.Named => if (n.iri == e) take(a)
              case _ =>
            }
          }
        }
        entriesOf(declarationsByIri, m).foreach(take)
        ensurePrefix(m)
        values.addOne(
          text -> pvDoc.metadata.applyTo(
            PermissibleValue(
              text = text,
              alias = alias,
              meaning = if (m != defaultMeaning(e, text)) Some(uri(m)) else None,
              annotations = pvDoc.annotations,
            ),
          ),
        )
      }
      val chosen = chooseParents(e, parentsOfEnum(e))
      // Named equivalents become mappings, as for classes.
      val exact = mutable.ArrayBuffer.empty[UriOrCurie]
      entriesOf(equivalents, e).foreach { x =>
        x.other match {
          case n: ClassExpr.Named =>
            take(x.axiom)
            ensurePrefix(n.iri)
            exact.addOne(uri(n.iri))
          case _ =>
        }
      }
      doc.metadata.applyTo(
        EnumDefinition(
          name = name,
          alias = naming.alias(e, NameGroup.Class),
          enumUri = explicitIri(e, NameGroup.Class),
          permissibleValues = values.result(),
          isA = if (chosen.isA ne null) Some(Reference(chosen.isA)) else None,
          mixins = references(chosen.mixins),
          annotations = doc.annotations,
        ),
      ).copy(exactMappings = sorted(doc.metadata.exactMappings, exact))
    }

    /** The enums and classes an enum is a subclass of. */
    private def parentsOfEnum(e: FullIri): mutable.ArrayBuffer[FullIri] = {
      val out = mutable.ArrayBuffer.empty[FullIri]
      entriesOf(subClassOf, e).foreach { x =>
        x.sup match {
          case n: ClassExpr.Named =>
            val p = n.iri
            val wellKnown = wellKnownClasses(p)
            if (names.contains(p) || wellKnown) {
              take(x.axiom)
              if (!wellKnown) out.addOne(p)
            }
          case _ =>
        }
      }
      out
    }

    // The schema

    private def schemaName: String =
      if (config.name.isDefined) config.name.get
      else {
        val it = ontology.annotations.iterator
        while (it.hasNext) {
          val a = it.next()
          if (a.property == Rdfs.label.full) {
            a.value match {
              case l: Literal => if (l.value.matches("[A-Za-z_][A-Za-z0-9_-]*")) return l.value
              case _ =>
            }
          }
        }
        naming.defaultPrefix
      }

    /** The term an axiom is about, or `null` if there is none. */
    private def subjectOf(a: Axiom): FullIri = a match {
      case x: SubClassOf =>
        x.sub match {
          case n: ClassExpr.Named => n.iri
          case _ => null
        }
      case x: EquivalentClasses =>
        val named = x.operands.find(_.isInstanceOf[ClassExpr.Named])
        if (named.isDefined) named.get.asInstanceOf[ClassExpr.Named].iri else null
      case x: DisjointUnion => x.cls
      case x: HasKey =>
        x.cls match {
          case n: ClassExpr.Named => n.iri
          case _ => null
        }
      case x: Domain => x.property
      case x: Range => x.property
      case x: Characteristic => x.property
      case x: SubPropertyOf => x.sub
      case x: EquivalentProperties => if (x.operands.nonEmpty) x.operands.head else null
      case x: PropertyChain => x.sup
      case x: DatatypeDefinition => x.datatype
      case _ => null
    }

    /** True if the ontology says anything about the term besides using it. `rdfs:isDefinedBy`
      * doesn't count.
      */
    private def saysSomethingAbout(iri: FullIri): Boolean =
      entriesOf(annotationsOf, iri).exists(_.property != Rdfs.isDefinedBy.full) ||
        subClassOf.contains(iri) ||
        equivalents.contains(iri) || keysByClass.contains(iri) || domains.contains(iri) ||
        ranges.contains(iri) || characteristicsOf.contains(iri) || superProperties.contains(iri) ||
        equivalentProperties.contains(iri) || enumMembers.contains(iri) ||
        datatypeDefinitions.contains(iri)

    /** Drops the ranges that make a class inherit unrelated ranges for a slot. OWL applies all of
      * them, but LinkML only lets a class narrow an inherited range.
      */
    private def withoutUnrelatedRanges(schema: SchemaDefinition): SchemaDefinition = {
      var current = schema
      var done = false
      while (!done) {
        val loaded = SchemaView.loadImports(current, base, schemas).getOrElse(null)
        if (loaded eq null) return current
        val sv = SchemaView(current +: loaded)
        val classes = current.classes
        // The origin and slot of each range to drop, with a class that inherits it
        val drops = mutable.LinkedHashMap.empty[(String, String), (String, String, String)]
        val origins = mutable.HashMap.empty[(String, String), String]
        classes.keysIterator.foreach { className =>
          val cls = sv.classes(ClassName(className))
          val parents = cls.parents
          if (parents.lengthCompare(1) > 0 || cls.cls.slotUsage.nonEmpty) {
            cls.derivedAttributes.foreachEntry { (slot, own) =>
              parents.foreach { parent =>
                val inherited = parent.derivedAttributes.getOrElse(slot, null)
                if (
                  (inherited ne null) && (own ne inherited) && !own.hasRangeDerivedFrom(inherited)
                ) {
                  val origin = rangeOrigin(classes, className, slot, origins)
                  if (origin.nonEmpty && !drops.contains((origin, slot))) {
                    drops.update(
                      (origin, slot),
                      (className, rangeText(own), rangeText(inherited)),
                    )
                  }
                }
              }
            }
          }
        }
        if (drops.isEmpty) done = true
        else {
          val changed = mutable.HashMap.empty[String, ClassDefinition]
          drops.foreachEntry { case ((origin, slot), (subclass, range, otherRange)) =>
            val c = changed.getOrElse(origin, classes(origin))
            val usage = c.slotUsage(slot).copy(range = None, anyOf = Nil)
            val restriction = rangeRestrictions.getOrElse((origin, slot), null)
            warn(
              UnrelatedInheritedRange(
                className = origin,
                property = slot,
                range = range,
                subclass = subclass,
                otherRange = otherRange,
              ),
            )
            changed.update(
              origin,
              c.copy(
                slotUsage =
                  if (usage == SlotDefinition(name = slot)) c.slotUsage - slot
                  else c.slotUsage.updated(slot, usage),
                notes =
                  if (restriction eq null) c.notes else c.notes :+ PlainText(s"OWL: $restriction"),
              ),
            )
          }
          current = current.copy(classes = classes.map((n, c) => n -> changed.getOrElse(n, c)))
        }
      }
      current
    }

    /** The class whose `slot_usage` gives `slot` its range in `className`, in merge order, or `""`
      * if no class of this schema does. Caches the answers in `origins`.
      */
    private def rangeOrigin(
        classes: collection.Map[String, ClassDefinition],
        className: String,
        slot: String,
        origins: mutable.HashMap[(String, String), String],
    ): String = origins.getOrElse(
      (className, slot), {
        val c = classes.getOrElse(className, null)
        val found =
          if (c eq null) ""
          else {
            val usage = c.slotUsage.getOrElse(slot, null)
            if ((usage ne null) && (usage.range.isDefined || usage.anyOf.nonEmpty)) className
            else {
              val parents = c.mixins.iterator.map(_.value) ++ c.isA.iterator.map(_.value)
              var found = ""
              while (found.isEmpty && parents.hasNext)
                found = rangeOrigin(classes, parents.next(), slot, origins)
              found
            }
          }
        origins.update((className, slot), found)
        found
      },
    )

    /** The ranges that a slot allows, joined with " or ". */
    private def rangeText(slot: SlotView): String = {
      val s = slot.slot
      if (s.range.isEmpty && s.anyOf.isEmpty) slot.derivedRange.value
      else
        (s.range.iterator.map(_.value) ++ s.anyOf.iterator.flatMap(_.range).map(_.value))
          .mkString(" or ")
    }

    def result: Result = {
      // Build everything first, since building registers the prefixes the schema needs.
      val builtTypes = types
      val builtSlots = slots
      val builtClasses = classDefinitions
      val builtEnums = enums
      val name = schemaName
      // Skip the VANN preferred namespace and prefix: the schema's default prefix covers them.
      val schemaDocAnnotations = mutable.ArrayBuffer.empty[Annotation]
      ontology.annotations.foreach { a =>
        if (
          a.property != vann + "preferredNamespaceUri" &&
          a.property != vann + "preferredNamespacePrefix"
        ) schemaDocAnnotations.addOne(a)
      }
      val doc = reader.ontologyDocumentation(schemaDocAnnotations)
      // Statements about imported terms are dropped. The imported schema defines those terms.
      val importedIris = imported.keysIterator.toArray
      java.util.Arrays.sort(importedIris, Ordering.String)
      importedIris.foreach { iri =>
        if (saysSomethingAbout(iri)) {
          warn(StatementAboutImportedTerm(term = short(iri)))
        }
      }
      val importedNames = mutable.HashSet.empty[String]
      imported.valuesIterator.foreach(t => importedNames.addOne(t.name))
      val keptClasses = mutable.ArrayBuffer.empty[ClassDefinition]
      builtClasses.foreach(c => if (!importedNames(c.name)) keptClasses.addOne(c))
      val keptSlots = mutable.ArrayBuffer.empty[SlotDefinition]
      builtSlots.foreach(s => if (!importedNames(s.name)) keptSlots.addOne(s))
      // Keep a type only if it is used or declared. Others appear only in dropped axioms.
      val usedTypes = mutable.HashSet.empty[String]
      def useRangesIn(s: SlotDefinition): Unit = {
        if (s.range.isDefined) usedTypes.addOne(s.range.get.value)
        s.anyOf.foreach(x => if (x.range.isDefined) usedTypes.addOne(x.range.get.value))
        if (s.hasMember.isDefined && s.hasMember.get.range.isDefined) {
          usedTypes.addOne(s.hasMember.get.range.get.value)
        }
        s.allOf.foreach { x =>
          if (x.hasMember.isDefined && x.hasMember.get.range.isDefined) {
            usedTypes.addOne(x.hasMember.get.range.get.value)
          }
        }
      }
      keptSlots.foreach(useRangesIn)
      keptClasses.foreach { c =>
        c.slotUsage.valuesIterator.foreach(useRangesIn)
        c.attributes.valuesIterator.foreach(useRangesIn)
      }
      builtTypes.foreach(t => if (t.typeof.isDefined) usedTypes.addOne(t.typeof.get.value))
      val keptTypes = mutable.ArrayBuffer.empty[TypeDefinition]
      builtTypes.foreach { t =>
        if (
          usedTypes(t.name) ||
          naming.iriOf.get(ElementName(t.name)).exists(isDeclared(_, EntityKind.Datatype))
        ) keptTypes.addOne(t)
      }
      def isAny(s: SlotDefinition) =
        s.range.exists(_.value == anyClass) || s.anyOf.exists(_.range.exists(_.value == anyClass))
      val usesAny = keptSlots.exists(isAny) || keptClasses.exists(c =>
        c.slotUsage.valuesIterator.exists(isAny) || c.attributes.valuesIterator.exists(isAny),
      )

      // Warn about every axiom that was not used.
      foreachUnhandled {
        case _: Declaration =>
        // A declaration alone is not worth reporting.
        case a if {
              val subject = subjectOf(a)
              (subject ne null) && imported.contains(subject)
            } =>
        case a: ClassAssertion =>
          if (!enumIndividuals(a.individual)) {
            warn(IndividualOutsideEnum(individual = a.individual, classExpression = render(a.cls)))
          }
        case a: PropertyAssertion =>
          warn(IndividualPropertyValue(individual = a.individual, property = a.property))
        case a: SubClassOf => warn(InexpressibleClassAxiom(axiom = render(a)))
        case a: DisjointProperties =>
          warn(
            UnimplementedAxiom(
              axiomType = a.productPrefix,
              axiom = render(a),
              feature = "`disjoint_with`",
            ),
          )
        case a: DisjointClasses if a.operands.forall(_.isInstanceOf[ClassExpr.Named]) =>
          warn(
            UnimplementedAxiom(
              axiomType = a.productPrefix,
              axiom = render(a),
              feature = "`disjoint_with`",
            ),
          )
        case a => warn(InexpressibleAxiom(axiomType = a.productPrefix, axiom = render(a)))
      }
      val unparsedCounts = mutable.HashMap.empty[FullIri, Int]
      unparsed.foreach { t =>
        val p = t.pred.full
        unparsedCounts.update(p, unparsedCounts.getOrElse(p, 0) + 1)
      }
      val unparsedProperties = unparsedCounts.keysIterator.toArray
      java.util.Arrays.sort(unparsedProperties, Ordering.String)
      unparsedProperties.foreach { p =>
        warn(NonOwlRdf(predicate = p, tripleCount = unparsedCounts(p)))
      }

      if (!UriCurieValidator.isValidUri(schemaId))
        throw new SchemaConversionException(
          s"The schema id <$schemaId> isn't a valid URI. Set another one with `--schema-id`, or " +
            "with `schema_id` in the config",
        )
      val declaredPrefixes = VectorMap.newBuilder[String, Prefix]
      naming.declared.foreach(e => declaredPrefixes.addOne(e._1 -> Prefix(e._1, Uri(e._2))))
      val imports = Vector.newBuilder[UriOrCurie]
      imports.addOne(Uri(linkmlNs.concat("types")))
      // Import `Any` from LinkML so schemas that import each other don't each define their own.
      if (usesAny) imports.addOne(Uri(linkmlNs.concat("extended_types")))
      importRefs.foreach(r => imports.addOne(importOf(r)))
      val classMap = VectorMap.newBuilder[String, ClassDefinition]
      keptClasses.foreach(c => classMap.addOne(c.name -> c))
      val slotMap = VectorMap.newBuilder[String, SlotDefinition]
      keptSlots.foreach(s => slotMap.addOne(s.name -> s))
      val enumMap = VectorMap.newBuilder[String, EnumDefinition]
      builtEnums.foreach(e => if (!importedNames(e.name)) enumMap.addOne(e.name -> e))
      val typeMap = VectorMap.newBuilder[String, TypeDefinition]
      keptTypes.foreach(t => typeMap.addOne(t.name -> t))
      val schema = withoutUnrelatedRanges(
        doc.metadata.copy(
          version = doc.metadata.version.orElse(ontology.versionIri),
          inLanguage = doc.metadata.inLanguage.orElse(reader.language),
        ).applyTo(
          SchemaDefinition(
            id = Uri(schemaId),
            name = name,
            prefixes = declaredPrefixes.result(),
            defaultPrefix = Some(naming.defaultPrefix),
            defaultRange = Some(Reference("string")),
            imports = imports.result(),
            classes = classMap.result(),
            slotDefinitions = slotMap.result(),
            enums = enumMap.result(),
            types = typeMap.result(),
            annotations = doc.annotations,
          ),
        ),
      )
      // Keep only used prefixes. Some were made for terms that ended up not needing one, such as
      // imported terms.
      // The id and the namespaces are of type `uri`, so they are written in full.
      val used = mutable.HashSet.empty[String]
      addPrefixesIn(schema.copy(id = Uri(""), prefixes = VectorMap.empty), used)
      used.addAll(config.prefixMap.keysIterator)
      used.addOne(naming.defaultPrefix)
      val prefixes = schema.prefixes.filter(e => used(e._1))
      prefixes.valuesIterator.foreach { p =>
        val ns = p.prefixReference.original
        if (!UriCurieValidator.isValidUri(ns))
          throw new SchemaConversionException(
            s"The namespace <$ns> of the prefix '${p.prefixPrefix}' isn't a valid URI",
          )
      }
      Result(schema.copy(prefixes = prefixes), warnings.report)
    }

    /** Adds the prefixes of the CURIEs anywhere in a value, and of the URIs that are written as
      * CURIEs.
      */
    private def addPrefixesIn(value: Any, out: mutable.HashSet[String]): Unit = value match {
      case u: Uri =>
        val p = naming.prefixOrNull(u.iri)
        if (p ne null) out.addOne(p)
      case c: Curie => out.addOne(beforeColon(c.original))
      // Text can be a CURIE too, such as the key of an annotation.
      case t: String => if (t.indexOf(':') > 0) out.addOne(beforeColon(t))
      case m: collection.Map[?, ?] =>
        m.foreach { e =>
          addPrefixesIn(e._1, out)
          addPrefixesIn(e._2, out)
        }
      case i: Iterable[?] => i.foreach(addPrefixesIn(_, out))
      case o: Option[?] => if (o.isDefined) addPrefixesIn(o.get, out)
      case p: Product => p.productIterator.foreach(addPrefixesIn(_, out))
      case _ =>
    }

    // Rendering what could not be imported

    private def short(iri: FullIri): String = curie(iri, record = false)

    private val render = OwlRender(short)
  }
}
