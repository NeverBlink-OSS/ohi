package eu.neverblink.linkml.generator.shacl

import eu.neverblink.linkml.generator.options.{
  NameStyle,
  OwlImportConfig,
  RdfFormat,
  ShaclImporterOptions,
}
import eu.neverblink.linkml.generator.{ImportWarnings, SchemaImporter}
import eu.neverblink.linkml.generator.SchemaImporter.Result
import eu.neverblink.linkml.generator.importwarnings.*
import eu.neverblink.linkml.generator.owl.{
  Annotation as OwlAnnotation,
  Ontology,
  OwlAnnotationReader,
  OwlImportNames,
}
import eu.neverblink.linkml.generator.owl.OwlImportNames.NameGroup
import eu.neverblink.linkml.generator.owl.config.OwlImportConfigs.metadataSources
import eu.neverblink.linkml.generator.util.Datatypes.{builtInTypes, derivedTypes}
import eu.neverblink.linkml.generator.util.{
  IriNode,
  PrefixDeclarations,
  SourceName,
  UniqueNames,
  full,
}
import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.rdf.*
import eu.neverblink.linkml.runtime.*
import eu.neverblink.linkml.schemaview.{Case, ClassName, ElementName, SchemaView, SlotName}
import eu.neverblink.linkml.validation.SchemaFatal

import java.io.InputStream
import java.util.{BitSet, Locale}

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Reads SHACL shapes (Turtle or N-Triples) and turns them into a LinkML schema.
  *
  * Anything that can't be imported is listed in [[SchemaImporter.Result.warnings]].
  */
class ShaclImporter extends SchemaImporter[ShaclImporterOptions] {

  override protected def defaultOptions: ShaclImporterOptions = ShaclImporterOptions()

  override def importWithWarnings(
      in: InputStream,
      options: ShaclImporterOptions = ShaclImporterOptions(),
  ): Result = {
    val graph = Graph.Builder()
    options.inputFormat match {
      case RdfFormat.Ttl => TurtleParser.parse(in, graph)
      case RdfFormat.Nt => NTriplesParser.parse(in, graph)
    }
    // LinkML has no empty prefix, so skip it.
    val prefixes = graph.namespaces.filter(_.prefix.nonEmpty).map(n => n.prefix -> n.name)
    ShaclConversion(graph.result(), prefixes, options).result
  }

  /** Import shapes that are already parsed. */
  def importTriples(
      triples: IndexedSeq[Triple],
      options: ShaclImporterOptions = ShaclImporterOptions(),
  ): Result = ShaclConversion(Graph(triples), Nil, options).result

  /** The schema imports only LinkML's own schemas, which are built in. */
  override def load(
      schema: SchemaDefinition,
      options: ShaclImporterOptions = ShaclImporterOptions(),
  ): Either[Seq[SchemaFatal], SchemaView] =
    SchemaView.loadSchemaView(schema)
}

