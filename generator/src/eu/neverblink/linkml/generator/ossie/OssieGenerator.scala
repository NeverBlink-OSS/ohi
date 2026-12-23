package eu.neverblink.linkml.generator.ossie

import eu.neverblink.linkml.generator.options.OssieGeneratorOptions
import eu.neverblink.linkml.generator.DocumentGenerator
import eu.neverblink.linkml.generator.ossie.expression.{
  Constraints,
  Expression,
  Literal,
  Ref,
  Verbalization,
}
import eu.neverblink.linkml.generator.util.{JsonUtil, SourceName}
import eu.neverblink.linkml.generator.util.Pruning.pruning
import eu.neverblink.linkml.generator.util.metadataLanguage
import eu.neverblink.linkml.metamodel.{ClassDefinition, Extensible, Prefixes, SlotDefinition}
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.runtime.{
  FullIri,
  PlainText,
  PrefixMap,
  Reference,
  SchemaConversionException,
  Uri,
  UriOrCurie,
}
import eu.neverblink.linkml.schemaview.*
import org.virtuslab.yaml.{Node, parseYaml}

import java.io.OutputStream

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Generator for [[https://github.com/apache/ossie Apache Ossie]] ontologies.
  *
  * Targets the ontology spec (`ontology/ontology.json`), which describes a conceptual model:
  * concepts and the relationships between them.
  */
class OssieGenerator(using sv: SchemaView)
    extends DocumentGenerator[OssieGeneratorOptions],
      OssieRenamer {

  import OssieGenerator.*

  override protected def defaultOptions: OssieGeneratorOptions = OssieGeneratorOptions()

  /** The namespace the Ossie importer gives relationships without an `iri`, by default. */
  private lazy val importedNamespace: String =
    SchemaCodec.defaultNamespace(
      OssieImporter.defaultSchemaId(SourceName(sv.root.name)),
      None,
      Map.empty,
    )

  /** Build the ontology document. Public because callers inspect and post-process it. */
  def generate(options: OssieGeneratorOptions = OssieGeneratorOptions()): OssieOntology = {
    given OssieGeneratorOptions = options
    // Ancestors are included: `extends` has to resolve to a concept that is actually declared.
    val query = options.pruning.derivedQuery(inlinedOnly = false, includeClassAncestors = true)

    // These become relationships of the concepts that hold them
    val held = sv.sortedClasses.iterator
      .flatMap(_.sortedAttributeViews)
      .flatMap(av => heldRelationship(av).map(_.cls.name))
      .toSet
    val candidates =
      sv.sortedClasses.filter(cv => query.reachable(cv) && !cv.isAny && !held(cv.name))
    // Edge classes become relationships of their subject's concept, unless the names clash
    val edges = {
      val names = candidates.map(_.name).toSet
      val found = candidates.flatMap(cv =>
        subjectEdge(cv).flatMap(s => subjectClass(s).filter(c => names(c.name)).map((cv, s, _))),
      )
      val counts =
        found.groupMapReduce((cv, _, subject) => (subject.name, edgeName(cv)))(_ => 1)(_ + _)
      found.filter { (cv, _, subject) =>
        val name = edgeName(cv)
        counts((subject.name, name)) == 1 &&
        !subject.derivedAttributes.contains(SlotName.from(Case.base(cv.name))) &&
        !subject.sortedAttributeViews.exists(relationshipName(subject, _) == name)
      }
    }
    val edgesBySubject = edges.groupMap(_._3.name)((cv, s, _) => (cv, s))
    val edgeNames = edges.map(_._1.name).toSet
    val classes = candidates.filterNot(cv => edgeNames(cv.name))
    val enums = sv.enums.values.toVector
      .filter(ev => query.reachable(ev._enum))
      .sortBy(ev => sv.elementOrder(ev._enum))
    // A value type has to extend one of the built-in value types, so a named type whose base is
    // unknown cannot become one. Those collapse to `Any` at the point of use instead.
    val types = sv.types.values.toVector
      .filter(tv =>
        query.reachable(tv._type) && !tv.isPrimitive &&
          BuiltInConcept.valueTypes.contains(builtInForType(tv)),
      )
      .sortBy(tv => sv.elementOrder(tv._type))

    val originals = SourceName.originals[ElementName](
      classes.map(cv => cv.name -> cv.cls.alias) ++
        enums.map(ev => ev.name -> ev._enum.alias) ++
        types.map(tv => tv.name -> tv._type.alias),
    )
    val named: Map[ElementName, ConceptName] =
      (classes.map(cv => cv.name -> className(cv)) ++
        enums.map(ev => ev.name -> enumName(ev)) ++
        types.map(tv => tv.name -> typeName(tv)))
        .map((name, target) => name -> ConceptName(originals.get(name).fold(target)(_.verbatim)))
        .toMap
    val thing = thingClass(query, named.values.toSet ++ BuiltInConcept.all)
    val conceptOf = named ++ thing.map(cv => cv.name -> ConceptName(cv.name))

    // Only the relationships of these classes count as inherited
    val concepts = (classes ++ thing).iterator.map(_.name).toSet

    val classConcepts = classes.map { cv =>
      val concept = classConcept(cv, conceptOf, concepts, edgesBySubject.getOrElse(cv.name, Nil))
      if thing.isEmpty || concept.extendsConcepts.nonEmpty then concept
      else concept.copy(extendsConcepts = Seq(ConceptName(thing.get.name)))
    }
    val components =
      thing.map(cv => classConcept(cv, conceptOf, concepts)).toSeq ++ classConcepts ++
        enums.map(ev => enumConcept(ev, conceptOf(ev.name))) ++
        types.map(tv => typeConcept(tv, conceptOf(tv.name), conceptOf))

    if components.isEmpty then
      throw SchemaConversionException(
        "No concepts to put in the ontology – an Ossie ontology needs at least one. " +
          "Check the pruning mode, and whether the schema defines any classes, enums or types.",
      )

    // IRIs are built in full, and only shortened here, where it is known which prefixes they need.
    val namespaces = Namespaces(sv)
    val compact = (iri: Option[String]) => iri.mapFast(i => namespaces.compact(FullIri(i)))
    val ontology = components.map(c =>
      c.copy(
        iri = compact(c.iri),
        relationships = c.relationships.map(r => r.copy(iri = compact(r.iri))),
      ),
    )

    OssieOntology(
      name = sv.root.name,
      description = sv.root.description.localized,
      aiContext = aiContext(sv.root),
      prefixes = namespaces.used,
      ontology = ontology,
    )
  }

  /** The element's `ai_context` extension, if it declares one. */
  private def aiContext(obj: Extensible): Option[Node] =
    obj.extensions.get("ai_context")
      .flatMap(ext => parseYaml(ext.extensionValue.toString).toOption)

  override def serialize(options: OssieGeneratorOptions = OssieGeneratorOptions()): String =
    JsonUtil.write(OssieOntology.encode(generate(options), options.ossieVersion), options.format)

  override def writeTo(
      out: OutputStream,
      options: OssieGeneratorOptions = OssieGeneratorOptions(),
  ): Unit =
    JsonUtil.write(
      OssieOntology.encode(generate(options), options.ossieVersion),
      options.format,
      out,
    )

  /** A class with the relationships it declares, and a relationship for each class in `edges`. */
  private def classConcept(
      cv: ClassView,
      conceptOf: Map[ElementName, ConceptName],
      concepts: Set[ClassName],
      edges: Seq[(ClassView, RelationshipShape)] = Nil,
  )(using options: OssieGeneratorOptions): Concept = {
    val name = conceptOf(cv.name)
    val own = ownRelationships(cv, conceptOf, concepts) ++
      edges.map((edge, shape) => edgeRelationship(edge, shape, name, conceptOf))
    Concept(
      concept = name,
      conceptType = ConceptType.EntityType,
      iri = Some(cv.uriStr),
      description = cv.cls.description.localized,
      // Ancestors that were pruned away are simply not extended.
      extendsConcepts = cv.parents.flatMap(p => conceptOf.get(p.name)).distinct,
      identifyBy = identifyingSlots(cv)
        .flatMap(slot => cv.attributeViews.get(slot))
        .map(av => relationship(cv, av, conceptOf).relationship.name),
      // Only this concept's own required relationships - a supertype already states its own. An
      // identifier only if the schema says so: LinkML makes it required anyway.
      requires = own
        .filter(r =>
          r.required &&
            r.slotName.forall(s => !singleIdentifierSlot(cv).contains(s) || statesRequired(cv, s)),
        )
        .map(r => Expression.Member(Ref(name), r.relationship.name).render),
      relationships = own.map(_.relationship),
    )
  }

  /** Makes a `Thing` class for the slots that no class uses. Ossie requires each relationship to
    * belong to a concept, so they have nowhere else to go.
    *
    * @param taken
    *   Concept names already in use, to avoid a clash.
    */
  private def thingClass(
      query: SchemaReachabilityQuery,
      taken: Set[ConceptName],
  ): Option[ClassView] = {
    val used = mutable.HashSet.empty[SlotName]
    sv.classes.valuesIterator.foreach(cv => used.addAll(cv.derivedAttributes.keysIterator))
    val free = sv.root.slotDefinitions.valuesIterator.filter { slot =>
      !used(SlotName(slot.name)) && !slot.`abstract` && !slot.mixin &&
      query.reachable(sv.slotDefinitions(SlotName(slot.name)))
    }.toVector
    Option.when(free.nonEmpty) {
      val name = ("Thing" +: LazyList.from(2).map(i => s"Thing$i")).map(ClassName.apply)
        .find(n => !taken(ConceptName(n))).get
      val cls = ClassDefinition(
        name = name,
        classUri = Some(Uri(thingIri)),
        description = Some(PlainText("Anything.")),
        slots = free.map(slot => Reference(slot.name)),
      )
      new ClassView(cls, sv.root)
    }
  }

  /** The relationships `cv` declares: one for each slot it derives, except where a parent that is a
    * concept has the same relationship for the slot.
    *
    * Direct parents are enough: each of them has every slot it inherited in turn.
    *
    * `required` is part of the comparison: a subtype that only makes an inherited slot mandatory
    * has to keep the relationship, or the `requires` entry built from it would be lost.
    */
  private def ownRelationships(
      cv: ClassView,
      conceptOf: Map[ElementName, ConceptName],
      concepts: Set[ClassName],
  )(using options: OssieGeneratorOptions): Seq[Rel] = {
    val parents = cv.parents.filter(p => concepts.contains(p.name))
    val identifier = singleIdentifierSlot(cv)
    orderedViews(cv).flatMap { av =>
      val name = av.slotView.name
      val iri = av.slotView.uriStr
      // The same slot gives the same relationship, unless one of the parts that depend on the
      // class differs. Checked first, as it saves building most inherited relationships.
      val same = parents.exists(p =>
        p.derivedAttributes.get(name).exists(_ eq av.slotView) &&
          singleIdentifierSlot(p).contains(name) == identifier.contains(name) &&
          memberOf(iri, p) == memberOf(iri, cv),
      )
      if same then None
      else {
        val r = relationship(cv, av, conceptOf)
        val inherited = parents.exists(p =>
          p.attributeViews.get(name).exists { pav =>
            val pr = relationship(p, pav, conceptOf)
            pr.required == r.required && pr.relationship.shape == r.relationship.shape
          },
        )
        Option.unless(inherited)(r)
      }
    }
  }

  /** The slots that identify `cv`, in the order Ossie's `identify_by` wants them. */
  private def identifyingSlots(cv: ClassView): Seq[SlotName] =
    singleIdentifierSlot(cv).map(Seq(_)).getOrElse(
      cv.cls.uniqueKeys.toSeq
        .sortBy(_._1)
        .headOption
        .toSeq
        .flatMap(_._2.uniqueKeySlots.map(r => SlotName(r.value))),
    )

  /** The slot that identifies `cv` on its own, via `identifier` or `key`.
    *
    * Only these two make a relationship one-to-one. A member of a compound `unique_keys` does not:
    * the tuple is unique, but each slot in it is still many-to-one on its own.
    */
  private def singleIdentifierSlot(cv: ClassView): Option[SlotName] =
    singleIdentifierSlots.getOrElseUpdate(
      cv.name,
      cv.identifier.mapFast(_.name).orElse(
        cv.sortedAttributeViews.collectFirst {
          case av if av.slotView.slot.key => av.slotView.name
        },
      ),
    )

  private val singleIdentifierSlots = mutable.HashMap.empty[ClassName, Option[SlotName]]

  /** The derived slots of `cv`: by rank, then in the order the class lists them, as a schema
    * imported from OWL has no ranks.
    */
  private def orderedViews(cv: ClassView): Seq[AttributeView] = {
    val listed = (cv.cls.attributes.keysIterator ++ cv.cls.slots.iterator.map(_.value))
      .zipWithIndex.toMap
    cv.sortedAttributeViews.sortBy { av =>
      val slot = av.slotView.slot
      (slot.rank.getOrElse(Int.MaxValue), listed.getOrElse(slot.name, Int.MaxValue))
    }
  }

  /** The name of the relationship for the derived slot `av` of `cv`. */
  private def relationshipName(cv: ClassView, av: AttributeView): SourceName =
    SourceName(
      if av.slotView.slot.alias.isDefined then slotName(av.slotView)
      else memberOf(av.slotView.uriStr, cv).fold(slotName(av.slotView))(_._2),
    )

  /** The relationship name for the edge class `cv`. */
  private def edgeName(cv: ClassView): SourceName =
    SourceName.original(cv.cls.alias).getOrElse(SourceName(Case.base(cv.name)))

  /** The relationship for the derived slot `av` of `cv`. */
  private def relationship(
      cv: ClassView,
      av: AttributeView,
      conceptOf: Map[ElementName, ConceptName],
  )(using options: OssieGeneratorOptions): Rel = {
    val conceptName = conceptOf(cv.name)
    val singleIdentifier = singleIdentifierSlot(cv)
    val slot = av.slotView.slot
    val iri = av.slotView.uriStr
    val member = memberOf(iri, cv)
    val name = relationshipName(cv, av)

    heldRelationship(av) match {
      case Some(shape) =>
        naryRelationship(av, shape, name, member, conceptName, conceptOf)
      case None =>
        val range = rangeOf(av, conceptOf)
        // Ossie needs a role name when both roles have the same concept
        val selfReference = range == conceptName
        val role = Role(range, if selfReference then Some(name) else None)

        val singleValued = !slot.multivalued || slot.maximumCardinality.contains(1)
        val multiplicity =
          if !singleValued then None
          else if singleIdentifier.contains(slot.name) then Some(Multiplicity.OneToOne)
          else Some(Multiplicity.ManyToOne)

        Rel(
          relationship = Relationship(
            name = name,
            iri = Option.unless(member.exists(_._1.defaultPrefixUri == importedNamespace))(iri),
            verbalizes = {
              val first = Verbalization(
                Ref(conceptName),
                slot.title.localized.getOrElse(Verbalization.plain(name.words)),
                Ref(range),
                Option.when(selfReference)(name.verbatim),
              )
              // The importer keeps the other verbalizations in `aliases`
              val target = first.role.fold(range.verbatim)(r => s"${range.verbatim}:$r")
              val readings = slot.aliases.localized
                .flatMap(Verbalization.fromPlain(_, Seq(conceptName.verbatim, target)))
              // Replaces the first if it extends it, as in `{Aircraft} has {Integer} seats`
              val text = first.render
              (readings.find(_.startsWith(text + " ")).getOrElse(text) +: readings).distinct
            },
            description = slot.description.localized,
            roles = Seq(role),
            multiplicity = multiplicity,
            requires = slotConstraints(av, role.ref),
          ),
          required = slot.required,
          slotName = Some(av.slotView.name),
        )
    }
  }

  /** The shape of the class that `av` inlines, if the class becomes an n-ary relationship: it has
    * an object, and other roles or properties that can be roles.
    */
  private def heldRelationship(av: AttributeView): Option[RelationshipShape] = av match {
    case held: ClassInlineAttributeView =>
      held.classView.relationshipShape.filter(s =>
        s.subject.isEmpty && s.obj.isDefined && s.nodes.isEmpty && s.predicate.isEmpty &&
          (if s.properties.isEmpty then s.others.nonEmpty else propertiesAsRoles(s)),
      )
    case _ => None
  }

  /** Whether the properties can be roles: they are single-valued, their ranges are not relationship
    * classes, and no slot refers to the class.
    */
  private def propertiesAsRoles(s: RelationshipShape): Boolean =
    s.properties.forall {
      case c: (AttributeView & ClassAttributeView) if c.classView.representsRelationship => false
      case av => !av.slotView.slot.multivalued
    } && !sv.referencedRelationships.contains(s.cls.name)

  /** The shape of `cv`, if it becomes a relationship of its subject's concept. The Neo4j importer
    * makes such classes for relationships with properties.
    */
  private def subjectEdge(cv: ClassView): Option[RelationshipShape] =
    cv.relationshipShape.filter(s =>
      cv.isEdge && cv.isConcrete && cv.parents.isEmpty && !cv.hasDescendants &&
        cv.identifier.isEmpty && cv.cls.uniqueKeys.isEmpty && !sv.slotsWithRange.contains(
          cv.name,
        ) &&
        subjectClass(s).exists(c => !c.isAny && !c.representsRelationship) &&
        s.predicate.isEmpty && propertiesAsRoles(s),
    )

  private def subjectClass(s: RelationshipShape): Option[ClassView] = s.subject.collect {
    case c: (AttributeView & ClassAttributeView) if c.rangeAlternatives.isEmpty => c.classView
  }

  /** The slots of the roles after the first. With properties, in rank order. Without, the other
    * roles and then the object.
    */
  private def roleSlots(shape: RelationshipShape): Seq[AttributeView] =
    if shape.properties.isEmpty then shape.others :+ shape.obj.get
    else {
      val subject = shape.subject.map(_.slotView.name)
      orderedViews(shape.cls).filterNot(av => subject.contains(av.slotView.name))
    }

  /** The roles after the first, and the verbalizations: the `aliases` of the class, or a default
    * one with `phrase`.
    */
  private def naryRoles(
      shape: RelationshipShape,
      phrase: String,
      conceptName: ConceptName,
      conceptOf: Map[ElementName, ConceptName],
  )(using options: OssieGeneratorOptions): (roles: Seq[Role], verbalizes: Seq[String]) = {
    val roles = roleSlots(shape).map { end =>
      val concept = rangeOf(end, conceptOf)
      val roleName = SourceName(end.slotView.aliasedName)
      Role(concept, Option.when(roleName.verbatim != concept.base)(roleName))
    }
    val refs =
      conceptName.verbatim +: roles.map(r => r.concept.verbatim + r.name.fold("")(":" + _.verbatim))
    val default =
      s"{${conceptName.verbatim}} $phrase " + refs.tail.map(r => s"{$r}").mkString(" and ")
    val read = shape.cls.cls.aliases.localized.flatMap(Verbalization.fromPlainRoles(_, refs))
    (roles = roles, verbalizes = if read.isEmpty then Seq(default) else read)
  }

  /** The relationship for `av`, whose range is the class of `shape`. */
  private def naryRelationship(
      av: AttributeView,
      shape: RelationshipShape,
      name: SourceName,
      member: Option[(ClassView, String)],
      conceptName: ConceptName,
      conceptOf: Map[ElementName, ConceptName],
  )(using options: OssieGeneratorOptions): Rel = {
    val slot = av.slotView.slot
    val phrase = slot.title.localized.getOrElse(Verbalization.plain(name.words))
    val (roles, verbalizes) = naryRoles(shape, phrase, conceptName, conceptOf)
    // The OWL importer turns a key into the identifier
    val first = roleSlots(shape).head.slotView.slot
    val keyed = roles.sizeIs == 2 && !slot.inlinedAsList && (first.key || first.identifier)
    Rel(
      relationship = Relationship(
        name = name,
        iri = Option.unless(member.exists(_._1.defaultPrefixUri == importedNamespace))(
          av.slotView.uriStr,
        ),
        verbalizes = verbalizes,
        description = slot.description.localized,
        roles = roles,
        multiplicity = Option.when(keyed)(Multiplicity.ManyToOne),
      ),
      required = slot.required,
      slotName = Some(av.slotView.name),
    )
  }

  /** The relationship of the subject's concept for the edge class `cv`. */
  private def edgeRelationship(
      cv: ClassView,
      shape: RelationshipShape,
      conceptName: ConceptName,
      conceptOf: Map[ElementName, ConceptName],
  )(using options: OssieGeneratorOptions): Rel = {
    val name = edgeName(cv)
    val phrase = cv.cls.title.localized.getOrElse(Verbalization.plain(name.words))
    val (roles, verbalizes) = naryRoles(shape, phrase, conceptName, conceptOf)
    Rel(
      relationship = Relationship(
        name = name,
        iri = cv.cls.classUri.map(_ => cv.uriStr),
        verbalizes = verbalizes,
        description = cv.cls.description.localized,
        roles = roles,
      ),
      required = false,
      slotName = None,
    )
  }

  /** Whether the schema makes a slot of `cv` required itself. */
  private def statesRequired(cv: ClassView, slot: SlotName): Boolean =
    cv.ancestorsWithSelf.exists(a =>
      a.cls.attributes.get(slot).exists(_.required) || a.cls.slotUsage.get(slot).exists(_.required),
    ) || sv.slotDefinitions.get(slot).exists(_.slot.required)

  /** The class and relationship name in a slot IRI of the form `<default IRI of the class>.<name>`,
    * for the class or an ancestor. The Ossie importer gives relationships without an `iri` such
    * IRIs.
    */
  private def memberOf(iri: FullIri, cv: ClassView): Option[(ClassView, String)] =
    // Only an IRI with a `.` after its last `/` and `#` can have that form.
    if iri.lastIndexOf('.') < math.max(iri.lastIndexOf('/'), iri.lastIndexOf('#')) then None
    else
      cv.ancestorsWithSelf.iterator.map(a => (a, a.modelUri.original + ".")).collectFirst {
        case (a, owner)
            if iri.startsWith(owner) && iri.length > owner.length &&
              !iri.substring(owner.length).exists(c => c == '/' || c == '#') =>
          (a, iri.substring(owner.length))
      }

  /** An enum becomes a value type over strings, constrained to its permissible values. */
  private def enumConcept(ev: EnumView, name: ConceptName)(using
      options: OssieGeneratorOptions,
  ): Concept = {
    val values = ev.derivedValues.map(v => permissibleValueName(ev, v.pv))
    Concept(
      concept = name,
      conceptType = ConceptType.ValueType,
      iri = Some(ev.uriStr),
      description = ev._enum.description.localized,
      extendsConcepts = Seq(BuiltInConcept.string),
      requires =
        if values.isEmpty then Nil
        else Seq(Expression.InList(Ref(name), values.map(Literal.Text.apply)).render),
    )
  }

  /** A named type becomes a value type over the built-in for its base, keeping its constraints. */
  private def typeConcept(
      tv: TypeView,
      name: ConceptName,
      conceptOf: Map[ElementName, ConceptName],
  )(using
      options: OssieGeneratorOptions,
  ): Concept = {
    val parent = tv._type.typeof.flatMap(t => conceptOf.get(ElementName(t.value)))
    val constrained = if parent.isDefined then tv._type else tv.derivedType
    Concept(
      concept = name,
      conceptType = ConceptType.ValueType,
      // A type without a `uri` of its own has the one of its base, which isn't its IRI.
      iri = tv._type.typeUri.map(_ => tv.uriStr),
      description = tv._type.description.localized,
      extendsConcepts = Seq(parent.getOrElse(builtInForType(tv))),
      requires = Constraints(
        minimumValue = constrained.minimumValue,
        maximumValue = constrained.maximumValue,
        minimumLength = constrained.minimumLength,
        maximumLength = constrained.maximumLength,
        pattern = constrained.pattern,
      ).render(Ref(name)).map(_.render),
    )
  }

  /** The value constraints the slot itself adds, as expressions over the role that corresponds to
    * this slot.
    *
    * Slot-level only, deliberately: whatever the range type declares is already stated on its value
    * type concept, and [[TypeAttributeView]] merges the two, so reading the merged view here would
    * say the same thing twice.
    */
  private def slotConstraints(av: AttributeView, ref: SourceName): Seq[String] = av match {
    case _: TypeAttributeView | _: EnumAttributeView =>
      val slot = av.slotView.slot
      Constraints(
        minimumValue = slot.minimumValue,
        maximumValue = slot.maximumValue,
        minimumLength = slot.minimumLength,
        maximumLength = slot.maximumLength,
        pattern = slot.pattern,
      ).render(Ref(ref))
        .map(_.render)
    case _ => Nil
  }

  /** The concept that plays the role in the range of a slot.
    */
  private def rangeOf(av: AttributeView, conceptOf: Map[ElementName, ConceptName]): ConceptName = {
    val concept = player(av, conceptOf)
    if unionRange(av.slotView.slot) && BuiltInConcept.valueTypes.contains(concept) then
      BuiltInConcept.any
    else concept
  }

  /** True if the slot's range is a union of two or more named ranges. */
  private def unionRange(slot: SlotDefinition): Boolean =
    slot.anyOf.sizeIs > 1 && slot.anyOf.forall(_.range.isDefined)

  private def player(av: AttributeView, conceptOf: Map[ElementName, ConceptName]): ConceptName =
    av match {
      case _: AnyView => BuiltInConcept.any
      case inline: ClassInlineAttributeView =>
        conceptOf.getOrElse(inline.classView.name, BuiltInConcept.any)
      case ref: ClassReferenceAttributeView =>
        conceptOf.getOrElse(ref.classView.name, BuiltInConcept.any)
      case ev: EnumAttributeView =>
        conceptOf.getOrElse(ev.enumView.name, BuiltInConcept.string)
      case tv: TypeAttributeView =>
        conceptOf.getOrElse(tv.typeView.name, builtInForType(tv.typeView))
    }

  private def builtInForType(tv: TypeView): ConceptName = builtInFor(tv.runtimeType)
}

object OssieGenerator {

  private val thingIri = "http://www.w3.org/2002/07/owl#Thing"

  /** The prefixes declared in the root schema, for writing IRIs as QNames.
    *
    * Remembers which prefixes `compact` has used, so that only those get declared.
    */
  private final class Namespaces(sv: SchemaView) {
    private val declared: Seq[(String, String)] = {
      val b = Seq.newBuilder[(String, String)]
      sv.root.prefixes.values.foreach(p => b.addOne((p.prefixPrefix, p.prefixReference.original)))
      b.result()
    }

    private val compacting = PrefixMap(overrides = declared)

    // The prefixes that an IRI in the output could be read back with: the declared ones, as any of
    // them can be in the output, and those of the metamodel, which the Ossie importer knows too
    private val reading = PrefixMap(overrides = declared, defaults = Prefixes.map)

    private val usedPrefixes = mutable.Set.empty[String]

    /** `iri` as a QName if a declared prefix covers it, else unchanged.
      *
      * @throws SchemaConversionException
      *   if `iri` can't be shortened, but would be read back as a QName, such as the IRI
      *   `ex:Person` when `ex` is a declared prefix
      */
    def compact(iri: FullIri): String = {
      val qName = compacting.compactOrNull(iri)
      if (qName ne null) {
        usedPrefixes += qName.substring(0, qName.indexOf(':'))
        qName
      } else if (UriOrCurie.readsBackAsCurie(iri, reading))
        throw UriOrCurie.readBackAsCurieError(iri)
      else iri
    }

    /** The prefixes `compact` has used so far, in the order the schema declares them. */
    def used: VectorMap[String, String] = {
      val b = VectorMap.newBuilder[String, String]
      declared.foreach(p => if (usedPrefixes.contains(p._1)) b.addOne(p))
      b.result()
    }
  }

  /** A relationship, plus the bits of its slot that the containing concept needs. The relationship
    * of an edge class has no slot.
    */
  private final case class Rel(
      relationship: Relationship,
      required: Boolean,
      slotName: Option[SlotName],
  )

  /** The Ossie built-in concept standing in for a LinkML type's base. */
  private def builtInFor(rt: RuntimeType): ConceptName = rt match {
    case _: StringType.type => BuiltInConcept.string
    case _: IntegerType.type => BuiltInConcept.integer
    case _: FloatType.type => BuiltInConcept.float
    // Ossie's Float is "the most general floating point value type" - there is no separate Double.
    case _: DoubleType.type => BuiltInConcept.float
    case _: DecimalType.type => BuiltInConcept.decimal
    case _: BooleanType.type => BuiltInConcept.boolean
    case _: DateType.type => BuiltInConcept.date
    case _: DateTimeType.type => BuiltInConcept.dateTime
    // Ossie has no Time built-in, so the ISO 8601 text is the closest thing.
    case _: TimeType.type => BuiltInConcept.string
    case _: UriType.type => BuiltInConcept.string
    case _: UriOrCurieType.type => BuiltInConcept.string
    case _: CurieType.type => BuiltInConcept.string
    case _: NcNameType.type => BuiltInConcept.string
    // Ossie has no built-in concept for a text in several languages.
    case _: LocalizedTextType.type => BuiltInConcept.string
    case _: AnyType.type => BuiltInConcept.any
    case _: UnknownType.type => BuiltInConcept.any
  }
}
