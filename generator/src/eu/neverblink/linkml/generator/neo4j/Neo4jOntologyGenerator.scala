package eu.neverblink.linkml.generator.neo4j

import java.util.Locale
import eu.neverblink.linkml.generator.WarningGenerator
import eu.neverblink.linkml.generator.options.{
  GeneratedDocument,
  GeneratorWarning,
  Neo4jOntologyGeneratorOptions,
  Neo4jSpecVersion,
}
import eu.neverblink.linkml.generator.util.{JsonUtil, RelationshipClass, SourceName}
import eu.neverblink.linkml.metamodel.SlotDefinition
import eu.neverblink.linkml.runtime.Uri
import eu.neverblink.linkml.schemaview.*

import java.io.OutputStream

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Generator for [[https://neo4j.com/docs/ontology-graph-spec/ Neo4j Ontology Graph Specification]]
  * models. Schema fields without a Neo4j field go into `extensions.custom.linkml`.
  */
class Neo4jOntologyGenerator(using sv: SchemaView)
    extends WarningGenerator[Neo4jOntologyGeneratorOptions] {

  override protected def defaultOptions: Neo4jOntologyGeneratorOptions =
    Neo4jOntologyGeneratorOptions()

  def generate(version: Neo4jSpecVersion = Neo4jSpecVersion.V3_0_0): Neo4jOntologyDocument =
    Neo4jOntologyBuilder(version).document

  private def text(model: Neo4jOntology, options: Neo4jOntologyGeneratorOptions): String =
    JsonUtil.writeEvents(options.format)(Neo4jOntology.codec.write(model, _))

  override def writeTo(out: OutputStream, options: Neo4jOntologyGeneratorOptions): Unit =
    writeWithWarnings(out, options)

  override def serialize(options: Neo4jOntologyGeneratorOptions): String =
    text(generate(options.specVersion).model, options)

  override def writeWithWarnings(
      out: OutputStream,
      options: Neo4jOntologyGeneratorOptions,
  ): Seq[GeneratorWarning] = {
    val document = generate(options.specVersion)
    JsonUtil.writeEvents(options.format, out)(Neo4jOntology.codec.write(document.model, _))
    document.warnings
  }

  override def serializeWithWarnings(options: Neo4jOntologyGeneratorOptions): GeneratedDocument = {
    val document = generate(options.specVersion)
    GeneratedDocument(text(document.model, options), document.warnings)
  }
}

final case class Neo4jOntologyDocument(model: Neo4jOntology, warnings: Seq[GeneratorWarning])

object Neo4jOntologyGenerator {

  def kebab(name: String): String = Case.base(name).replace('_', '-')

  def upperSnake(name: String): String = Case.base(name).toUpperCase(Locale.ROOT)

  private[neo4j] def neo4jType(rt: RuntimeType): String = rt match {
    case _: IntegerType.type => "INTEGER"
    case _: FloatType.type | _: DoubleType.type | _: DecimalType.type => "FLOAT"
    case _: BooleanType.type => "BOOLEAN"
    case _: DateType.type => "DATE"
    case _: DateTimeType.type => "ZONED DATETIME"
    case _: TimeType.type => "LOCAL TIME"
    case _: AnyType.type | _: UnknownType.type => "ANY"
    case _ => "STRING"
  }
}

private final class Neo4jOntologyBuilder(version: Neo4jSpecVersion)(using sv: SchemaView) {
  import Neo4jOntologyGenerator.*

  private val warnings = mutable.LinkedHashMap.empty[String, mutable.LinkedHashSet[String]]

  private def warn(kind: String, where: String): Unit =
    warnings.getOrElseUpdate(kind, mutable.LinkedHashSet.empty) += where

  private val classes = sv.sortedClasses.filterNot(_.isAny)

  private val edges = classes.filter(c => c.isConcrete && c.isEdge)

  private val edgeNames = edges.map(_.name).toSet

  private val nodeClasses = classes.filter(c => c.isConcrete && !c.isEdge)

  /** Node id by class name. */
  private val nodeIds: Map[String, String] = uniqueIds(
    nodeClasses.map(c => c.name -> kebab(c.name)),
  )

  // Relationship types and labels can share a name
  private val originalLabels =
    SourceName.originals(classes.filterNot(edges.contains).map(c => c.name -> c.cls.alias))

  private def label(cv: ClassView): Label =
    Label(originalLabels.get(cv.name).fold(cv.name)(_.verbatim))

  /** Assigns the `wanted` ids, adding a number to duplicates. */
  private def uniqueIds(wanted: Seq[(String, String)]): Map[String, String] = {
    val taken = mutable.Set.empty[String]
    wanted.map { (name, id) =>
      name -> Iterator.from(1).map(n => if n == 1 then id else s"$id-$n").find(taken.add).get
    }.toMap
  }

  private val relationshipIds = mutable.Set.empty[String]

  private def relationshipId(wanted: String): String =
    Iterator.from(1).map(n => if n == 1 then wanted else s"$wanted-$n").find(
      relationshipIds.add,
    ).get

  private def end(cv: ClassView): RelationshipEnd =
    if cv.isAny then RelationshipEnd()
    else
      nodeIds.get(cv.name).fold(RelationshipEnd(label = Some(label(cv))))(id =>
        RelationshipEnd(node = Some(id)),
      )

  def document: Neo4jOntologyDocument = {
    val nodes = VectorMap.from(nodeClasses.map(cv => nodeIds(cv.name) -> node(cv)))
    val relationships = mutable.ArrayBuffer.empty[(String, RelationshipType)]
    val inverses = mutable.Set.empty[(String, String)]
    // Includes `linkml:Any`: its slots are relationships from any node
    sv.sortedClasses.foreach(cv => relationships ++= slotRelationships(cv, inverses))
    edges.foreach(cv => relationships ++= classRelationships(cv))
    val unwritten = classes.filterNot(c => nodeIds.contains(c.name) || edgeNames(c.name))
    val model = Neo4jOntology(
      schema = Neo4jOntology.specUrl(version),
      version = sv.root.version.getOrElse("1"),
      id = sv.root.name,
      name = sv.root.title.map(_.plain),
      description = sv.root.description.map(_.plain),
      nodes = nodes,
      relationships = VectorMap.from(relationships),
      extensions = LinkmlCustom.extensions(
        ModelCustom(
          id = Some(sv.root.id.original),
          classes = VectorMap.from(unwritten.map(cv => cv.name -> classCustom(cv))),
          types = VectorMap.from(usedTypes.toSeq.sortBy(_._1).map((n, tv) => n -> typeCustom(tv))),
          enums = emptyEnums.toSeq,
        ),
      ).map(e => GraphModelExtensions(custom = e.custom)),
    )
    Neo4jOntologyDocument(
      model,
      warnings.toSeq.map((kind, places) => GeneratorWarning(kind, places.toSeq)),
    )
  }

  private def classCustom(cv: ClassView): ClassCustom = {
    val relabelled = originalLabels.contains(cv.name)
    val hasNode = nodeIds.contains(cv.name)
    ClassCustom(
      name = Option.when(relabelled && hasNode)(OriginalClass(cv.name)),
      alias = Option.when(relabelled && !hasNode)(label(cv)),
      isA = cv.cls.isA.map(r => OriginalClass(r.value)),
      mixins = cv.cls.mixins.map(r => OriginalClass(r.value)),
      isAbstract = cv.cls.`abstract`,
      mixin = cv.cls.mixin,
      representsRelationship = cv.cls.representsRelationship,
      treeRoot = cv.cls.treeRoot,
      // Only for classes without a node
      description = Option.unless(hasNode)(cv.cls.description.map(_.plain)).flatten,
      title = cv.cls.title.map(_.plain),
    )
  }

  private def node(cv: ClassView): NodeType = {
    val implied = cv.ancestorsWithSelf.iterator.drop(1).filterNot(_.isAny).map(label).toSeq
    val scalars = cv.sortedAttributeViews.filter(isScalar)
    NodeType(
      label = Option.when(implied.isEmpty)(label(cv)),
      labels =
        Option.when(implied.nonEmpty)(Labels(identifier = Some(label(cv)), implied = implied)),
      properties = properties(scalars),
      constraints = uniqueKeys(cv, scalars),
      extensions = LinkmlCustom.extensions(classCustom(cv)),
      description = cv.cls.description.map(_.plain),
      aliases = cv.cls.aliases.map(_.plain),
      reference = cv.cls.classUri.map(_ => cv.uriStr),
    )
  }

  /** Whether none of the slot's ranges is a class. */
  private def isScalar(av: AttributeView): Boolean =
    (if av.rangeAlternatives.isEmpty then Seq(av) else av.rangeAlternatives).forall {
      case _: TypeAttributeView | _: EnumAttributeView | _: AnyView => true
      case _ => false
    }

  /** `unique_keys` of more than one slot, of the properties `avs`. */
  private def uniqueKeys(cv: ClassView, avs: Seq[AttributeView]): Map[String, Constraint] = {
    val keys = propertyKeys(avs)
    VectorMap.from(
      cv.ancestorsWithSelf.flatMap(_.cls.uniqueKeys).toSeq.distinctBy(_._1).collect {
        case (name, key) if key.uniqueKeySlots.sizeIs > 1 =>
          name -> Constraint(
            ConstraintType.UNIQUE,
            key.uniqueKeySlots.map(s => keys.getOrElse(s.value, s.value)),
          )
      },
    )
  }

  private def singleUniqueKey(av: AttributeView): Boolean =
    av.definingClassView.ancestorsWithSelf.exists(
      _.cls.uniqueKeys.values.exists(_.uniqueKeySlots.map(_.value) == Seq(av.slotView.name)),
    )

  private val usedTypes = mutable.LinkedHashMap.empty[String, TypeView]

  private val linkmlNamespace = "https://w3id.org/linkml/"

  /** Adds a named type and its `typeof` ancestors, except LinkML's own. */
  private def useType(tv: TypeView): Unit =
    if !tv.definingSchema.id.original.startsWith(linkmlNamespace) && !usedTypes.contains(tv.name)
    then {
      usedTypes(tv.name) = tv
      tv._type.typeof.flatMap(t => sv.types.get(TypeName.of(t))).foreach(useType)
    }

  private val emptyEnums = mutable.LinkedHashSet.empty[String]

  private def typeCustom(tv: TypeView): TypeCustom =
    TypeCustom(
      typeof = tv._type.typeof.map(_.value),
      base = tv._type.base,
      uri = tv._type.typeUri.map(_ => tv.uriStr),
      pattern = tv._type.pattern,
      minimumValue = tv._type.minimumValue.map(_.value.strip),
      maximumValue = tv._type.maximumValue.map(_.value.strip),
    )

  /** The key of each property by slot name. In OGS 3.0.0, the key is the name in the database. */
  private def propertyKeys(avs: Seq[AttributeView]): Map[String, String] = version match {
    case Neo4jSpecVersion.V1_1_0 => avs.map(av => av.slotView.name -> av.slotView.name).toMap
    case Neo4jSpecVersion.V3_0_0 =>
      val names = avs.map(_.slotView.name).toSet
      val taken = mutable.Set.empty[String]
      avs.map { av =>
        val name = av.slotView.name
        val key = av.slotView.slot.alias match {
          case Some(alias) if alias != name && (names(SlotName(alias)) || taken(alias)) =>
            warn("Alias is the name of another property, left out", place(av))
            name
          case alias => alias.getOrElse(name)
        }
        taken += key
        name -> key
      }.toMap
  }

  private def properties(avs: Seq[AttributeView]): Map[String, Property] = {
    val keys = propertyKeys(avs)
    VectorMap.from(avs.map(av => keys(av.slotView.name) -> property(av, keys(av.slotView.name))))
  }

  private def property(av: AttributeView, key: String): Property = {
    val slot = av.slotView.slot
    val main = av.rangeAlternatives.headOption.getOrElse(av)
    val (single, range, oneOf) = main match {
      case t: TypeAttributeView =>
        useType(t.typeView)
        (neo4jType(t.typeView.runtimeType), t.typeView.name, Nil)
      case e: EnumAttributeView =>
        // scalafix:off PermissibleValueName, the values of the property
        val values =
          e.enumView.derivedValues.map(v =>
            SourceName.original(v.pv.alias).fold(v.pv.text)(_.verbatim),
          )
        // scalafix:on PermissibleValueName
        if values.isEmpty then emptyEnums += e.enumView.name
        ("STRING", e.enumView.name, values)
      case _ => ("ANY", "Any", Nil)
    }
    if av.rangeAlternatives.sizeIs > 1 then
      warn("Several types or enums as range, only the first is used", place(av))
    val readBack = Neo4jTypes.linkmlTypes.get(single)
    val identifies = slot.identifier || slot.key
    val name = version match {
      case Neo4jSpecVersion.V1_1_0 => slot.alias.getOrElse(key)
      case Neo4jSpecVersion.V3_0_0 => key
    }
    // OGS 3.0.0 has no `LIST<ANY>`
    val anyList = slot.multivalued && single == "ANY"
    val listType = version == Neo4jSpecVersion.V1_1_0 || !anyList
    Property(
      propertyType = Some(if slot.multivalued && listType then Neo4jTypes.list(single) else single),
      mustExist = Option.when(slot.required && !identifies)(true),
      unique = Option.when(!identifies && singleUniqueKey(av))(true),
      key = Option.when(identifies)(true),
      extensions = LinkmlCustom.extensions(
        PropertyCustom(
          slot = Option.when(slot.name != name)(slot.name),
          range = Option.unless(readBack.contains(range))(range),
          multivalued = anyList,
          key = slot.key,
          pattern = slot.pattern.filter(_ => oneOf.nonEmpty),
          minimumValue = slot.minimumValue.map(_.value.strip),
          maximumValue = slot.maximumValue.map(_.value.strip),
          minimumCardinality = slot.minimumCardinality.orElse(slot.exactCardinality),
          maximumCardinality = slot.maximumCardinality.orElse(slot.exactCardinality),
          relationalRole = slot.relationalRole.map(RelationshipClass.roleText),
          title = slot.title.map(_.plain),
        ),
      ),
      name = Option.when(version == Neo4jSpecVersion.V1_1_0)(slot.alias).flatten,
      description = slot.description.map(_.plain),
      aliases = slot.aliases.map(_.plain),
      reference = reference(av),
      pattern = slot.pattern.filter(_ => oneOf.isEmpty),
      oneOf = oneOf,
    )
  }

  /** The slot URI, unless it is the default one. */
  private def reference(av: AttributeView): Option[String] =
    Some(av.slotView.uriStr).filter(
      _ != Uri.synthetic(av.slotView.defaultPrefixUri, Case.base(av.slotView.name)).original,
    )

  private def place(av: AttributeView): String =
    s"${av.definingClassView.name}.${av.slotView.name}"

  private def ranges(av: AttributeView): Seq[ClassView] = {
    val all = if av.rangeAlternatives.isEmpty then Seq(av) else av.rangeAlternatives
    if all.exists(!isScalar(_)) && all.exists(isScalar) then
      warn("Both classes and types or enums as range, only the classes are used", place(av))
    all.collect {
      case c: ClassAttributeView => c.classView
      case _: AnyView => sv.classes.values.find(_.isAny).orNull
    }.filter(_ != null)
  }

  /** Whether a parent has the slot with the same ranges and counts. */
  private def inherited(cv: ClassView, av: AttributeView): Boolean =
    cv.parents.exists(_.attributeViews.get(av.slotView.name).exists { p =>
      ranges(p).map(_.name) == ranges(av).map(_.name) && counts(p.slotView.slot) ==
        counts(av.slotView.slot)
    })

  private def counts(slot: SlotDefinition): RelationshipEnd = {
    val min = slot.exactCardinality.orElse(slot.minimumCardinality)
      .orElse(Option.when(slot.required)(1))
    val max = slot.exactCardinality.orElse(slot.maximumCardinality)
      .orElse(Option.when(!slot.multivalued)(1))
    if min.isDefined && min == max then RelationshipEnd(count = min)
    else RelationshipEnd(minCount = min, maxCount = max)
  }

  private def withCounts(end: RelationshipEnd, counts: RelationshipEnd): RelationshipEnd =
    end.copy(count = counts.count, minCount = counts.minCount, maxCount = counts.maxCount)

  /** The non-ASCII alias, else the name in UPPER_SNAKE case. */
  private def typeOf(name: String, alias: Option[String]): RelType =
    RelType(SourceName.original(alias).fold(upperSnake(name))(_.verbatim))

  private def slotRelationships(
      cv: ClassView,
      inverses: mutable.Set[(String, String)],
  ): Seq[(String, RelationshipType)] =
    if edgeNames(cv.name) then Nil
    else {
      val subject = cv.relationshipShape.flatMap(_.subject).map(_.slotView.name)
      cv.sortedAttributeViews.filterNot(isScalar).flatMap { av =>
        val slot = av.slotView.slot
        val targets = ranges(av)
        val heldEdges = targets.filter(t => edgeNames(t.name))
        // The holder is the subject, so the edge class can't have one of its own
        if heldEdges.exists(_.relationshipShape.exists(s => s.subject.isDefined || s.isSymmetric))
        then
          warn(
            "Range is a relationship class with a subject or node slots, the slot is left out",
            place(av),
          )
        if inherited(cv, av) || inverses.contains((cv.name, slot.name)) || heldEdges.nonEmpty then
          Nil
        else {
          val inverse = slot.inverse.map(SlotName.of).flatMap(i =>
            targets.headOption.flatMap(_.attributeViews.get(i)).map { inv =>
              targets.foreach(t => inverses += ((t.name, i)))
              inv
            },
          )
          val reversed = subject.contains(slot.name)
          targets.map { target =>
            val (from, to) = if reversed then (end(target), end(cv)) else (end(cv), end(target))
            val own = counts(slot)
            val other = inverse.fold(RelationshipEnd())(i => counts(i.slotView.slot))
            val (fromCounts, toCounts) = if reversed then (other, own) else (own, other)
            relationshipId(kebab(slot.name)) -> RelationshipType(
              relationshipType = typeOf(slot.name, slot.alias),
              from = withCounts(from, fromCounts),
              to = withCounts(to, toCounts),
              extensions = LinkmlCustom.extensions(
                RelationshipCustom(
                  slot = Some(slot.name),
                  inverse = slot.inverse.map(_.value),
                  inverseAlias = inverse.flatMap(i => SourceName.original(i.slotView.slot.alias)),
                  relationalRole = slot.relationalRole.map(RelationshipClass.roleText),
                  reversed = reversed,
                  inlined = slot.inlined,
                  inlinedAsList = slot.inlinedAsList,
                  title = slot.title.map(_.plain),
                ),
              ),
              description = slot.description.map(_.plain),
              aliases = slot.aliases.map(_.plain),
              reference = reference(av),
            )
          }
        }
      }
    }

  /** One relationship for each pair of end classes and each predicate value. */
  private def classRelationships(cv: ClassView): Seq[(String, RelationshipType)] = {
    val shape = cv.relationshipShape.get
    val byPredicate: (Seq[(RelType, Option[String])], Option[EnumName]) =
      shape.predicate match {
        case Some(e: EnumAttributeView) =>
          (
            // scalafix:off PermissibleValueName, relationships are named by the value
            e.enumView.derivedValues.map(v => typeOf(v.pv.text, v.pv.alias) -> Some(v.pv.text)),
            // scalafix:on PermissibleValueName
            Some(e.enumView.name),
          )
        case _ => (Seq(typeOf(cv.name, cv.cls.alias) -> None), None)
      }
    val (types, predicateRange) = byPredicate
    val predicateValue = predicateRange.isDefined
    val ownProperties =
      shape.properties ++ shape.predicate.filterNot(_ => predicateValue)
    ownProperties.filterNot(isScalar).foreach(av =>
      warn(
        "Class-ranged slot of a relationship class, left out",
        place(av),
      ),
    )
    val scalars = ownProperties.filter(isScalar)
    val props = properties(scalars)
    val custom = RelationshipCustom(
      className = Some(cv.name),
      subject = shape.subject.map(_.slotView.name),
      obj = shape.obj.map(_.slotView.name),
      predicate = shape.predicate.filter(_ => predicateValue).map(_.slotView.name),
      predicateRange = predicateRange,
      nodes = shape.nodes.headOption.map(_.slotView.name),
      required = (shape.subject ++ shape.obj ++ shape.predicate ++ shape.nodes)
        .filter(_.slotView.slot.required).map(_.slotView.name).toSeq,
    )
    // (from, to, the slot that holds a relationship without a subject)
    val pairs: Seq[(ClassView, ClassView, Option[AttributeView])] = shape.nodes.headOption match {
      case Some(node) => for a <- ranges(node); b <- ranges(node) if a == b yield (a, b, None)
      case None =>
        val objects = shape.obj.toSeq.flatMap(ranges)
        shape.subject match {
          case Some(s) => for a <- ranges(s); b <- objects yield (a, b, None)
          case None =>
            val holders = sv.slotsWithRange.getOrElse(cv.name, Nil).filter(h =>
              !h.definingClassView.representsRelationship && !inherited(h.definingClassView, h),
            )
            if holders.isEmpty then
              warn("Relationship class with no subject that no slot holds, left out", cv.name)
            for h <- holders.toSeq; b <- objects yield (h.definingClassView, b, Some(h))
        }
    }
    for (relType, value) <- types; (from, to, holder) <- pairs yield {
      val holderSlot = holder.map(_.slotView.slot)
      // The type of an inlined relationship class is the slot name
      val named = holderSlot.filter(_ => value.isEmpty)
      relationshipId(kebab(named.fold(cv.name)(_.name))) -> RelationshipType(
        relationshipType = named.fold(relType)(s => typeOf(s.name, s.alias)),
        from = holderSlot.fold(end(from))(s => withCounts(end(from), counts(s))),
        to = end(to),
        properties = props,
        constraints = uniqueKeys(cv, scalars),
        extensions = LinkmlCustom.extensions(
          custom.copy(
            value = value,
            slot = holderSlot.map(_.name),
            inlined = holderSlot.exists(_.inlined),
            inlinedAsList = holderSlot.exists(_.inlinedAsList),
            slotDescription = holderSlot.flatMap(_.description).map(_.plain),
            title = cv.cls.title.map(_.plain),
            slotTitle = holderSlot.flatMap(_.title).map(_.plain),
          ),
        ),
        description = cv.cls.description.map(_.plain),
        aliases = cv.cls.aliases.map(_.plain),
        reference = cv.cls.classUri.map(_ => cv.uriStr),
      )
    }
  }
}