private final class ShaclConversion(
    graph: Graph,
    documentPrefixes: Seq[(String, String)],
    options: ShaclImporterOptions,
) {
  import ShaclConversion.*

  private val warnings = ImportWarnings()
  import warnings.warn

  private val triples = graph.triples

  /** The prefixes of the document, then those of `sh:declare`, which N-Triples needs, as it has
    * none of its own.
    */
  private val prefixes: Seq[(String, String)] = {
    val declared = Vector.newBuilder[(String, String)]
    triples.indices.foreach { i =>
      triples(i) match {
        case Triple(_, Shacl.declare, b: AnyBlankNode) if !graph.isUsed(i) =>
          val prefix = PrefixDeclarations.read(graph, b)
          if (prefix ne null) {
            graph.use(i)
            declared.addOne(prefix)
          }
        case _ =>
      }
    }
    documentPrefixes ++ declared.result()
  }

  // ---- Reading triples
  //
  // A reader marks the triples it reads in a `BitSet`, and `commit` marks them as used in the
  // graph. A reader that gives up doesn't commit, so its triples are reported as not imported.

  /** Indices of the triples about `s` with predicate `p` that nothing has read yet. */
  private def unread(s: Resource, p: Iri, read: BitSet): mutable.ArrayBuffer[Int] = {
    val out = mutable.ArrayBuffer.empty[Int]
    graph.about(s).foreach { i =>
      if (!graph.isUsed(i) && !read.get(i) && triples(i).pred == p) out.addOne(i)
    }
    out
  }

  /** The objects of the unread triples about `s` with predicate `p`, which are now read. */
  private def take(s: Resource, p: Iri, read: BitSet): Seq[Node] =
    unread(s, p, read).map { i =>
      read.set(i)
      triples(i).obj
    }.toSeq

  /** The index of the first unread triple about `s` with predicate `p`, or -1. */
  private def firstUnread(s: Resource, p: Iri, read: BitSet): Int = {
    val about = graph.about(s)
    var k = 0
    while (k < about.length) {
      val i = about(k)
      if (!graph.isUsed(i) && !read.get(i) && triples(i).pred == p) return i
      k += 1
    }
    -1
  }

  /** The object of the first unread triple about `s` with predicate `p`, which is now read, or
    * `null`. The other triples are left unread.
    */
  private def takeOne(s: Resource, p: Iri, read: BitSet): Node = takeIf(s, p, read)(_ => true)

  /** Like [[takeOne]], but reads the triple only if `accept` is true for its object. */
  private def takeIf(s: Resource, p: Iri, read: BitSet)(accept: Node => Boolean): Node = {
    val i = firstUnread(s, p, read)
    if (i < 0 || !accept(triples(i).obj)) null
    else {
      read.set(i)
      triples(i).obj
    }
  }

  /** The objects of all triples about `s` with predicate `p`, read or not. */
  private def objects(s: Resource, p: Iri): Seq[Node] = {
    val out = Vector.newBuilder[Node]
    graph.about(s).foreach(i => if (triples(i).pred == p) out.addOne(triples(i).obj))
    out.result()
  }

  private def has(s: Resource, p: Iri, o: Node): Boolean =
    graph.about(s).exists(i => triples(i).pred == p && triples(i).obj == o)

  private def hasAny(s: Resource, p: Iri): Boolean = graph.about(s).exists(triples(_).pred == p)

  /** Reads the triple `s p o`, if it is there. */
  private def takeTriple(s: Resource, p: Iri, o: Node, read: BitSet): Unit = {
    takeIf(s, p, read)(_ == o)
    ()
  }

  /** The members of the RDF list at `node`, whose triples are now read, or None if it is not a
    * list.
    */
  private def listOf(node: Node, read: BitSet): Option[Seq[Node]] = {
    val touched = IntBuffer()
    val members = graph.list(node, touched)
    if (members.isDefined) touched.foreach(read.set)
    members
  }

  private def commit(read: BitSet): Unit = {
    var i = read.nextSetBit(0)
    while (i >= 0) {
      graph.use(i)
      i = read.nextSetBit(i + 1)
    }
  }

  private def intOf(n: Node): Option[Int] = n match {
    case Literal(v, _) => v.strip.toIntOption
    case _ => None
  }

  private def stringOf(n: Node): Option[String] = n match {
    case Literal(v, _) => Some(v)
    case _ => None
  }

  /** The text of the literals: a plain text, or a text per language. */
  private def textOf(values: Seq[Node]): Option[LocalizedText] = {
    val plain = values.collectFirst { case Literal(v, _) => v }
    if (plain.isDefined) plain.map(PlainText.apply)
    else {
      val languages = values.collect { case LanguageLiteral(v, l) => l -> v }
      Option.when(languages.nonEmpty)(MultilingualText(languages.toMap))
    }
  }

  // ---- The shapes

  private def isTopLevel(s: Resource): Boolean = s match {
    case b: AnyBlankNode => !graph.isObject(b)
    case _ => true
  }

  private def isNodeShape(s: Resource): Boolean =
    has(s, Rdf.`type`, Shacl.NodeShape) || hasAny(s, Shacl.targetClass) ||
      (hasAny(s, Shacl.property) && !hasAny(s, Shacl.path))

  /** The IRI of the shapes graph, which SHACL has no term for: the `owl:Ontology`, or else the IRI
    * with the prefixes of SHACL-SPARQL, the subject of `sh:declare` or the value of `sh:prefixes`.
    * Its annotations are the schema's.
    */
  private val ontologyIri: Option[FullIri] = {
    def subjects = (0 until graph.subjectCount).iterator.map(graph.subjectAt(_).subject)
    subjects.collectFirst { case i: Iri if has(i, Rdf.`type`, Owl.Ontology) => i.full }
      .orElse(subjects.collectFirst {
        case i: Iri if objects(i, Shacl.declare).nonEmpty => i.full
      })
      .orElse(triples.collectFirst { case Triple(_, Shacl.prefixes, IriNode(i)) => i })
  }

  /** IRIs that `sh:path`, `sh:class`, `sh:datatype` and `sh:group` refer to. */
  private val (pathIris, referencedClasses, datatypes, groupIris) = {
    val paths = mutable.LinkedHashSet.empty[FullIri]
    val classes = mutable.LinkedHashSet.empty[FullIri]
    val datatypes = mutable.LinkedHashSet.empty[FullIri]
    val groups = mutable.LinkedHashSet.empty[FullIri]
    triples.foreach {
      case Triple(_, Shacl.path, IriNode(p)) => paths.addOne(p)
      case Triple(_, Shacl.`class`, IriNode(c)) => classes.addOne(c)
      case Triple(_, Shacl.datatype, IriNode(d)) => datatypes.addOne(d)
      case Triple(_, Shacl.group, IriNode(g)) => groups.addOne(g)
      case _ =>
    }
    (paths.toSeq, classes.toSeq, datatypes.toSeq, groups.toSeq)
  }

  /** Whether the IRI is a datatype, which some shapes use as a class, such as
    * `sh:class xsd:duration` or `sh:targetClass xsd:hexBinary`. A datatype can also be a subclass
    * of an XSD one.
    */
  private def isDatatype(iri: FullIri): Boolean =
    datatypeIris.getOrElseUpdate(iri, findDatatype(iri))

  private val datatypeIris = mutable.HashMap.empty[FullIri, Boolean]

  private def findDatatype(iri: FullIri): Boolean =
    datatypes.contains(iri) || iri.startsWith(XmlSchema.prefix) || iri == Rdf.langString.value ||
      has(Iri(iri), Rdf.`type`, Rdfs.Datatype) ||
      objects(Iri(iri), Rdfs.subClassOf).exists {
        case IriNode(p) => p.startsWith(XmlSchema.prefix)
        case _ => false
      }

  /** The node shapes that become classes, with the IRI of their class: the first `sh:targetClass`,
    * or the shape itself.
    */
  private val nodeShapes: Seq[(Resource, FullIri)] =
    (0 until graph.subjectCount).flatMap { k =>
      val s = graph.subjectAt(k).subject
      if (!isTopLevel(s) || !isNodeShape(s)) None
      else
        objects(s, Shacl.targetClass).collectFirst { case IriNode(c) => c }
          .orElse(s match {
            case IriNode(i) => Some(i)
            case _ => None
          })
          .map(s -> _)
    }

  /** The class IRIs of the shapes, in order of their first shape. A shape that targets a datatype
    * checks nothing, as literals can't be targets, so it is left unread.
    */
  private val shapeClassIris: Seq[FullIri] =
    nodeShapes.map(_._2).filterNot(c => anyValue(c) || isDatatype(c)).distinct

  private val shapeClassSet: Set[FullIri] = shapeClassIris.toSet

  /** Classes without a shape: those that the graph types as `rdfs:Class` or `owl:Class`, and their
    * parents by `rdfs:subClassOf`.
    */
  private val rdfsClassIris: Seq[FullIri] = {
    val known = mutable.LinkedHashSet.from(shapeClassIris)
    triples.foreach {
      case Triple(IriNode(c), Rdf.`type`, Rdfs.Class | Owl.Class)
          if !anyValue(c) && !isDatatype(c) =>
        known.addOne(c)
      case _ =>
    }
    val queue = mutable.Queue.from(known)
    while (queue.nonEmpty)
      objects(Iri(queue.dequeue()), Rdfs.subClassOf).foreach {
        case IriNode(p) if !anyValue(p) && !isDatatype(p) && known.add(p) => queue.enqueue(p)
        case _ =>
      }
    known.toSeq.drop(shapeClassIris.size)
  }

  private val classIris: Seq[FullIri] = shapeClassIris ++ rdfsClassIris

  private val classIriSet: Set[FullIri] = classIris.toSet

  /** The class of each node shape that is an IRI, for `sh:node`. */
  private val classOfShape: Map[Resource, FullIri] = nodeShapes.toMap

  private val naming: OwlImportNames = {
    val ownTerms = classIris ++ pathIris
    // Gives the warnings CURIEs, also for N-Triples
    val vocabularies = Seq(Shacl.path, Rdf.`type`, Rdfs.label, Owl.Class).map(_.full)
    OwlImportNames(
      Ontology(iri = ontologyIri, prefixes = prefixes),
      OwlImportConfig(),
      ownTerms,
      ownTerms ++ referencedClasses ++ datatypes ++ groupIris ++ vocabularies,
      warn,
    )
  }
  naming.name(
    classIris ++ referencedClasses.filterNot(c => anyValue(c) || isDatatype(c)),
    NameGroup.Class,
    NameStyle.Keep,
  )
  naming.name(pathIris ++ groupIris, NameGroup.Slot, NameStyle.Keep)

  private def className(iri: FullIri): ClassName =
    if (anyValue(iri)) anyClass else ClassName.narrow(naming.names(iri))

  private def slotName(iri: FullIri): SlotName = naming.slotNames(iri)

  // ---- Ranges

  /** Classes that `sh:class` refers to, which have no shape, by IRI. */
  private val declaredClasses = mutable.LinkedHashMap.empty[FullIri, ClassDefinition]

  private val types = mutable.LinkedHashMap.empty[FullIri, TypeDefinition]

  /** The class of `sh:class`. */
  private def classRange(iri: FullIri): ClassName = {
    val name = className(iri)
    if (name != anyClass && !classIriSet(iri) && !declaredClasses.contains(iri))
      // Nothing is known about it, so it allows any slot
      declaredClasses(iri) = ClassDefinition(
        name = name,
        alias = naming.alias(iri, NameGroup.Class),
        classUri = naming.explicitIri(iri, NameGroup.Class),
        extraSlots = Some(ExtraSlotsExpression(allowed = Some(true))),
      )
    name
  }

  /** The type of `sh:datatype`: a built-in one, or a new one based on the closest built-in type.
    *
    * @param bounds
    *   The datatype of `sh:minInclusive` or `sh:maxInclusive` of the same shape, if it has one. The
    *   generator writes bounds with the XSD datatype of the type's base.
    */
  private def typeRange(iri: FullIri, bounds: Option[FullIri] = None): String =
    builtInTypes.getOrElse(
      iri, {
        if (!types.contains(iri)) {
          val read = BitSet()
          takeTriple(Iri(iri), Rdf.`type`, Rdfs.Datatype, read)
          // The built-in type that the datatype is a subclass of
          val parent = takeIf(Iri(iri), Rdfs.subClassOf, read) {
            case IriNode(p) => builtInTypes.contains(p) || derivedTypes.contains(p)
            case _ => false
          }
          commit(read)
          naming.name(Seq(iri), NameGroup.Type, NameStyle.Keep)
          val parentType = Option(parent).collect { case IriNode(p) => p }
            .flatMap(p => builtInTypes.get(p).orElse(derivedTypes.get(p)))
          val base =
            derivedTypes.get(iri).orElse(parentType).orElse(bounds.flatMap(builtInTypes.get))
              .getOrElse("string")
          types(iri) = TypeDefinition(
            name = naming.names(iri),
            alias = naming.alias(iri, NameGroup.Type),
            typeof = Some(Reference(base)),
            typeUri = Some(naming.uri(iri)),
          )
        }
        types(iri).name
      },
    )

  /** Enums by the IRIs of their values. */
  private val enums = mutable.LinkedHashMap.empty[Seq[FullIri], EnumDefinition]

  /** The enum with these values. The generator writes a value without a `meaning` as
    * `<default namespace><Enum>.<VALUE>`, so the name and the texts come from there if they can,
    * and else from the slot's name and the local names of the IRIs.
    */
  private def enumRange(values: Seq[FullIri], slot: String): String =
    enums.getOrElseUpdate(
      values, {
        val ns = naming.defaultNamespace
        // Only if LinkML derives the same IRI from the two parts
        def synthetic(iri: FullIri): Option[(String, String)] =
          if (!iri.startsWith(ns)) None
          else
            iri.substring(ns.length) match {
              case syntheticValue(e, v)
                  if e == Case.baseToPascal(Case.base(e)) &&
                    v == Case.base(v).toUpperCase(Locale.ROOT) =>
                Some((e, v))
              case _ => None
            }
        val wanted = values.flatMap(synthetic).headOption.map(_._1)
          .getOrElse(Case.baseToPascal(Case.base(slot)).concat("Enum"))
        // Name it like a class, with an IRI of its own, so its name clashes with no other.
        var n = 1
        var iri = FullIri(ns.concat(wanted))
        while (naming.names.contains(iri)) {
          n += 1
          iri = FullIri(s"$ns${wanted}_$n")
        }
        naming.name(Seq(iri), NameGroup.Class, NameStyle.Keep)
        val name = naming.names(iri)
        val texts = UniqueNames()
        val pvs = values.map { v =>
          val own = synthetic(v).filter(_._1 == name).map(_._2)
          val local = OwlImportNames.localName(v)
          val wanted = own.fold(OwlImportNames.styled(local, NameStyle.Keep))(ElementName.apply)
          val text = texts(wanted)
          val alias =
            Option.when(own.isEmpty && text == wanted && local.isEncoded)(local.verbatim)
          // A value whose IRI LinkML derives from its text keeps no `meaning`
          val meaning = if (own.contains(text)) None else Some(naming.uri(v))
          text -> PermissibleValue(text = text, alias = alias, meaning = meaning)
        }
        EnumDefinition(name = name, permissibleValues = VectorMap.from(pvs))
      },
    ).name

  /** Nesting depth of the boolean expression being read. */
  private var depth = 0

  /** Runs `read`, or returns no members if they would be deeper than [[MaxDepth]]. */
  private def deeper[A](read: => Seq[A]): Seq[A] =
    if (depth >= MaxDepth) Nil
    else {
      depth += 1
      try read
      finally depth -= 1
    }

  // ---- Property shapes

  /** The value constraints of a shape: its range, `pattern`, bounds, `sh:in` and its boolean
    * expressions. Members of `sh:or` and the like are read with it, as values of the same slot.
    *
    * @param slot
    *   Name of the slot, for the name of an enum
    */
  private def readValues(node: Resource, slot: String, read: BitSet): AnonymousSlotExpression = {
    var e = AnonymousSlotExpression()
    val datatype = takeIf(node, Shacl.datatype, read)(_.isInstanceOf[Iri])
    val langOr = if (datatype eq null) takeIf(node, Shacl.or, read)(isLangStringList) else null
    if (langOr ne null) listOf(langOr, read).foreach(_.foreach {
      case m: Resource =>
        take(m, Shacl.datatype, read)
      case _ =>
    })
    val cls = takeIf(node, Shacl.`class`, read)(_.isInstanceOf[Iri])
    val shape = takeIf(node, Shacl.node, read) {
      case r: Resource => classOfShape.contains(r)
      case _ => false
    }
    val nodeKind = objects(node, Shacl.nodeKind).headOption.orNull
    // LinkML lists only IRIs, texts, or one integer. Any other list is left unread.
    val in = takeIf(node, Shacl.in, read) { n =>
      graph.list(n, null).exists { vs =>
        vs.forall(_.isInstanceOf[Iri]) || vs.forall {
          case l: Literal => holdsStrings(l.datatype.full)
          case _ => false
        } || (vs match {
          case Seq(Literal(v, d)) => integerTypes(d.full) && v.strip.toIntOption.isDefined
          case _ => false
        })
      }
    }
    val inValues = if (in eq null) Nil else listOf(in, read).get
    val inIris = inValues.collect { case IriNode(v) => v }
    val inLiterals = inValues.collect { case l: Literal => l }
    def kind(expected: Iri): Unit = takeTriple(node, Shacl.nodeKind, expected, read)
    // A class reference in LinkML is an IRI, or a blank node if inlined
    def referenceKind(): Unit = {
      takeIf(node, Shacl.nodeKind, read)(k => k == Shacl.BlankNodeOrIRI || k == Shacl.IRI)
      ()
    }
    val range: String =
      if (datatype ne null) {
        kind(Shacl.Literal)
        val bounds = (objects(node, Shacl.minInclusive) ++ objects(node, Shacl.maxInclusive))
          .collectFirst { case l: Literal => l.datatype.full }
        typeRange(datatype.asInstanceOf[Iri].full, bounds)
      } else if (langOr ne null) {
        kind(Shacl.Literal)
        "langstring"
      } else if (cls ne null) {
        val c = cls.asInstanceOf[Iri].full
        if (isDatatype(c)) typeRange(c)
        else {
          referenceKind()
          classRange(c)
        }
      } else if (shape != null) {
        referenceKind()
        className(classOfShape(shape.asInstanceOf[Resource]))
      } else if ((in ne null) && inLiterals.isEmpty && nodeKind != Shacl.IRI)
        enumRange(inIris, slot)
      else if (nodeKind == Shacl.IRI) {
        kind(Shacl.IRI)
        "uriorcurie"
      } else if (inLiterals.nonEmpty && inLiterals.map(_.datatype).distinct.sizeIs == 1)
        typeRange(inLiterals.head.datatype.full)
      else null
    if (range ne null) e = e.copy(range = Some(Reference(range)))
    // Values of a type: `equals_string_in`, or `equals_string` for one
    val allowed =
      if (inLiterals.nonEmpty && inIris.isEmpty) inLiterals.map(_.value)
      else if (nodeKind == Shacl.IRI && inIris.nonEmpty) inIris
      else Nil
    if (inLiterals.sizeIs == 1 && integerTypes(inLiterals.head.datatype.full))
      e = e.copy(equalsNumber = inLiterals.head.value.strip.toIntOption)
    else if (allowed.sizeIs == 1) e = e.copy(equalsString = Some(allowed.head))
    else if (allowed.nonEmpty) e = e.copy(equalsStringIn = allowed)
    val pattern = takeIf(node, Shacl.pattern, read)(_.isInstanceOf[Literal])
    if (pattern ne null) e = e.copy(pattern = stringOf(pattern))
    val minLength = takeIf(node, Shacl.minLength, read)(intOf(_).isDefined)
    if (minLength ne null) e = e.copy(minimumLength = intOf(minLength))
    val maxLength = takeIf(node, Shacl.maxLength, read)(intOf(_).isDefined)
    if (maxLength ne null) e = e.copy(maximumLength = intOf(maxLength))
    val min = takeIf(node, Shacl.minInclusive, read)(_.isInstanceOf[Literal])
    if (min ne null) e = e.copy(minimumValue = Some(bound(min.asInstanceOf[Literal])))
    val max = takeIf(node, Shacl.maxInclusive, read)(_.isInstanceOf[Literal])
    if (max ne null) e = e.copy(maximumValue = Some(bound(max.asInstanceOf[Literal])))
    def members(component: Iri): Seq[AnonymousSlotExpression] = deeper {
      val list = takeIf(node, component, read)(n => graph.list(n, null).isDefined)
      if (list eq null) Nil else listOf(list, read).get.map(valueMember(_, slot, read))
    }
    e = e.copy(
      anyOf = members(Shacl.or),
      exactlyOneOf = members(Shacl.xone),
      allOf = members(Shacl.and),
      noneOf = deeper(take(node, Shacl.not, read).map(valueMember(_, slot, read))),
    )
    e
  }

  /** A member of `sh:or` and the like, which a value of the slot is checked against. */
  private def valueMember(member: Node, slot: String, read: BitSet): AnonymousSlotExpression =
    member match {
      case shape: Resource if classOfShape.contains(shape) =>
        AnonymousSlotExpression(range = Some(Reference(className(classOfShape(shape)))))
      case m: Resource => readValues(m, slot, read)
      case _ => AnonymousSlotExpression()
    }

  /** `[ sh:datatype xsd:string ] [ sh:datatype rdf:langString ]`, the range of a `langstring`. */
  private def isLangStringList(n: Node): Boolean =
    graph.list(n, null).exists { ms =>
      ms.sizeIs == 2 && ms.zip(Seq(XmlSchema.string, Rdf.langString)).forall {
        case (m: AnyBlankNode, d) => graph.about(m).length == 1 && has(m, Shacl.datatype, d)
        case _ => false
      }
    }

  /** A literal bound, as YAML: as it is if YAML reads it back the same, such as a number or a date,
    * or else quoted.
    */
  private def bound(l: Literal): LinkmlAny =
    if (plainScalar.matches(l.value.strip)) LinkmlAny(l.value.strip) else LinkmlAny.text(l.value)

  /** Property shapes read as slots, with their path. None if the shape could not be read. */
  private val propertyShapes = mutable.HashMap.empty[Resource, Option[(FullIri, SlotDefinition)]]

  private def propertyShape(ps: Resource): Option[(FullIri, SlotDefinition)] =
    propertyShapes.getOrElseUpdate(ps, readPropertyShape(ps))

  private def readPropertyShape(ps: Resource): Option[(FullIri, SlotDefinition)] = {
    val read = BitSet()
    takeOne(ps, Shacl.path, read) match {
      case IriNode(path) =>
        takeTriple(ps, Rdf.`type`, Shacl.PropertyShape, read)
        val name = slotName(path)
        // A shape that only warns says what a slot should have. LinkML can say that a slot is
        // `recommended`, so the rest of such a shape is left unread.
        val severity = objects(ps, Shacl.severity).headOption.getOrElse(Shacl.Violation)
        takeTriple(ps, Shacl.severity, severity, read)
        var slot =
          if (severity == Shacl.Violation) slotOf(name, readValues(ps, name, read))
          else SlotDefinition(name = name, multivalued = true)
        // Annotations of the shape, such as `rdfs:seeAlso`. `sh:name` and `sh:description` come
        // first.
        val annotations = annotationsOf(ps, read)
        val title = textOf(take(ps, Shacl.name, read))
        val description = textOf(take(ps, Shacl.description, read))
        if (annotations.isEmpty) {
          if (title.isDefined || description.isDefined)
            slot = slot.copy(title = title, description = description)
        } else {
          val doc = reader.documentation(annotations)
          val documented = doc.metadata.applyTo(slot)
          slot = documented.copy(
            title = title.orElse(documented.title),
            description = description.orElse(documented.description),
            annotations = doc.annotations,
          )
        }
        if (severity == Shacl.Violation) {
          val minCount = takeIf(ps, Shacl.minCount, read)(intOf(_).isDefined)
          intOf(minCount).foreach { n =>
            if (n == 1) slot = slot.copy(required = true)
            else if (n > 1) slot = slot.copy(minimumCardinality = Some(n))
          }
          val maxCount = takeIf(ps, Shacl.maxCount, read)(intOf(_).isDefined)
          intOf(maxCount) match {
            case Some(1) =>
            case Some(n) => slot = slot.copy(multivalued = true, maximumCardinality = Some(n))
            case None => slot = slot.copy(multivalued = true)
          }
        } else if (takeIf(ps, Shacl.minCount, read)(intOf(_).contains(1)) ne null)
          slot = slot.copy(recommended = true)
        val order = takeIf(ps, Shacl.order, read)(intOf(_).isDefined)
        if (order ne null) slot = slot.copy(rank = intOf(order))
        val group = takeIf(ps, Shacl.group, read)(_.isInstanceOf[Iri])
        if (group ne null) {
          val g = group.asInstanceOf[Iri].full
          readGroup(g)
          slot = slot.copy(slotGroup = Some(Reference(slotName(g))))
        }
        commit(read)
        Some(path -> slot)
      case null => None
      case _ =>
        warn(PathNotProperty(shape = show(ps)))
        graph.useAll(graph.about(ps))
        None
    }
  }

  /** A slot with the value constraints. */
  private def slotOf(name: String, e: AnonymousSlotExpression): SlotDefinition =
    SlotDefinition(
      name = name,
      range = e.range,
      pattern = e.pattern,
      minimumLength = e.minimumLength,
      maximumLength = e.maximumLength,
      minimumValue = e.minimumValue,
      maximumValue = e.maximumValue,
      equalsString = e.equalsString,
      equalsStringIn = e.equalsStringIn,
      equalsNumber = e.equalsNumber,
      anyOf = e.anyOf,
      exactlyOneOf = e.exactlyOneOf,
      allOf = e.allOf,
      noneOf = e.noneOf,
    )

  /** A slot without a range gets `Any`, unless the members of its `any_of` or `exactly_one_of` have
    * ranges, as the generator writes no range then.
    */
  private def withRange(slot: SlotDefinition): SlotDefinition =
    if (
      slot.range.isDefined || slot.anyOf.exists(_.range.isDefined) ||
      slot.exactlyOneOf.exists(_.range.isDefined)
    ) slot
    else slot.copy(range = Some(Reference(anyClass)))

  /** Property groups, as grouping slots, by name. */
  private val groups = mutable.LinkedHashMap.empty[String, SlotDefinition]

  private def readGroup(iri: FullIri): Unit = {
    val name = slotName(iri)
    if (!groups.contains(name)) {
      val read = BitSet()
      val subject = Iri(iri)
      takeTriple(subject, Rdf.`type`, Shacl.PropertyGroup, read)
      val label = textOf(take(subject, Rdfs.label, read))
      val description = textOf(take(subject, Rdfs.comment, read))
      val order = takeIf(subject, Shacl.order, read)(intOf(_).isDefined)
      commit(read)
      groups(name) = SlotDefinition(
        name = name,
        alias = naming.alias(iri, NameGroup.Slot),
        slotUri = naming.explicitIri(iri, NameGroup.Slot),
        isGroupingSlot = true,
        title = label.filterNot(_ == PlainText(name)),
        description = description,
        rank = intOf(order),
      )
    }
  }

  // ---- Node shapes

  /** The shape of `linkml:Any`, if the shapes have one. */
  private var anyShape: ClassFacts = null

  /** What the shapes of one class say. */
  private final class ClassFacts(val iri: FullIri) {
    val slots = mutable.LinkedHashMap.empty[String, SlotDefinition]

    /** The property shape of each slot. */
    val shapes = mutable.HashMap.empty[String, Resource]

    /** IRIs of the property shapes, to find parents by. */
    val shapeIris = mutable.ArrayBuffer.empty[FullIri]
    var closed = false
    var title: Option[LocalizedText] = None
    var description: Option[LocalizedText] = None
  }

  private val classFacts: mutable.LinkedHashMap[FullIri, ClassFacts] = {
    val out = mutable.LinkedHashMap.empty[FullIri, ClassFacts]
    nodeShapes.foreach { (shape, iri) =>
      // The generator writes a shape for `linkml:Any` if the schema has it. Other shapes of a class
      // that holds any value are left unread.
      if (iri == anyClassIri) {
        if (anyShape eq null) anyShape = ClassFacts(iri)
        readNodeShape(shape, anyShape)
      } else if (shapeClassSet(iri))
        readNodeShape(shape, out.getOrElseUpdate(iri, ClassFacts(iri)))
    }
    rdfsClassIris.foreach(c => out(c) = ClassFacts(c))
    out.valuesIterator.foreach { f =>
      f.slots.mapValuesInPlace((_, s) => withRange(s))
      val read = BitSet()
      Seq(Rdfs.Class, Owl.Class).foreach(c => takeTriple(Iri(f.iri), Rdf.`type`, c, read))
      commit(read)
    }
    out
  }

  private def readNodeShape(shape: Resource, facts: ClassFacts): Unit = {
    val read = BitSet()
    takeTriple(shape, Rdf.`type`, Shacl.NodeShape, read)
    takeTriple(shape, Shacl.targetClass, Iri(facts.iri), read)
    take(shape, Shacl.closed, read).foreach { closed =>
      facts.closed = facts.closed || stringOf(closed).contains("true")
    }
    // Closed shapes ignore `rdf:type`, which holds the class in RDF. Two classes with one IRI have
    // a list each.
    var ignored: Node = null
    while ({
      ignored =
        takeIf(shape, Shacl.ignoredProperties, read)(graph.list(_, null).contains(Seq(Rdf.`type`)))
      ignored ne null
    }) listOf(ignored, read)
    facts.title = facts.title.orElse(textOf(take(shape, Shacl.name, read)))
    facts.description = facts.description.orElse(textOf(take(shape, Shacl.description, read)))
    if (facts.iri == anyClassIri) takeTriple(shape, Rdf.`type`, Rdfs.Class, read)
    // A shape that is also its class has the class's annotations, which `documentation` reads.
    // `Any` isn't a class of the schema, so its shape is read here.
    if (shape != Iri(facts.iri) || facts.iri == anyClassIri) {
      facts.title = facts.title
        .orElse(
          textOf(take(shape, Rdfs.label, read)).filterNot(_ == PlainText(className(facts.iri))),
        )
      facts.description = facts.description.orElse(textOf(take(shape, Rdfs.comment, read)))
    }
    unread(shape, Shacl.property, read).foreach { i =>
      triples(i).obj match {
        case ps: Resource =>
          propertyShape(ps).foreach { (path, slot) =>
            read.set(i)
            ps match {
              case IriNode(v) => facts.shapeIris.addOne(v)
              case _ =>
            }
            val name = slotName(path)
            facts.slots(name) = facts.slots.get(name).fold(slot)(merge(_, slot))
            facts.shapes.getOrElseUpdate(name, ps)
          }
        case _ =>
      }
    }
    commit(read)
    readInstanceChecks(shape, facts)
  }

  /** Two property shapes of one class with the same path: a value must conform to both. A second
    * range goes in `all_of`.
    */
  private def merge(a: SlotDefinition, b: SlotDefinition): SlotDefinition = {
    def isSet(r: Option[Reference[Element]]) = r.exists(_.value != anyClass)
    val both = isSet(a.range) && isSet(b.range) && a.range != b.range
    val range = if (isSet(a.range)) a.range else b.range.orElse(a.range)
    a.copy(
      range = range,
      required = a.required || b.required,
      recommended = a.recommended || b.recommended,
      multivalued = a.multivalued && b.multivalued,
      title = a.title.orElse(b.title),
      description = a.description.orElse(b.description),
      pattern = a.pattern.orElse(b.pattern),
      minimumLength = a.minimumLength.orElse(b.minimumLength),
      maximumLength = a.maximumLength.orElse(b.maximumLength),
      minimumValue = a.minimumValue.orElse(b.minimumValue),
      maximumValue = a.maximumValue.orElse(b.maximumValue),
      minimumCardinality = a.minimumCardinality.orElse(b.minimumCardinality),
      maximumCardinality = a.maximumCardinality.orElse(b.maximumCardinality),
      equalsString = a.equalsString.orElse(b.equalsString),
      equalsNumber = a.equalsNumber.orElse(b.equalsNumber),
      equalsStringIn = if (a.equalsStringIn.nonEmpty) a.equalsStringIn else b.equalsStringIn,
      rank = a.rank.orElse(b.rank),
      slotGroup = a.slotGroup.orElse(b.slotGroup),
      anyOf = a.anyOf ++ b.anyOf,
      exactlyOneOf = a.exactlyOneOf ++ b.exactlyOneOf,
      allOf = a.allOf ++ b.allOf ++
        (if (both) Seq(AnonymousSlotExpression(range = b.range)) else Nil),
      noneOf = a.noneOf ++ b.noneOf,
    )
  }

  /** The boolean expressions of a node shape, which check the values of one slot together, such as
    * how many there are. Each member has a property shape for the slot:
    * {{{
    * sh:or ( [ sh:property [ sh:path <slot>; sh:maxCount 1 ] ] ... )
    * }}}
    * A single-valued `langstring` slot has one of these too, see
    * `ShaclGenerator.processSingleText`.
    */
  private def readInstanceChecks(shape: Resource, facts: ClassFacts): Unit = {
    def add(path: FullIri, change: SlotDefinition => SlotDefinition): Unit = {
      val name = slotName(path)
      val slot = facts.slots.getOrElse(name, SlotDefinition(name = name, multivalued = true))
      facts.slots(name) = change(slot)
    }
    Seq(Shacl.or, Shacl.xone, Shacl.and).foreach { component =>
      unread(shape, component, BitSet()).foreach { i =>
        val read = BitSet()
        read.set(i)
        val single = if (component == Shacl.or) singleText(triples(i).obj, read) else None
        if (single.isDefined) {
          commit(read)
          add(single.get, _.copy(multivalued = false))
        } else
          listOf(triples(i).obj, read).map(_.map(instanceMember(_, read))).foreach { members =>
            val paths = members.flatMap(_.map(_._1)).distinct
            if (members.forall(_.isDefined) && paths.sizeIs == 1) {
              commit(read)
              val expressions = members.flatten.map(_._2)
              add(
                paths.head,
                slot =>
                  if (component == Shacl.or) slot.copy(anyOf = slot.anyOf ++ expressions)
                  else if (component == Shacl.xone)
                    slot.copy(exactlyOneOf = slot.exactlyOneOf ++ expressions)
                  else slot.copy(allOf = slot.allOf ++ expressions),
              )
            }
          }
      }
    }
    unread(shape, Shacl.not, BitSet()).foreach { i =>
      val read = BitSet()
      read.set(i)
      instanceMember(triples(i).obj, read).foreach { (path, e) =>
        commit(read)
        add(path, slot => slot.copy(noneOf = slot.noneOf :+ e))
      }
    }
  }

  /** A member of a boolean expression of a node shape, with the path it checks, or None if it
    * checks no path or several.
    */
  private def instanceMember(
      member: Node,
      read: BitSet,
  ): Option[(FullIri, AnonymousSlotExpression)] =
    member match {
      case m: AnyBlankNode =>
        var e = AnonymousSlotExpression()
        // None for a property that is not a single IRI
        val paths = mutable.LinkedHashSet.empty[Option[FullIri]]
        take(m, Shacl.property, read).foreach {
          case ps: AnyBlankNode =>
            takeOne(ps, Shacl.path, read) match {
              case IriNode(path) =>
                paths.addOne(Some(path))
                val values = readValues(ps, slotName(path), read)
                val min = intOf(takeIf(ps, Shacl.minCount, read)(intOf(_).isDefined))
                val max = intOf(takeIf(ps, Shacl.maxCount, read)(intOf(_).isDefined))
                e = values.copy(minimumCardinality = min, maximumCardinality = max)
              case _ => paths.addOne(None)
            }
          case _ => paths.addOne(None)
        }
        def nested(component: Iri): Seq[AnonymousSlotExpression] = deeper {
          val list = takeIf(m, component, read)(n => graph.list(n, null).isDefined)
          if (list eq null) Nil
          else
            listOf(list, read).get.map(instanceMember(_, read)).map {
              case Some((path, x)) =>
                paths.addOne(Some(path))
                x
              case None =>
                paths.addOne(None)
                AnonymousSlotExpression()
            }
        }
        e = e.copy(
          anyOf = e.anyOf ++ nested(Shacl.or),
          exactlyOneOf = e.exactlyOneOf ++ nested(Shacl.xone),
          allOf = e.allOf ++ nested(Shacl.and),
          noneOf = e.noneOf ++ deeper(take(m, Shacl.not, read).map(instanceMember(_, read))).map {
            case Some((path, x)) =>
              paths.addOne(Some(path))
              x
            case None =>
              paths.addOne(None)
              AnonymousSlotExpression()
          },
        )
        if (paths.sizeIs == 1) paths.head.map(_ -> e) else None
      case _ => None
    }

  /** The path of a single-valued `langstring` slot, if the list is its check:
    * {{{
    * ( [ sh:property [ sh:path <slot>; sh:maxCount 1; sh:datatype xsd:string ] ]
    *   [ sh:property [ sh:path <slot>; sh:datatype rdf:langString; sh:uniqueLang true ] ] )
    * }}}
    */
  private def singleText(list: Node, read: BitSet): Option[FullIri] = {
    def property(member: Node): Option[(AnyBlankNode, Map[Iri, Node])] = member match {
      case m: AnyBlankNode if graph.about(m).length == 1 =>
        objects(m, Shacl.property) match {
          case Seq(ps: AnyBlankNode) =>
            val facts = mutable.Map.empty[Iri, Node]
            graph.about(ps).foreach(i => facts(triples(i).pred) = triples(i).obj)
            Option.when(facts.size == graph.about(ps).length)(ps -> facts.toMap)
          case _ => None
        }
      case _ => None
    }
    val attempt = BitSet()
    attempt.or(read)
    listOf(list, attempt).flatMap {
      case Seq(plain, tagged) =>
        for {
          (p, pf) <- property(plain)
          (t, tf) <- property(tagged)
          path <- pf.get(Shacl.path).collect { case IriNode(v) => v }
          if pf == Map(
            Shacl.path -> Iri(path),
            Shacl.maxCount -> Literal.one,
            Shacl.datatype -> XmlSchema.string,
          ) && tf == Map(
            Shacl.path -> Iri(path),
            Shacl.datatype -> Rdf.langString,
            Shacl.uniqueLang -> Literal("true", XmlSchema.boolean),
          )
        } yield {
          Seq(plain, tagged, p, t).foreach {
            case r: Resource => graph.about(r).foreach(attempt.set)
            case _ =>
          }
          read.or(attempt)
          path
        }
      case _ => None
    }
  }

  // ---- Inheritance

  /** The class that the generator named a property shape after: the longest class IRI that the
    * shape IRI starts with, followed by `-`.
    */
  private def ownerOf(shapeIri: FullIri): Option[FullIri] = {
    var i = shapeIri.lastIndexOf('-')
    while (i > 0) {
      val candidate = FullIri(shapeIri.substring(0, i))
      if (classFacts.contains(candidate)) return Some(candidate)
      i = shapeIri.lastIndexOf('-', i - 1)
    }
    None
  }

  /** Whether the graph states parents with `rdfs:subClassOf`, rather than the importer finding them
    * from the property shapes, which misses some.
    */
  private var statesHierarchy = false

  /** Parents by class IRI: those of `rdfs:subClassOf`, or else the classes whose property shapes
    * the class uses, without the parents of other parents.
    */
  private val parents: Map[FullIri, Seq[FullIri]] = {
    val direct = classFacts.values.map { f =>
      val read = BitSet()
      val stated = mutable.ArrayBuffer.empty[FullIri]
      // Restrictions and other class expressions are left unread. A parent that holds any value
      // says nothing. A parent with a property that the closed shape of the class rejects is left
      // unread too, as the class would inherit the property.
      unread(Iri(f.iri), Rdfs.subClassOf, read).foreach { i =>
        triples(i).obj match {
          case IriNode(p)
              if classFacts.contains(p) && p != f.iri &&
                (!f.closed || classFacts(p).slots.keysIterator.forall(f.slots.contains)) =>
            read.set(i)
            stated.addOne(p)
          case IriNode(p) if anyValue(p) => read.set(i)
          case _ =>
        }
      }
      commit(read)
      if (stated.nonEmpty) statesHierarchy = true
      val ps =
        if (stated.nonEmpty) stated
        else
          f.shapeIris.flatMap(ownerOf).filter(o => o != f.iri && classFacts(o).shapeIris.nonEmpty)
      f.iri -> (ps.distinct.toSeq, stated.nonEmpty)
    }.toMap
    def ancestors(c: FullIri, seen: Set[FullIri]): Set[FullIri] =
      direct.get(c).fold(Nil)(_._1).filterNot(seen).flatMap(p => ancestors(p, seen + p) + p).toSet
    direct.map { case (c, (ps, stated)) =>
      // Parents in a cycle with the class are dropped. Without `rdfs:subClassOf`, so is a parent
      // that is an ancestor of another parent, as the class shares its property shapes with both.
      val above = if (stated) Set.empty[FullIri] else ps.flatMap(p => ancestors(p, Set(p, c))).toSet
      c -> ps.filterNot(p => above(p) || ancestors(p, Set(p)).contains(c))
    }
  }

  private val hasChildren: Set[FullIri] = parents.valuesIterator.flatten.toSet

  /** The nearest ancestor that has the slot. */
  private def holder(c: FullIri, name: String): Option[ClassFacts] =
    holders.getOrElseUpdate((c, name), findHolder(c, name, Set.empty))

  private val holders = mutable.HashMap.empty[(FullIri, String), Option[ClassFacts]]

  private def findHolder(c: FullIri, name: String, seen: Set[FullIri]): Option[ClassFacts] =
    parents(c).iterator.filterNot(seen).map { p =>
      val f = classFacts(p)
      if (f.slots.contains(name)) Some(f) else findHolder(p, name, seen + c)
    }.collectFirst { case Some(f) => f }

  /** Whether the class inherits the slot as it is: its nearest ancestor with the slot uses the same
    * property shape. A class with a shape of its own gets a `slot_usage`, even an empty one, as the
    * generator gives a class a shape of its own only for that.
    */
  private def inherits(f: ClassFacts, name: String): Boolean =
    holder(f.iri, name).exists(h =>
      h.slots(name) == f.slots(name) && h.shapes.get(name) == f.shapes.get(name),
    )

  // ---- Annotations

  /** Reads the annotations of the classes, the properties and the ontology into the metaslots that
    * the OWL importer fills from them, such as `rdfs:label` into `title`.
    */
  private lazy val metadataProperties: Set[FullIri] = {
    val config = OwlImportConfig()
    (config.metadataSources() ++ config.metadataSources(ontology = true))
      .flatMap(_._2).map(naming.expandOrNull).toSet
  }

  /** The unread triples about the subject with a property of a metaslot, which are now read. */
  private def annotationsOf(subject: Resource, read: BitSet): Seq[OwlAnnotation] = {
    val out = Vector.newBuilder[OwlAnnotation]
    graph.about(subject).foreach { i =>
      val t = triples(i)
      if (!graph.isUsed(i) && !read.get(i) && metadataProperties(t.pred.full)) {
        read.set(i)
        out.addOne(OwlAnnotation(t.pred.full, t.obj))
      }
    }
    out.result()
  }

  private lazy val (reader, ontologyAnnotations, annotatedTerms) = {
    val config = OwlImportConfig()
    val read = BitSet()
    val terms = (classIris ++ pathIris).distinct.map(t => t -> annotationsOf(Iri(t), read))
      .filter(_._2.nonEmpty).toMap
    val ontology = ontologyIri.fold(Nil)(o => annotationsOf(Iri(o), read))
    commit(read)
    val reader =
      OwlAnnotationReader(terms, ontology, config, naming, isOntology = ontologyIri.contains)
    (reader, ontology, terms.keySet)
  }

  /** The annotations of a class or property, read as metaslots. */
  private def documentation(iri: FullIri): OwlAnnotationReader.Documentation =
    if (annotatedTerms(iri)) reader.documentation(iri) else noDocumentation

  private val noDocumentation: OwlAnnotationReader.Documentation =
    (metadata = eu.neverblink.linkml.generator.owl.Metadata.empty, annotations = Map.empty)

  // ---- The schema

  /** The schema-wide slot for each name: what all the classes that state the slot agree on. */
  private def baseSlots(
      own: Seq[(String, SlotDefinition)],
  ): mutable.LinkedHashMap[String, SlotDefinition] = {
    val out = mutable.LinkedHashMap.empty[String, SlotDefinition]
    own.groupBy(_._2.name).foreach { (name, uses) =>
      val all = uses.map(_._2)
      var base = all.head
      facets.foreach { (get, clear) =>
        if (!all.forall(s => get(s) == get(all.head))) base = clear(base)
      }
      out(name) = base
    }
    out
  }

  /** Whether the range `child` is `parent` or one of its subclasses, or `parent` holds any value.
    */
  private def derives(child: String, parent: String): Boolean =
    child == parent || parent == anyClass || {
      val c = classIriByName.get(child)
      val p = classIriByName.get(parent)
      c.isDefined && p.isDefined && ancestorsOf(c.get).contains(p.get)
    } || types.valuesIterator.find(_.name == child).flatMap(_.typeof).exists(t =>
      derives(t.value, parent),
    )

  private lazy val classIriByName: Map[String, FullIri] =
    classFacts.keysIterator.map(iri => className(iri) -> iri).toMap

  private def ancestorsOf(c: FullIri, seen: Set[FullIri] = Set.empty): Set[FullIri] =
    parents(c).filterNot(seen).flatMap(p => ancestorsOf(p, seen + c) + p).toSet

  private val fittedSlots = mutable.HashMap.empty[(String, String), SlotDefinition]

  /** The slot as the class states it, so that it fits what the class inherits. */
  private def fitted(f: ClassFacts, s: SlotDefinition): SlotDefinition =
    fittedSlots.getOrElseUpdate((f.iri, s.name), fit(f, s))

  private def fit(f: ClassFacts, s: SlotDefinition): SlotDefinition =
    holder(f.iri, s.name).map(h => fitted(h, h.slots(s.name))).fold(s) { inherited =>
      def isSet(r: Option[Reference[Element]]) = r.exists(_.value != anyClass)
      var out = s
      // A shape with no range keeps the inherited one
      if (!isSet(s.range) && isSet(inherited.range) && s.anyOf.isEmpty && s.exactlyOneOf.isEmpty)
        out = out.copy(range = inherited.range)
      // In SHACL, a value has to conform to the shapes of the parent and of the class. In LinkML,
      // a class that isn't derived from the inherited class goes in `all_of`, if the graph states
      // the hierarchy. A narrower type or a class instead of a type replaces the inherited range,
      // as no value could be both.
      else if (
        statesHierarchy && isSet(s.range) && isSet(inherited.range) &&
        classIriByName.contains(s.range.get.value) &&
        classIriByName.contains(inherited.range.get.value) &&
        !derives(s.range.get.value, inherited.range.get.value)
      )
        out = out.copy(
          range = inherited.range,
          allOf = out.allOf :+ AnonymousSlotExpression(range = s.range),
        )
      // `slot_usage` can't make a multivalued slot single-valued, but it can allow one value
      if (!out.multivalued && inherited.multivalued)
        out =
          out.copy(multivalued = true, maximumCardinality = out.maximumCardinality.orElse(Some(1)))
      out
    }

  def result: Result = {
    // What each class states itself: the slots it doesn't inherit as they are
    val own = classFacts.values.toSeq.map { f =>
      f.iri -> f.slots.values.filterNot(s => inherits(f, s.name)).map(fitted(f, _)).toSeq
    }
    val ownSlots = own.flatMap((c, ss) => ss.map(c -> _))
    val bases = baseSlots(ownSlots)
    val slotDefinitions = VectorMap.newBuilder[String, SlotDefinition]
    val pathSet = pathIris.toSet
    pathIris.foreach { path =>
      val name = slotName(path)
      bases.get(name).foreach { base =>
        val read = BitSet()
        Seq(Rdf.Property, Owl.ObjectProperty, Owl.DatatypeProperty).foreach { t =>
          takeTriple(Iri(path), Rdf.`type`, t, read)
        }
        // A property of another slot becomes its parent
        val parent = unread(Iri(path), Rdfs.subPropertyOf, read).collectFirst {
          case i if (triples(i).obj match {
                case IriNode(q) => q != path && pathSet(q) && bases.contains(slotName(q))
                case _ => false
              }) =>
            read.set(i)
            slotName(triples(i).obj.asInstanceOf[Iri].full)
        }
        commit(read)
        val doc = documentation(path)
        // The shapes' own `sh:name` and `sh:description` come first
        val documented = if (doc.metadata.isEmpty) base else doc.metadata.applyTo(base)
        slotDefinitions.addOne(
          name -> documented.copy(
            title = base.title.orElse(documented.title),
            description = base.description.orElse(documented.description),
            annotations = doc.annotations,
            alias = naming.alias(path, NameGroup.Slot),
            slotUri = naming.explicitIri(path, NameGroup.Slot),
            isGroupingSlot = groups.contains(name),
            isA = parent.map(Reference(_)),
          ),
        )
      }
    }
    groups.foreach((name, g) => if (!bases.contains(name)) slotDefinitions.addOne(name -> g))
    val classes = VectorMap.newBuilder[String, ClassDefinition]
    own.foreach { (iri, ownSlots) =>
      val f = classFacts(iri)
      val name = className(iri)
      val ps = parents(iri).map(className)
      val usage = VectorMap.newBuilder[String, SlotDefinition]
      ownSlots.foreach { s =>
        val base = bases(s.name)
        var diff = s
        facets.foreach { (get, clear) =>
          val value = get(s)
          if (value == get(base) && value != get(emptySlot)) diff = clear(diff)
        }
        if (diff != SlotDefinition(name = s.name) || holder(iri, s.name).isDefined)
          usage.addOne(s.name -> diff)
      }
      val open = !f.closed && !hasChildren(iri)
      val doc = documentation(iri)
      val undocumented =
        ClassDefinition(
          name = name,
          alias = naming.alias(iri, NameGroup.Class),
          classUri = naming.explicitIri(iri, NameGroup.Class),
          isA = ps.headOption.map(Reference(_)),
          mixins = ps.drop(1).map(Reference(_)),
          slots = ownSlots.filter(s => holder(iri, s.name).isEmpty).map(s => Reference(s.name)),
          slotUsage = usage.result(),
          extraSlots = Option.when(open)(ExtraSlotsExpression(allowed = Some(true))),
          annotations = doc.annotations,
        )
      val documented =
        if (doc.metadata.isEmpty) undocumented else doc.metadata.applyTo(undocumented)
      // The shapes' own `sh:name` and `sh:description` come first
      classes.addOne(
        name -> documented.copy(
          title = f.title.orElse(documented.title),
          description = f.description.orElse(documented.description),
        ),
      )
    }
    declaredClasses.valuesIterator.foreach(c => classes.addOne(c.name -> c))
    // The schema's own `Any`, to keep its description
    if (anyShape ne null)
      classes.addOne(
        anyClass -> ClassDefinition(
          name = anyClass,
          classUri = Some(Uri(anyClassIri)),
          description = anyShape.description,
        ),
      )
    reportUnread()

    val schemaId = options.schemaId.orElse(ontologyIri).getOrElse(naming.defaultNamespace)
    if (!UriCurieValidator.isValidUri(schemaId))
      throw new SchemaConversionException(
        s"The schema id <$schemaId> isn't a valid URI. Set another one with `--schema-id`",
      )
    val read = BitSet()
    ontologyIri.foreach(o => takeTriple(Iri(o), Rdf.`type`, Owl.Ontology, read))
    commit(read)
    val imports = Vector.newBuilder[UriOrCurie]
    imports.addOne(Uri(linkmlNs.concat("types")))
    val classMap = classes.result()
    val slotMap = slotDefinitions.result()
    if (
      (anyShape eq null) && (slotMap.valuesIterator.exists(mentionsAny) ||
        classMap.valuesIterator.exists(_.slotUsage.valuesIterator.exists(mentionsAny)))
    ) imports.addOne(Uri(linkmlNs.concat("extended_types")))
    val prefixes = VectorMap.newBuilder[String, Prefix]
    naming.declared.foreach((p, ns) => prefixes.addOne(p -> Prefix(p, Uri(ns))))
    val doc = reader.ontologyDocumentation(ontologyAnnotations)
    val schema =
      doc.metadata.copy(inLanguage = doc.metadata.inLanguage.orElse(reader.language)).applyTo(
        SchemaDefinition(
          id = Uri(schemaId),
          name = naming.defaultPrefix,
          prefixes = prefixes.result(),
          defaultPrefix = Some(naming.defaultPrefix),
          imports = imports.result(),
          classes = classMap,
          slotDefinitions = slotMap,
          enums = VectorMap.from(enums.valuesIterator.map(e => e.name -> e)),
          types = VectorMap.from(types.valuesIterator.map(t => t.name -> t)),
          annotations = doc.annotations,
        ),
      )
    Result(schema, warnings.report)
  }

  private def mentionsAny(s: SlotDefinition): Boolean =
    s.range.exists(_.value == anyClass) ||
      (s.anyOf ++ s.exactlyOneOf ++ s.allOf ++ s.noneOf).exists(mentionsAny)

  private def mentionsAny(e: AnonymousSlotExpression): Boolean =
    e.range.exists(_.value == anyClass) ||
      (e.anyOf ++ e.exactlyOneOf ++ e.allOf ++ e.noneOf).exists(mentionsAny)

  /** Warns about the triples that nothing read, by predicate. The cells of RDF lists are left out:
    * the triple that refers to the list is reported.
    */
  private def reportUnread(): Unit = {
    val counts = mutable.LinkedHashMap.empty[FullIri, Int]
    graph.unused.foreach { t =>
      if (t.pred != Rdf.first && t.pred != Rdf.rest)
        counts.update(t.pred.full, counts.getOrElse(t.pred.full, 0) + 1)
    }
    counts.toSeq.sortBy(_._1).foreach { (p, n) =>
      val predicate = naming.curie(p, record = false)
      if (p.startsWith(Shacl.prefix)) warn(UnreadShacl(predicate = predicate, tripleCount = n))
      else warn(NonShaclRdf(predicate = predicate, tripleCount = n))
    }
  }

  private def show(r: Resource): String = r match {
    case IriNode(v) => naming.curie(v, record = false)
    case b: AnyBlankNode => s"_:${b.id}"
  }
}

