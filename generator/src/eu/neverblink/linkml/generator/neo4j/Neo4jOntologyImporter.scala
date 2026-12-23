package eu.neverblink.linkml.generator.neo4j

import eu.neverblink.linkml.generator.options.Neo4jOntologyImporterOptions
import eu.neverblink.linkml.generator.{ImportWarnings, SchemaImporter}
import eu.neverblink.linkml.generator.SchemaImporter.Result
import eu.neverblink.linkml.generator.importwarnings.*
import eu.neverblink.linkml.generator.neo4j.AttributeNames.{Hierarchy, Kind, Source, Use}
import eu.neverblink.linkml.generator.util.{RelationshipClass, SourceName, UniqueNames}
import eu.neverblink.linkml.metamodel.*
import eu.neverblink.linkml.runtime.{
  LinkmlAny,
  PlainText,
  Reference,
  SchemaConversionException,
  Uri,
  UriCurieValidator,
}
import eu.neverblink.linkml.schemaview.{
  Case,
  ClassName,
  ElementName,
  EnumName,
  SchemaView,
  SlotName,
  TypeName,
}
import eu.neverblink.linkml.validation.SchemaFatal
import eu.neverblink.linkml.yaml.{DecodeError, YamlInput}

import java.io.InputStream

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Reads a [[https://neo4j.com/docs/ontology-graph-spec/ Neo4j Ontology Graph Specification]] model
  * and produces a LinkML schema.
  *
  * Reads models of OGS 1.0.0 to 3.0.0. Reads older models the same way the specification upgrades
  * them to 3.0.0: a property's `name` is its key, and `LIST<ANY>` is `ANY`.
  *
  * Anything LinkML can't express is listed in [[SchemaImporter.Result.warnings]].
  */
class Neo4jOntologyImporter extends SchemaImporter[Neo4jOntologyImporterOptions] {

  override protected def defaultOptions: Neo4jOntologyImporterOptions =
    Neo4jOntologyImporterOptions()

  override def importWithWarnings(
      in: InputStream,
      options: Neo4jOntologyImporterOptions = Neo4jOntologyImporterOptions(),
  ): Result =
    Neo4jOntologyConversion(decode(readUtf8(in)), options).result

  /** The schema imports only `linkml:types`, which is built in. */
  override def load(
      schema: SchemaDefinition,
      options: Neo4jOntologyImporterOptions = Neo4jOntologyImporterOptions(),
  ): Either[Seq[SchemaFatal], SchemaView] =
    SchemaView.loadSchemaView(schema)

  /** JSON works too, as it is YAML. */
  private def decode(input: String): Neo4jOntology =
    try
      YamlInput.decode(input)(Neo4jOntology.codec.decode(_)).fold(
        error => throw notReadable(error.msg),
        identity,
      )
    catch { case e: DecodeError => throw notReadable(e.getMessage) }

  private def notReadable(reason: String): SchemaConversionException =
    SchemaConversionException("Not a readable Neo4j ontology: ".concat(reason))
}

private final class Neo4jOntologyConversion(
    model: Neo4jOntology,
    options: Neo4jOntologyImporterOptions,
) {
  import Neo4jOntologyGenerator.upperSnake

  private val warnings = ImportWarnings()
  import warnings.warn

  private val modelCustom = model.extensions.flatMap(e => LinkmlCustom.read[ModelCustom](e.custom))
    .getOrElse(ModelCustom())

  def result: Result = Result(schema, warnings.report)

  private val linkmlNamespace = "https://w3id.org/linkml/"
  private val anyClass = ClassName("Any")

  private val schemaId: String = {
    val id = options.schemaId.orElse(modelCustom.id)
      .getOrElse("https://example.org/" + SourceName(model.id).base.replace('_', '-'))
    if !UriCurieValidator.isValidUri(id) then
      throw SchemaConversionException(s"The schema id '$id' isn't a valid URI")
    id
  }

  private type Entry = (String, RelationshipType, Option[RelationshipCustom])

  // The generator's custom data. Decoding it takes long, so do it once.
  private val nodeCustom: Map[String, ClassCustom] =
    model.nodes.flatMap((id, n) => LinkmlCustom.readFrom[ClassCustom](n.extensions).map(id -> _))
  private val propertyCustoms = java.util.IdentityHashMap[Property, PropertyCustom]()
  private val entries: Seq[Entry] = model.relationships.toSeq.map((id, r) =>
    (id, r, LinkmlCustom.readFrom[RelationshipCustom](r.extensions)),
  )

  private def customOf(p: Property): PropertyCustom = {
    var custom = propertyCustoms.get(p)
    if custom == null then {
      custom = LinkmlCustom.readFrom[PropertyCustom](p.extensions).getOrElse(PropertyCustom())
      propertyCustoms.put(p, custom)
    }
    custom
  }

  /** Names of classes, enums and types. */
  private val elementNames = UniqueNames()

  /** Class names by label. */
  private val classOfLabel = mutable.HashMap.empty[Label, ClassName]

  /** Original labels and relationship types by class name, if they differ. */
  private val classAliases = mutable.HashMap.empty[ClassName, SourceName]

  private def nameLabel(label: Label, cls: ClassName): Unit = {
    elementNames.reserve(cls)
    classOfLabel(label) = cls
    if label.verbatim != cls then classAliases(cls) = label
  }

  /** A new class name. `source` is its label, id or relationship type. */
  private def newClass(source: SourceName, wanted: ClassName): ClassName = {
    val cls = elementNames(wanted)
    if cls != wanted then warn(RenamedGraphElement(graphElement = source.verbatim, name = cls))
    cls
  }

  private def classNamed(label: Label): ClassName = classOfLabel.getOrElse(
    label, {
      val cls = newClass(label, ClassName.narrow(label.encoded))
      nameLabel(label, cls)
      cls
    },
  )

  // Names from the custom data
  {
    for
      (id, n) <- model.nodes
      label <- n.identifierLabel
      name <- nodeCustom.get(id).flatMap(_.name)
    do nameLabel(label, name.className)
    modelCustom.classes.foreach((name, c) =>
      nameLabel(c.alias.getOrElse(Label(name)), ClassName(name)),
    )
    (modelCustom.types.keys ++ modelCustom.enums).map(ElementName.apply)
      .foreach(elementNames.reserve)
    val nodeLabels = model.nodes.values.flatMap(_.identifierLabel).toSet
    entries.foreach { (_, _, custom) =>
      custom.flatMap(_.className).map(ClassName.apply).foreach { cls =>
        elementNames.reserve(cls)
        val label = Label(cls)
        if !nodeLabels(label) then classOfLabel.getOrElseUpdate(label, cls)
      }
      custom.flatMap(_.predicateRange).map(EnumName.apply).foreach(elementNames.reserve)
    }
  }

  private val classOfNode: Map[String, ClassName] = {
    val labelled = model.nodes.flatMap((id, n) => n.identifierLabel.map(l => id -> classNamed(l)))
    model.nodes.map { (id, _) =>
      id -> labelled.getOrElse(
        id, {
          val source = SourceName(id)
          val cls = newClass(source, source.className)
          classOfLabel(Label(cls)) = cls
          if source.isEncoded then classAliases(cls) = source
          cls
        },
      )
    }
  }

  // Labels get their names before relationship types
  model.nodes.values.foreach(impliedBy)
  entries.foreach((_, r, _) => (r.from.label ++ r.to.label).foreach(classNamed))

  private def impliedBy(n: NodeType): Seq[ClassName] =
    n.labels.toSeq.flatMap(_.implied).map(classNamed)

  /** Class names in this schema by the class names in the schema that the generator read. */
  private val classOfOriginal: Map[OriginalClass, ClassName] =
    for
      (id, n) <- model.nodes
      name <- nodeCustom.get(id).flatMap(_.name)
        .orElse(n.identifierLabel.map(l => OriginalClass(l.verbatim)))
    yield name -> classOfNode(id)

  /** The parents in the custom data, by their names in this schema. */
  private def customParents(c: ClassCustom): (Option[ClassName], Seq[ClassName]) = {
    def nameOf(original: OriginalClass) =
      classOfOriginal.getOrElse(original, original.className)
    (c.isA.map(nameOf), c.mixins.map(nameOf))
  }

  private val nodeOfClass: Map[ClassName, NodeType] =
    model.nodes.map((id, n) => classOfNode(id) -> n)

  private val classes = mutable.LinkedHashMap.empty[ClassName, ClassDefinition]
  private val slots = mutable.LinkedHashMap.empty[SlotName, SlotDefinition]
  private val enums = mutable.LinkedHashMap.empty[EnumName, EnumDefinition]
  private val types = mutable.LinkedHashMap.empty[TypeName, TypeDefinition]

  private def update(name: ClassName)(change: ClassDefinition => ClassDefinition): Unit =
    classes(name) = change(classes.getOrElse(name, ClassDefinition(name = name)))

  private def addAttribute(cls: ClassName, slot: SlotDefinition): Unit =
    update(cls)(c => c.copy(attributes = c.attributes.updated(slot.name, slot)))

  private def addSlot(cls: ClassName, slot: SlotDefinition): Unit = {
    slots(SlotName(slot.name)) = slot
    update(cls)(c => c.copy(slots = c.slots :+ Reference(slot.name)))
  }

  /** The class of the end's node or label, or `Any`. */
  private def classOf(end: RelationshipEnd): ClassName =
    end.node.flatMap(classOfNode.get).orElse(end.label.map(classNamed)).getOrElse(anyClass)

  private def ownerOf(r: RelationshipType, custom: Option[RelationshipCustom]): ClassName =
    classOf(if custom.exists(_.reversed) then r.to else r.from)

  private def targetOf(r: RelationshipType, custom: Option[RelationshipCustom]): ClassName =
    classOf(if custom.exists(_.reversed) then r.from else r.to)

  private val (anyEnd, withEnds) =
    entries.partition((_, r, _) => anyNode(r.from) || anyNode(r.to))

  private val (ofClasses, ofSlots) = {
    // One relationship with properties makes the whole type a class
    val classTypes = withEnds.collect {
      case (_, r, None) if r.properties.nonEmpty => r.relationshipType
    }.toSet
    withEnds.partition { (_, r, custom) =>
      custom.fold(classTypes(r.relationshipType))(_.className.isDefined)
    }
  }

  /** Classes by relationship type. */
  private val classOfType: Map[RelType, ClassName] = {
    val known = ofClasses.collect {
      case (_, r, Some(c)) if c.value.isEmpty && c.slot.isEmpty =>
        r.relationshipType -> ClassName(c.className.get)
    }.toMap
    ofClasses.collect { case (_, r, None) => r.relationshipType }.distinct
      .map(t => t -> known.getOrElse(t, newClass(t, t.className))).toMap
  }

  /** Up to OGS 1.2.0, `name` is the name in the database. */
  private def databaseName(id: String, p: Property): PropertyKey =
    PropertyKey(p.name.filter(_.trim.nonEmpty).getOrElse(id))

  /** Slot names in the custom data, by class and relationship type. */
  private val slotOfType: Map[(ClassName, RelType), SlotName] = ofSlots.flatMap((_, r, c) =>
    c.flatMap(_.slot).map(s => (ownerOf(r, c), r.relationshipType) -> SlotName(s)),
  ).toMap

  private lazy val hierarchy: Hierarchy = {
    val parents = mutable.HashMap.empty[ClassName, Set[ClassName]]
    def add(cls: ClassName, others: Iterable[ClassName]): Unit =
      if others.nonEmpty then parents(cls) = parents.getOrElse(cls, Set.empty) ++ others
    def custom(c: ClassCustom) = {
      val (isA, mixins) = customParents(c)
      isA ++ mixins
    }
    model.nodes.foreach { (id, n) =>
      add(classOfNode(id), impliedBy(n))
      nodeCustom.get(id).foreach(c => add(classOfNode(id), custom(c)))
    }
    modelCustom.classes.foreach((name, c) => add(ClassName(name), custom(c)))
    Hierarchy(parents)
  }

  /** New slot names, where two attributes of a class or its ancestors would get the same name. */
  private val attributeRenames: Map[(ClassName, Source), SlotName] = {
    // The generator always writes the id
    val generated = modelCustom.id.isDefined
    val uses = Vector.newBuilder[Use]
    for (id, n) <- model.nodes; (key, p) <- n.properties do {
      val name = databaseName(key, p)
      val slot = customOf(p).slot
      uses += Use(
        element = s"$id.$key",
        cls = classOfNode(id),
        source = Source(Kind.Property, name),
        wanted = SlotName(slot.getOrElse(name.encoded)),
        fixed = slot.isDefined,
        generated = slot.isDefined || generated,
      )
    }
    def fixed(id: String, cls: ClassName, kind: Kind, name: SourceName, slot: SlotName) =
      uses += Use(id, cls, Source(kind, name), slot, fixed = true, generated = true)
    ofSlots.foreach { (id, r, c) =>
      val owner = ownerOf(r, c)
      slotOfType.get((owner, r.relationshipType)) match {
        case Some(slot) => fixed(id, owner, Kind.Relationship, r.relationshipType, slot)
        case None =>
          val source = Source(Kind.Relationship, r.relationshipType)
          val wanted = SlotName.from(r.relationshipType.base)
          uses += Use(id, owner, source, wanted, fixed = false, generated = false)
      }
      c.flatMap(_.inverse).foreach(i =>
        fixed(id, targetOf(r, c), Kind.Inverse, SourceName(i), SlotName(i)),
      )
    }
    for (id, r, c) <- ofClasses; slot <- c.flatMap(_.slot) do
      fixed(id, classOf(r.from), Kind.Holder, SourceName(slot), SlotName(slot))
    val built = uses.result()
    val renames = AttributeNames.renames(built, hierarchy)
    if renames.nonEmpty then
      built.distinctBy(u => (u.cls, u.source)).foreach(u =>
        renames.get((u.cls, u.source)).foreach(name =>
          warn(RenamedGraphElement(graphElement = u.element, name = name)),
        ),
      )
    renames
  }

  /** Names of properties that relationships have too, in the same class or a related one. */
  private val sharedNames: Set[(ClassName, SourceName)] =
    AttributeNames.sharedWithProperty(
      withEnds.flatMap((_, r, c) =>
        (ownerOf(r, c), r.relationshipType) +:
          c.flatMap(_.inverseAlias).map((targetOf(r, c), _)).toSeq,
      ).filter((_, name) => name.isEncoded),
      for (id, n) <- model.nodes.toSeq; (key, p) <- n.properties.toSeq
      yield (classOfNode(id), databaseName(key, p)),
      hierarchy,
    )

  private val enumNames = mutable.HashMap.empty[(ClassName, SlotName), EnumName]

  private def enumOf(cls: ClassName, attribute: SlotName): EnumName =
    enumNames.getOrElseUpdate(
      (cls, attribute),
      elementNames(EnumName.from(SourceName(s"${cls}_$attribute").base)),
    )

  private def schema: SchemaDefinition = {
    model.extensions.foreach { e =>
      if e.dataSourceTables.isDefined then
        warn(ExtensionNotRead(graphElement = model.id, extension = "data_source_tables"))
      if e.dataSourceMappings.isDefined then
        warn(ExtensionNotRead(graphElement = model.id, extension = "data_source_mappings"))
      if e.tools.isDefined then warn(ExtensionNotRead(graphElement = model.id, extension = "tools"))
    }
    model.nodes.foreach((id, n) => node(id, n))
    modelCustom.classes.foreach((name, c) => declare(ClassName(name), c))
    readRelationships()
    if usesAny || classes.contains(anyClass) then
      update(anyClass)(_.copy(classUri = Some(Uri(linkmlNamespace + "Any"))))
    SchemaDefinition(
      id = Uri(schemaId),
      name = model.id,
      title = model.name.map(PlainText.apply),
      description = model.description.map(PlainText.apply),
      version = Some(model.version),
      prefixes = VectorMap("linkml" -> Prefix("linkml", Uri(linkmlNamespace))),
      defaultRange = Some(Reference("string")),
      imports = Seq(Uri(linkmlNamespace + "types")),
      classes = VectorMap.from(
        classes.map((name, c) => name -> c.copy(alias = classAliases.get(name).map(_.verbatim))),
      ),
      slotDefinitions = VectorMap.from(slots),
      enums = VectorMap.from(enums),
      types = VectorMap.from(types),
    )
  }

  private var usesAny = false

  private def declare(name: ClassName, c: ClassCustom): Unit = {
    val (isA, mixins) = customParents(c)
    update(name)(cls =>
      cls.copy(
        `abstract` = c.isAbstract,
        mixin = c.mixin,
        isA = isA.map(Reference.apply),
        mixins = mixins.map(Reference.apply),
        representsRelationship = c.representsRelationship,
        treeRoot = c.treeRoot,
        description = c.description.map(PlainText.apply).orElse(cls.description),
        title = c.title.map(PlainText.apply).orElse(cls.title),
      ),
    )
  }

  private def node(id: String, n: NodeType): Unit = {
    val name = classOfNode(id)
    if n.identifierLabel.isEmpty then warn(UnlabelledNode(graphElement = id, classLabel = name))
    val custom = nodeCustom.get(id)
    n.labels.toSeq.flatMap(_.optional).foreach(l =>
      warn(OptionalLabel(graphElement = id, label = l.verbatim)),
    )
    extensionsOf(id, n.extensions)
    val implied = impliedBy(n)
    // Without custom data, `is_a` is the implied label that implies most of the others
    val (isA, mixins) = custom.filter(c => c.isA.isDefined || c.mixins.nonEmpty)
      .map(customParents)
      .getOrElse {
        def above(cls: ClassName) = nodeOfClass.get(cls).toSeq.flatMap(impliedBy)
        val parent = implied.maxByOption(l => above(l).count(implied.contains))
        val covered = parent.toSeq.flatMap(above).toSet ++ parent
        (parent, implied.filterNot(covered))
      }
    implied.filterNot(nodeOfClass.contains).foreach(l =>
      if !classes.contains(l) && !modelCustom.classes.contains(l) then
        update(l)(_.copy(`abstract` = true)),
    )
    update(name)(c =>
      c.copy(
        isA = isA.map(Reference.apply),
        mixins = mixins.map(Reference.apply),
        description = n.description.map(PlainText.apply),
        title = custom.flatMap(_.title).map(PlainText.apply),
        aliases = n.aliases.map(PlainText.apply),
        classUri = n.reference.filter(UriCurieValidator.isValidUri).map(Uri.apply),
        representsRelationship = custom.exists(_.representsRelationship),
        treeRoot = custom.exists(_.treeRoot),
      ),
    )
    val read = properties(
      name,
      id,
      n.properties,
      n.constraints,
      p => attributeRenames.getOrElse((name, Source(Kind.Property, p)), SlotName.narrow(p.encoded)),
    )
    val parentSlots = isA.flatMap(classes.get).map(_.attributes).getOrElse(Map.empty)
    read.slots.foreach(s => if !parentSlots.get(s.name).contains(s) then addAttribute(name, s))
    update(name)(c => c.copy(uniqueKeys = c.uniqueKeys ++ read.uniqueKeys))
  }

  private def extensionsOf(element: String, extensions: Option[Extensions]): Unit =
    extensions.foreach { e =>
      val others = e.custom.toSeq.flatMap {
        case org.virtuslab.yaml.Node.MappingNode(entries, _) =>
          entries.keys.collect {
            case org.virtuslab.yaml.Node.ScalarNode(k, _) if k != LinkmlCustom.key => k
          }
        case _ => Seq("custom")
      }
      if others.nonEmpty then warn(ExtensionNotRead(graphElement = element, extension = "custom"))
      if e.indexes.isDefined then
        warn(ExtensionNotRead(graphElement = element, extension = "indexes"))
      if e.display.isDefined then
        warn(ExtensionNotRead(graphElement = element, extension = "display"))
      if e.tools.isDefined then warn(ExtensionNotRead(graphElement = element, extension = "tools"))
    }

  private final case class Read(slots: Seq[SlotDefinition], uniqueKeys: Map[String, UniqueKey])

  private def properties(
      owner: ClassName,
      element: String,
      props: Map[String, Property],
      constraints: Map[String, Constraint],
      nameOf: PropertyKey => SlotName,
  ): Read = {
    val read = mutable.LinkedHashMap.from(
      props.map((id, p) => id -> property(owner, s"$element.$id", id, p, nameOf)),
    )
    val keys = mutable.LinkedHashMap.empty[String, UniqueKey]
    def unique(name: String, ids: Seq[String]) =
      keys(name) =
        UniqueKey(uniqueKeyName = name, uniqueKeySlots = ids.map(i => Reference(read(i).name)))
    // Same ids as the upstream library gives the expanded shorthand
    val shorthand = props.toSeq.flatMap { (id, p) =>
      val suffix = s"${element}_${p.name.getOrElse(id)}"
      p.key.filter(identity).map(_ => (s"key_$suffix", ConstraintType.KEY, Seq(id))) ++
        p.unique.filter(identity).map(_ => (s"unique_$suffix", ConstraintType.UNIQUE, Seq(id))) ++
        p.mustExist.filter(identity).map(_ => (s"exists_$suffix", ConstraintType.EXISTS, Seq(id)))
    }
    val all = shorthand ++ constraints.toSeq.map((id, c) => (id, c.constraintType, c.properties))
    var identified = false
    all.foreach { (id, kind, ids) =>
      val known = ids.filter(read.contains)
      kind match {
        case ConstraintType.EXISTS => known.foreach(i => read(i) = read(i).copy(required = true))
        case ConstraintType.UNIQUE => unique(id, known)
        case ConstraintType.KEY =>
          known match {
            case Seq(only) if !identified =>
              identified = true
              read(only) =
                if customOf(props(only)).key then read(only).copy(key = true, required = true)
                else read(only).copy(identifier = true)
            case _ =>
              if !keys.contains(id) then {
                warn(InexpressibleConstraint(graphElement = element, constraint = id))
                known.foreach(i => read(i) = read(i).copy(required = true))
                unique(id, known)
              }
          }
        case ConstraintType.PROPERTY_TYPE =>
      }
    }
    Read(
      read.values.toSeq.map(s => if s.identifier then s.copy(required = false) else s),
      VectorMap.from(keys.toSeq.sortBy(_._1)),
    )
  }

  private def property(
      owner: ClassName,
      element: String,
      id: String,
      p: Property,
      nameOf: PropertyKey => SlotName,
  ): SlotDefinition = {
    extensionsOf(element, p.extensions)
    val custom = customOf(p)
    val dbName = databaseName(id, p)
    val name = custom.slot.fold(nameOf(dbName))(SlotName.apply)
    val neo4j = p.propertyType.getOrElse("ANY")
    val listOf = Neo4jTypes.element(neo4j)
    // Like OGS 3.0.0, read `LIST<ANY>` as `ANY`
    val list = listOf.exists(_ != "ANY") || custom.multivalued
    val (base, exact) = Neo4jTypes.linkmlType(listOf.getOrElse(neo4j))
    if !exact then warn(InexactPropertyType(graphElement = element, datatype = neo4j))
    val values = p.oneOf.nonEmpty && base == "string"
    if p.oneOf.nonEmpty && !values then
      warn(NonStringValues(graphElement = element, datatype = neo4j))
    val range =
      if values then {
        val enumName = custom.range.fold(enumOf(owner, name))(EnumName.apply)
        enums.getOrElseUpdate(
          enumName,
          EnumDefinition(
            name = enumName,
            permissibleValues = SourceName.permissibleValues(p.oneOf),
          ),
        )
        enumName
      } else
        custom.range.fold(base) { r =>
          if modelCustom.enums.contains(r) then
            enums.getOrElseUpdate(EnumName(r), EnumDefinition(name = r))
          else declareType(TypeName(r), base)
          r
        }
    if range == anyClass then usesAny = true
    SlotDefinition(
      name = name,
      alias = Option.when(dbName.verbatim != name)(dbName.verbatim),
      range = Some(Reference(range)),
      multivalued = list,
      required = p.mustExist.contains(true),
      pattern = p.pattern.orElse(custom.pattern),
      minimumValue = custom.minimumValue.map(LinkmlAny.apply),
      maximumValue = custom.maximumValue.map(LinkmlAny.apply),
      minimumCardinality = custom.minimumCardinality,
      maximumCardinality = custom.maximumCardinality,
      relationalRole = custom.relationalRole.flatMap(RelationshipClass.role),
      description = p.description.map(PlainText.apply),
      title = custom.title.map(PlainText.apply),
      aliases = p.aliases.map(PlainText.apply),
      slotUri = p.reference.filter(UriCurieValidator.isValidUri).map(Uri.apply),
    )
  }

  private def declareType(name: TypeName, base: String): Unit =
    if !Neo4jOntologyConversion.builtInTypes(name) && !types.contains(name) then {
      types(name) = modelCustom.types.get(name).fold(
        TypeDefinition(name = name, typeof = Some(Reference(base))),
      ) { t =>
        TypeDefinition(
          name = name,
          typeof = t.typeof.map(Reference.apply),
          base = t.base,
          typeUri = t.uri.map(Uri.apply),
          pattern = t.pattern,
          minimumValue = t.minimumValue.map(LinkmlAny.apply),
          maximumValue = t.maximumValue.map(LinkmlAny.apply),
        )
      }
      modelCustom.types.get(name).flatMap(_.typeof).foreach(t => declareType(TypeName(t), base))
    }

  private def withCounts(slot: SlotDefinition, end: RelationshipEnd): SlotDefinition = {
    val min = end.count.orElse(end.minCount)
    val max = end.count.orElse(end.maxCount)
    val single = max.contains(1)
    slot.copy(
      multivalued = !single,
      required = min.exists(_ >= 1),
      minimumCardinality = min.filter(_ > 1),
      maximumCardinality = max.filter(_ > 1),
    )
  }

  private def hasCounts(end: RelationshipEnd): Boolean =
    end.count.isDefined || end.minCount.isDefined || end.maxCount.isDefined

  private def readRelationships(): Unit = {
    entries.foreach((id, r, _) => extensionsOf(id, r.extensions))
    anyEnd.foreach((id, _, _) => warn(AnyNodeEnd(graphElement = id)))
    val position = entries.map(_._1).zipWithIndex.toMap
    ofSlots.groupBy((_, r, custom) => slotKey(r, custom)).toSeq
      .sortBy((_, group) => position(group.head._1))
      .foreach((key, group) => slotOf(key, group))
    ofClasses.groupBy((_, r, custom) =>
      custom.flatMap(_.className).fold(classOfType(r.relationshipType))(ClassName.apply),
    )
      .toSeq
      .sortBy((_, group) => position(group.head._1))
      .foreach((name, group) => relationshipClass(name, group))
  }

  /** Whether an ancestor of `cls` has the slot `name` with `any_of`. */
  private def inheritedAnyOf(cls: ClassName, name: SlotName): Boolean =
    classes.get(cls).toSeq.flatMap(c => c.isA.toSeq ++ c.mixins)
      .map(r => ClassName(r.value)).exists(p =>
        classes.get(p).exists(_.attributes.get(name).exists(_.anyOf.nonEmpty)) ||
          inheritedAnyOf(p, name),
      )

  private def anyNode(end: RelationshipEnd): Boolean = end.node.isEmpty && end.label.isEmpty

  private def labelClass(name: ClassName): Unit =
    if !nodeOfClass.contains(name) && !modelCustom.classes.contains(name) then
      update(name)(_.copy(`abstract` = true))

  /** The class with the slot, and the slot name. */
  private def slotKey(
      r: RelationshipType,
      custom: Option[RelationshipCustom],
  ): (ClassName, SlotName) = {
    val owner = ownerOf(r, custom)
    owner -> custom.flatMap(_.slot).map(SlotName.apply)
      .orElse(slotOfType.get((owner, r.relationshipType)))
      .orElse(attributeRenames.get((owner, Source(Kind.Relationship, r.relationshipType))))
      .getOrElse(SlotName.from(r.relationshipType.base))
  }

  /** The relationship type as a slot alias, if it isn't ASCII and no other attribute has it. */
  private def typeAlias(cls: ClassName, relationshipType: RelType): Option[RelType] =
    Option.when(
      relationshipType.isEncoded && !aliasTaken(cls, relationshipType),
    )(relationshipType)

  private def aliasTaken(cls: ClassName, alias: SourceName): Boolean =
    sharedNames((cls, alias)) || classes.get(cls).exists(
      _.attributes.values.exists(_.alias.contains(alias.verbatim)),
    )

  private def slotOf(key: (ClassName, SlotName), group: Seq[Entry]): Unit = {
    val (owner, name) = key
    val (id, first, custom) = group.head
    val alias = typeAlias(owner, first.relationshipType)
    val reversed = custom.exists(_.reversed)
    group.foreach((gid, r, _) =>
      if r.relationshipType.verbatim != alias.fold(upperSnake(name))(_.verbatim) then
        warn(
          UnderivableRelationshipType(
            graphElement = gid,
            relationshipType = r.relationshipType.verbatim,
          ),
        ),
    )
    def said(r: RelationshipType) =
      (
        r.description,
        r.aliases,
        r.reference,
        r.from.copy(node = None, label = None),
        r.to.copy(node = None, label = None),
      )
    if group.map((_, r, _) => said(r)).distinct.sizeIs > 1 then
      warn(MergedRelationships(relationships = group.map(_._1)))
    val targets = group.map((_, r, _) => classOf(if reversed then r.from else r.to)).distinct
    if targets.contains(anyClass) then usesAny = true
    val (own, other) = if reversed then (first.to, first.from) else (first.from, first.to)
    val slot = withCounts(
      SlotDefinition(
        name = name,
        alias = alias.map(_.verbatim),
        range = Some(Reference(targets.head)),
        // Also for one range that narrows the parent's `any_of`
        anyOf =
          if targets.sizeIs > 1 || inheritedAnyOf(owner, name) then
            targets.map(t => AnonymousSlotExpression(range = Some(Reference(t))))
          else Nil,
        inlined = custom.exists(_.inlined),
        inlinedAsList = custom.exists(_.inlinedAsList),
        relationalRole = custom.flatMap(_.relationalRole).flatMap(RelationshipClass.role),
        description = first.description.map(PlainText.apply),
        title = custom.flatMap(_.title).map(PlainText.apply),
        aliases = first.aliases.map(PlainText.apply),
        slotUri = first.reference.filter(UriCurieValidator.isValidUri).map(Uri.apply),
      ),
      own,
    )
    (owner +: targets).foreach(labelClass)
    custom.flatMap(_.inverse) match {
      case Some(inverse) =>
        addSlot(owner, slot.copy(inverse = Some(Reference(inverse))))
        targets.foreach(t =>
          addSlot(
            t,
            withCounts(
              SlotDefinition(
                name = inverse,
                alias = custom.flatMap(_.inverseAlias).filterNot(aliasTaken(t, _))
                  .map(_.verbatim),
                range = Some(Reference(owner)),
                inverse = Some(Reference(name)),
              ),
              other,
            ),
          ),
        )
      case None =>
        if hasCounts(other) then
          warn(CountWithoutSlot(graphElement = id, end = if reversed then "from" else "to"))
        addAttribute(owner, slot)
    }
  }

  private def relationshipClass(name: ClassName, group: Seq[Entry]): Unit = {
    val (id, first, customOpt) = group.head
    val custom = customOpt.getOrElse(RelationshipCustom())
    // The `from` class holds it in a slot and is its subject
    val held = custom.slot.isDefined && custom.subject.isEmpty
    val froms = group.map((_, r, _) => classOf(r.from)).distinct
    val tos = group.map((_, r, _) => classOf(r.to)).distinct
    if froms.contains(anyClass) || tos.contains(anyClass) then usesAny = true
    val pairs = group.map((_, r, _) => (classOf(r.from), classOf(r.to))).distinct
    if pairs.sizeIs < froms.size * tos.size then warn(SomeEndPairs(graphElement = id))
    if !held && custom.value.isEmpty && first.relationshipType.isEncoded then
      classAliases(name) = first.relationshipType
    group.foreach { (gid, r, c) =>
      // The type of an inlined class is the slot name, or the class name in older models
      val expected = c.flatMap(_.value).fold(
        Set(upperSnake(name)) ++ c.flatMap(_.slot).filter(_ => held).map(upperSnake),
      )(v => Set(upperSnake(v)))
      val kept =
        if c.exists(_.value.isDefined) then r.relationshipType.isEncoded
        else if held then typeAlias(classOf(r.from), r.relationshipType).isDefined
        else classAliases.get(name).contains(r.relationshipType)
      if !kept && !expected(r.relationshipType.verbatim) then
        warn(
          UnderivableRelationshipType(
            graphElement = gid,
            relationshipType = r.relationshipType.verbatim,
          ),
        )
    }
    def ranged(slot: SlotDefinition, ranges: Seq[String]) =
      slot.copy(
        range = Some(Reference(ranges.head)),
        anyOf = if ranges.sizeIs > 1 then
          ranges.map(t => AnonymousSlotExpression(range = Some(Reference(t))))
        else Nil,
      )
    // A relationship always has both ends
    def required(slot: String) = customOpt.fold(true)(_.required.contains(slot))
    def endName(cls: String, fallback: String, taken: Set[String]) = {
      val n = Case.base(cls)
      if taken(n) || n.isEmpty then fallback else n
    }
    val ends: Seq[SlotDefinition] = custom.nodes match {
      case Some(nodes) =>
        Seq(
          ranged(
            RelationshipClass.end(nodes, froms.head, RelationalRoleEnum.Node, required(nodes))
              .copy(multivalued = true, exactCardinality = Some(2)),
            (froms ++ tos).distinct,
          ),
        )
      case None =>
        val subjectName = custom.subject.getOrElse(endName(froms.head, "subject", Set.empty))
        val objectName = custom.obj.getOrElse(endName(tos.head, "object", Set(subjectName)))
        val subject = Option.unless(held)(
          ranged(
            RelationshipClass.end(
              subjectName,
              froms.head,
              RelationalRoleEnum.Subject,
              required(subjectName),
            ),
            froms,
          ),
        )
        val obj = ranged(
          RelationshipClass.end(
            objectName,
            tos.head,
            RelationalRoleEnum.Object,
            required(objectName),
          ),
          tos,
        )
        val predicate = custom.predicate.map { p =>
          val range = EnumName(
            custom.predicateRange.getOrElse(EnumName.from(SourceName(p).base)),
          )
          enums(range) = EnumDefinition(
            name = range,
            permissibleValues = VectorMap.from(
              group.flatMap((_, r, c) => c.flatMap(_.value).map(_ -> r.relationshipType))
                .distinctBy(_._1).map((v, t) =>
                  v -> PermissibleValue(
                    text = v,
                    alias = SourceName.original(Some(t.verbatim)).map(_.verbatim),
                  ),
                ),
            ),
          )
          RelationshipClass.end(p, range, RelationalRoleEnum.Predicate, required(p))
        }
        subject.toSeq ++ predicate ++ Seq(obj)
    }
    def said(r: RelationshipType) =
      (r.description, r.aliases, r.reference, r.properties, r.constraints)
    if group.map((_, r, _) => said(r)).distinct.sizeIs > 1 then
      warn(MergedRelationships(relationships = group.map(_._1)))
    group.foreach { (gid, r, _) =>
      if !held && hasCounts(r.from) then warn(CountWithoutSlot(graphElement = gid, end = "from"))
      if hasCounts(r.to) then warn(CountWithoutSlot(graphElement = gid, end = "to"))
    }
    // The first definition of each property wins
    val allProperties = group.foldLeft(VectorMap.empty[String, Property])((acc, e) =>
      e._2.properties.foldLeft(acc)((a, p) => if a.contains(p._1) then a else a + p),
    )
    val allConstraints = group.foldLeft(VectorMap.empty[String, Constraint])((acc, e) =>
      e._2.constraints.foldLeft(acc)((a, c) => if a.contains(c._1) then a else a + c),
    )
    val names = UniqueNames()
    ends.foreach(e => names.reserve(SlotName(e.name)))
    allProperties.values.flatMap(p => customOf(p).slot).map(SlotName.apply)
      .foreach(names.reserve)
    // Merged relationships can have the same property under several ids
    val propertyNames = mutable.HashMap.empty[PropertyKey, SlotName]
    def nameOf(property: PropertyKey) = propertyNames.getOrElseUpdate(
      property, {
        val wanted = SlotName.narrow(property.encoded)
        val slot = names(wanted)
        if slot != wanted then
          warn(RenamedGraphElement(graphElement = s"$id.${property.verbatim}", name = slot))
        slot
      },
    )
    val read = properties(name, id, allProperties, allConstraints, nameOf)
    classes(name) = RelationshipClass(
      name,
      ends,
      read.slots,
      description = first.description,
    ).copy(
      title = custom.title.map(PlainText.apply),
      aliases = first.aliases.map(PlainText.apply),
      classUri = first.reference.filter(UriCurieValidator.isValidUri).map(Uri.apply),
      uniqueKeys = read.uniqueKeys,
    )
    // Each class gets the holder slots of its own relationships
    if held && custom.nodes.isEmpty then
      group.flatMap((_, r, c) => c.flatMap(h => h.slot.map(s => (classOf(r.from), s, r, h))))
        .distinctBy((from, holder, _, _) => (from, holder))
        .foreach { (from, holder, r, h) =>
          addAttribute(
            from,
            withCounts(
              SlotDefinition(
                name = holder,
                // With a predicate value, the type belongs to the value
                alias = if h.value.isDefined then None
                else typeAlias(from, r.relationshipType).map(_.verbatim),
                range = Some(Reference(name)),
                inlined = h.inlined,
                inlinedAsList = h.inlinedAsList,
                description = h.slotDescription.map(PlainText.apply),
                title = h.slotTitle.map(PlainText.apply),
              ),
              r.from,
            ),
          )
        }
    (froms ++ tos).foreach(labelClass)
  }
}

private object Neo4jOntologyConversion {

  lazy val builtInTypes: Set[TypeName] =
    SchemaView.loadSchemaViewFromString(
      """id: https://example.org/types
        |name: types
        |imports:
        |  - linkml:types
        |""".stripMargin,
    ).fold(_ => Set.empty, _.types.keySet)
}