private object ShaclConversion {

  private val linkmlNs = OwlImportNames.linkmlNs

  /** Maximum nesting depth of `sh:or`, `sh:and`, `sh:xone` and `sh:not`. Deeper members are left
    * unread.
    */
  private final val MaxDepth = 32

  private val anyClass = OwlImportNames.anyClass

  private val anyClassIri = FullIri(linkmlNs.concat(anyClass))

  /** Classes that hold any value, also `linkml:Any`. */
  private val anyValue: Set[FullIri] = ShaclGenerator.anyValue.map(_.full) + anyClassIri

  /** `<Enum>.<VALUE>`, the local part of the IRI of a value without a `meaning`. */
  private val syntheticValue = "([A-Za-z_][A-Za-z0-9_]*)\\.([A-Za-z0-9_]+)".r

  private val integerTypes: Set[FullIri] =
    derivedTypes.collect { case (t, "integer") => t }.toSet + XmlSchema.integer.full

  /** Whether a literal of the datatype is a string in LinkML, for `equals_string_in`. */
  private def holdsStrings(datatype: FullIri): Boolean =
    builtInTypes.get(datatype).orElse(derivedTypes.get(datatype)).forall(_ == "string")

  /** Text that YAML reads as it is, without quotes. */
  private val plainScalar = "[A-Za-z0-9_+.-][A-Za-z0-9_+.:-]*".r

  /** A slot without facets, for their empty values. */
  private val emptySlot = SlotDefinition(name = "")

  /** Facets of a slot that a shape can state, each with a way to clear it. */
  private val facets: Seq[(SlotDefinition => Any, SlotDefinition => SlotDefinition)] = Seq(
    (_.range, _.copy(range = None)),
    (_.required, _.copy(required = false)),
    (_.recommended, _.copy(recommended = false)),
    (_.multivalued, _.copy(multivalued = false)),
    (_.title, _.copy(title = None)),
    (_.description, _.copy(description = None)),
    (_.pattern, _.copy(pattern = None)),
    (_.minimumLength, _.copy(minimumLength = None)),
    (_.maximumLength, _.copy(maximumLength = None)),
    (_.minimumValue, _.copy(minimumValue = None)),
    (_.maximumValue, _.copy(maximumValue = None)),
    (_.minimumCardinality, _.copy(minimumCardinality = None)),
    (_.maximumCardinality, _.copy(maximumCardinality = None)),
    (_.equalsString, _.copy(equalsString = None)),
    (_.equalsNumber, _.copy(equalsNumber = None)),
    (_.equalsStringIn, _.copy(equalsStringIn = Nil)),
    (_.rank, _.copy(rank = None)),
    (_.slotGroup, _.copy(slotGroup = None)),
    (_.aliases, _.copy(aliases = Nil)),
    (_.comments, _.copy(comments = Nil)),
    (_.notes, _.copy(notes = Nil)),
    (_.seeAlso, _.copy(seeAlso = Nil)),
    (_.deprecated, _.copy(deprecated = None)),
    (_.annotations, _.copy(annotations = Map.empty)),
    (_.anyOf, _.copy(anyOf = Nil)),
    (_.exactlyOneOf, _.copy(exactlyOneOf = Nil)),
    (_.allOf, _.copy(allOf = Nil)),
    (_.noneOf, _.copy(noneOf = Nil)),
  )
}
