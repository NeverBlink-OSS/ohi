package eu.neverblink.linkml.generator.rust

import eu.neverblink.linkml.generator.jsonschema.JsonRenamer
import eu.neverblink.linkml.generator.util.{DataName, TargetName}
import eu.neverblink.linkml.generator.options.{RustDateType, RustGeneratorOptions, RustPython}
import eu.neverblink.linkml.generator.util.{metadataLanguage, DocLines}
import eu.neverblink.linkml.metamodel.CommonMetadata
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Builds the model of a crate from a schema. */
private[rust] final class CrateBuilder(options: RustGeneratorOptions)(using sv: SchemaView) {
  import CrateBuilder.*

  private given RustGeneratorOptions = options

  /** The doc comment text of an element: its title and description, or `None` if it has neither. */
  private def docText(element: CommonMetadata): Option[String] =
    Option(DocLines(element)).filter(_.nonEmpty).map(_.mkString("\n"))

  def crate(name: String): Crate = {
    val types = sv.types.values.toSeq.sortBy(t => sv.elementOrder(t._type))
      .map(t => t -> TypeAlias(RustRenamer.typeName(t), aliasTarget(t)))
    val slotAliases = slots.map { s =>
      val target = rustType(ElementName.of(s.derivedRange))
      s -> TypeAlias(
        RustRenamer.slotName(s),
        if s.slot.multivalued then s"Vec<$target>" else target,
      )
    }
    val classes = sv.sortedClasses.map(c => c -> rustClass(c))
    val traits = sv.sortedClasses.map(polyTrait)
    // `subproperties` is filled while the classes and traits are built
    val subpropertyEnums = subproperties.toSeq.flatMap((s, e) => e.map(s -> _))
    // Every identifier in the alias targets and field types, to find out which imports the crate
    // needs
    val used = ((types ++ slotAliases).map(_._2.target) ++ classes.flatMap(_._2 match {
      case s: RustClass.Struct => s.properties.map(_.range.fieldType)
      case _ => Nil
    })).flatMap(_.split("\\W+")).toSet
    val chronoTypes = Seq("NaiveDate", "DateTime", "FixedOffset").filter(used)
    val merge = classes.exists(_._1.cls.annotations.contains(mergeAnnotation))
    Crate(
      name,
      crateVersion(sv.root.version),
      types,
      slotAliases,
      sv.enums.values.toSeq.sortBy(e => sv.elementOrder(e._enum)).map(e => e -> rustEnum(e)),
      subpropertyEnums,
      classes,
      traits,
      baseImports(options.python == RustPython.Pyo3Stubs, merge, chronoTypes.nonEmpty) ++
        Option.when(chronoTypes.nonEmpty)(chrono.copy(objects = chronoTypes)),
      rootStruct,
      used(RustSupport.localizedTextName),
    )
  }

  /** The struct of the `tree_root` class of the main schema. With `handwritten_lib`, `lib.rs` gets
    * a function that loads a YAML file into it.
    */
  private def rootStruct: Option[RootStruct] =
    sv.sortedClasses
      .find(c => c.definingSchema == sv.root && !c.cls.mixin && c.cls.treeRoot)
      .map(c => RootStruct(RustRenamer.className(c), RustRenamer.loaderName(c)))

  /** The top-level slots, then the attributes of the classes that aren't top-level slots, as they
    * are defined, without the changes of `slot_usage`. An attribute of more than one class is
    * defined by the first of them.
    */
  private lazy val slots: Seq[SlotView] = {
    def sorted(slots: Iterable[SlotView]) = slots.toSeq.sortBy(s => sv.elementOrder(s.slot))
    val attributes = sv.sortedClasses.flatMap(c => c.cls.attributes.keys.map(SlotName(_) -> c))
      .distinctBy(_._1)
      .filterNot((name, _) => sv.slotDefinitions.contains(name))
      .map((name, c) => c.definedSlot(name).get)
    sorted(sv.slotDefinitions.values.map(_.unchangedDerived)) ++ sorted(attributes)
  }

  // Types

  /** The Rust types of dates and datetimes, which the `date_type` option decides. */
  private val (date, dateTime) = options.dateType match {
    case RustDateType.Chrono => ("NaiveDate", "DateTime<FixedOffset>")
    case RustDateType._String => ("String", "String")
  }

  /** The Rust type of the runtime type of [[t]], if it has one. */
  private def baseType(t: TypeView): Option[String] = t.runtimeType match {
    case StringType => Some("String")
    case IntegerType => Some("i64")
    case FloatType | DoubleType | DecimalType => Some("f64")
    case BooleanType => Some("bool")
    case DateType => Some(date)
    case DateTimeType => Some(dateTime)
    case LocalizedTextType => Some(RustSupport.localizedTextName)
    case _ => None
  }

  /** The Rust type of a value of [[t]]: the Rust type of its runtime type, or the alias named after
    * [[t]] if it has a `base` without one, or the Rust type of its `typeof` parent, or `String`.
    */
  private def typeTarget(t: TypeView): String = baseType(t).getOrElse {
    if t._type.base.isDefined then RustRenamer.typeName(t) else parentTarget(t)
  }

  /** The target of the alias `pub type <t> = ...`: the Rust type of its runtime type, or the Rust
    * type of its `typeof` parent, or `String`. For example `pub type integer = i64;`.
    */
  private def aliasTarget(t: TypeView): String = baseType(t).getOrElse(parentTarget(t))

  private def parentTarget(t: TypeView): String =
    t._type.typeof.flatMap(p => sv.types.get(TypeName.of(p))).fold("String")(typeTarget)

  /** The Rust type of a value of [[range]], which names a type, an enum or a class. */
  private def rustType(range: ElementName): String =
    sv.types.get(TypeName.narrow(range)).map(typeTarget)
      .orElse(sv.enums.get(EnumName.narrow(range)).map(RustRenamer.enumName))
      .orElse(classRange(range).map(RustRenamer.className))
      .getOrElse("String")

  /** The class that [[range]] names, or None if it names a type or an enum. */
  private def classRange(range: ElementName): Option[ClassView] =
    sv.classes.get(ClassName.narrow(range))

  // Enums

  /** An enum without permissible values becomes `pub type <enum> = String;`, as its values are
    * defined elsewhere, for example with `reachable_from`.
    */
  private def rustEnum(e: EnumView): RustEnum | TypeAlias =
    if !RustGenerator.definesEnum(e) then TypeAlias(RustRenamer.enumName(e), "String")
    else {
      val values = unique(e._enum.permissibleValues.values.toSeq.map { pv =>
        RustRenamer.permissibleValueName(e, pv) -> JsonRenamer.permissibleValueName(e, pv)
      })
      val descriptions = values.zip(e._enum.permissibleValues.values).flatMap { case ((v, _), pv) =>
        docText(pv).map(v -> _)
      }
      RustEnum(RustRenamer.enumName(e), values, docText(e._enum), descriptions.toMap)
    }

  /** Appends `_` to a variant name until it differs from the names before it. For example, `m`
    * after `M` becomes `M_`.
    */
  private def unique(variants: Seq[(TargetName, DataName)]): Seq[(TargetName, DataName)] = {
    val names = mutable.HashSet.empty[String]
    variants.map { (name, text) =>
      var unique = name
      while !names.add(unique) do unique = TargetName(unique + "_")
      unique -> text
    }
  }

  /** The enums of the slots with `subproperty_of`, by slot name. `None` for a slot whose enum would
    * have no variants.
    */
  private val subproperties = mutable.LinkedHashMap.empty[SlotName, Option[RustEnum]]

  /** The enum of a slot with `subproperty_of: X`: a variant for `X` and for each descendant of `X`
    * by `is_a` and mixins. In the data, a variant is the CURIE of its slot if the range of [[slot]]
    * is `uri`, `curie`, `uriorcurie` or a type derived from them, and the slot name otherwise.
    */
  private def subpropertyEnum(slot: SlotView): Option[RustEnum] =
    slot.slot.subpropertyOf.filter(_ => options.expandSubpropertyOf).flatMap { root =>
      subproperties.getOrElseUpdate(
        slot.name, {
          def withDescendants(s: SlotView): Seq[SlotView] = s +: slots
            .filter(c => (c.slot.isA ++ c.slot.mixins).exists(_.value == s.name))
            .flatMap(withDescendants)
          val uriRange = sv.types.get(TypeName(slot.derivedRange.value))
            .exists(_.ancestorsWithSelf.exists(t => Set("uri", "curie", "uriorcurie")(t.name)))
          val values = slots.filter(_.name == root.value).flatMap(withDescendants).sortBy(_.name)
            .map { s =>
              val text =
                if !uriRange then RustRenamer.underscore(s.name)
                else Option(s.definingPrefixes.compactOrNull(s.uriStr)).getOrElse(s.uriStr)
              RustRenamer.variantName(s.name) -> DataName(text)
            }.distinctBy(_._1)
          Option.when(values.nonEmpty)(RustEnum(RustRenamer.subpropertyEnumName(slot), values))
        },
      )
    }

  // Classes

  /** The classes with the `linkml:Any` URI and no slots. One of them becomes a struct that wraps a
    * `serde_json::Value`, so that it reads any YAML or JSON value, and the others become aliases of
    * it.
    */
  private lazy val anyClasses: Seq[ClassView] =
    sv.sortedClasses.filter(c => c.isAny && classSlots(c).isEmpty)

  /** The class that gets the struct: `Anything` if the schema has it, as the metamodel has, or else
    * the first one.
    */
  private lazy val anyClass: Option[ClassView] =
    anyClasses.sortBy(_.name != "Anything").headOption

  private val slotsByClass = mutable.HashMap.empty[ClassName, Seq[SlotView]]

  /** The slots of a class, own and inherited. */
  private def classSlots(cls: ClassView): Seq[SlotView] =
    slotsByClass.getOrElseUpdate(cls.name, cls.sortedAttributeViews.map(_.slotView))

  private val descendantsByClass = mutable.HashMap.empty[ClassName, Seq[ClassView]]

  /** The descendants of a class, by `is_a` and mixins, depth first. */
  private def descendants(cls: ClassView): Seq[ClassView] =
    descendantsByClass.getOrElseUpdate(
      cls.name,
      cls.children.toSeq.flatMap(c => c +: descendants(c)).distinctBy(_.name),
    )

  /** The classes in the `OrSubtype` enum of a class: its descendants, and the class itself if it
    * can have instances. The class comes last, as serde and the Python bindings try the variants in
    * turn, and the class would also accept the data of a subclass, dropping its extra fields.
    */
  private def subtypeVariants(cls: ClassView): Seq[ClassView] =
    if cls.isConcrete then descendants(cls) :+ cls else descendants(cls)

  /** The ranges of a slot: the ranges of its `exactly_one_of` and `any_of`, which replace its
    * `range` as in SHACL, or else its `range`. A `union_of` type is replaced by its members.
    */
  private def ranges(slot: SlotView): Seq[ElementName] = {
    val members = (slot.slot.exactlyOneOf ++ slot.slot.anyOf).flatMap(_.range.map(ElementName.of))
    (if members.isEmpty then Seq(ElementName.of(slot.derivedRange)) else members).flatMap { r =>
      sv.types.get(TypeName.narrow(r)).map(_.unionAlternatives).filter(_.nonEmpty).fold(Seq(r))(
        _.map(_.name),
      )
    }.distinct
  }

  private val keyOrIdentifierByClass = mutable.HashMap.empty[ClassName, Option[SlotView]]

  /** The identifier of a class, or else its key. */
  private def keyOrIdentifier(cls: ClassView): Option[SlotView] =
    keyOrIdentifierByClass.getOrElseUpdate(
      cls.name,
      cls.identifier.orElse(classSlots(cls).find(_.slot.key)),
    )

  /** A class from [[anyClasses]] becomes the struct of [[anyClass]] or an alias of it. Every other
    * class, including a `linkml:Any` class with slots, becomes a struct with a field for each slot.
    */
  private def rustClass(cls: ClassView): RustClass =
    if anyClasses.contains(cls) then {
      val any = anyClass.get
      if any.name == cls.name then RustClass.Any(RustRenamer.className(cls))
      else RustClass.AnyAlias(RustRenamer.className(cls), RustRenamer.className(any))
    } else {
      val slots = classSlots(cls)
      val merge = cls.cls.annotations.contains(mergeAnnotation)
      val className = RustRenamer.className(cls)
      RustClass.Struct(
        className,
        slots.map(property(_, cls, merge)),
        merge,
        slots.flatMap(slotUnion(_, cls)),
        RustRenamer.unionModuleName(cls),
        keyValue(cls),
        subtypeEnum(cls),
        docText(cls.cls),
      )
    }

  /** The ranges of [[slot]] in [[cls]] and its descendants. */
  private def unionRanges(slot: SlotView, cls: ClassView): Seq[ElementName] =
    (ranges(slot) ++ descendants(cls).flatMap { d =>
      d.derivedAttributes.get(slot.name).toSeq.flatMap(ranges)
    }).distinct

  /** The enum `<slot>_range` in the module of [[cls]]: a variant for each Rust type among the
    * ranges of the slot in [[cls]] and its descendants, and for each type that the trait getter of
    * the slot returns. `None` if that is only one type.
    */
  private def slotUnion(slot: SlotView, cls: ClassView): Option[SlotUnion] = {
    val slotRanges = unionRanges(slot, cls)
    // Ranges with the same Rust type, such as `integer` and a type derived from it, share a
    // variant. The variant of a class with subclasses contains its `OrSubtype` enum, as the fields
    // with that class as their range do.
    val variants = slotRanges.map(r => rustType(r) -> classRange(r).exists(_.children.nonEmpty))
      .map((t, subtypes) => t -> (if subtypes then t + "OrSubtype" else t))
    val getterVariants =
      if !traitSlots(cls).exists(_.name == slot.name) then Nil
      else traitRange(cls, slot).members.map(m => m.typeName -> m.valueType)
    val all = (variants ++ getterVariants).distinctBy(_._1)
    Option.when(all.sizeIs > 1)(SlotUnion(RustRenamer.slotName(slot), all))
  }

  private def property(slot: SlotView, cls: ClassView, merge: Boolean): RustProperty = {
    val (container, inlining) = slotMode(slot)
    val name = RustRenamer.slotName(slot)
    val (key, otherKey) = keys(slot)
    val range = rangeWithSubproperty(cls, slot)
    RustProperty(
      slot.name,
      name,
      Option.when(key != name)(key),
      otherKey,
      inlining,
      container,
      range,
      slot.slot.required,
      slot.slot.multivalued,
      classRange(ElementName.of(slot.derivedRange)).exists(inlinedAsDict),
      merge,
      docText(slot.slot),
      defaultValue(slot, range),
    )
  }

  /** The `ifabsent` value of [[slot]] as a Rust expression, for a slot with one value of a string,
    * integer or boolean type, or of an enum.
    */
  private def defaultValue(slot: SlotView, range: RustRange): Option[String] =
    if slot.slot.multivalued || range.isUnion then None
    else {
      val name = slot.derivedRange.value
      val enumValue = sv.enums.get(EnumName(name)).flatMap { ev =>
        rustEnum(ev) match {
          case e: RustEnum if range.tpe == e.name =>
            slot.ifAbsent(ev)
              .flatMap(pv => e.values.find(_._2 == JsonRenamer.permissibleValueName(ev, pv)))
              .map((variant, _) => s"${e.name}::$variant")
          case _ => None
        }
      }
      enumValue.orElse(sv.types.get(TypeName(name)).flatMap(slot.ifAbsent(_)).collect {
        case s: String if range.tpe == "String" => RustWriter.rustString(s) + ".to_owned()"
        case i: Int if range.tpe == "i64" => i.toString
        case b: Boolean if range.tpe == "bool" => b.toString
      })
    }

  /** The key of a slot in serialized data, and another key that is accepted when reading. If the
    * slot has an `alias`, the alias is the key, and the slot name is also accepted.
    */
  private def keys(slot: SlotView): (String, Option[String]) = {
    val name = RustRenamer.serdeName(slot)
    slot.slot.alias.filter(_ != name).fold((name, None))(alias => (alias, Some(name)))
  }

  /** The container and the inlining of a slot. A class without an identifier is always inlined. A
    * multivalued, inlined class with a key or identifier becomes a `HashMap`, unless the slot has
    * `inlined_as_list`.
    */
  private def slotMode(slot: SlotView): (Option[Container], SlotInline) =
    classRange(ElementName.of(slot.derivedRange)) match {
      case None =>
        (Option.when(slot.slot.multivalued)(Container.List), SlotInline.Primitive)
      case Some(_) if slot.slot.multivalued && slot.slot.inlinedAsList =>
        (Some(Container.List), SlotInline.Inline)
      case Some(range) =>
        val inlined = slot.slot.inlined || range.identifier.isEmpty
        val inlining = if inlined then SlotInline.Inline else SlotInline.Reference
        if !slot.slot.multivalued then (None, inlining)
        else if !inlined then (Some(Container.List), SlotInline.Reference)
        else if keyOrIdentifier(range).isDefined then (Some(Container.Mapping), SlotInline.Inline)
        else (Some(Container.List), SlotInline.Inline)
    }

  private val rangesWithSubproperty = mutable.HashMap.empty[(ClassName, SlotName), RustRange]

  /** The Rust type of the field of [[slot]] in the struct of [[cls]], or the enum of the slot if it
    * has `subproperty_of`.
    */
  private def rangeWithSubproperty(cls: ClassView, slot: SlotView): RustRange =
    rangesWithSubproperty.getOrElseUpdate(
      (cls.name, slot.name),
      subpropertyEnum(slot).fold(rangeOf(cls, slot)) { e =>
        RustRange(e.name, !slot.slot.required, slotMode(slot)._1)
      },
    )

  /** The Rust type of the field of [[slot]] in the struct of [[cls]]. */
  private def rangeOf(cls: ClassView, slot: SlotView): RustRange = {
    val (container, inlining) = slotMode(slot)
    val reference = inlining == SlotInline.Reference
    val slotRanges = ranges(slot)
    def classWithSubtypes(range: ElementName) = classRange(range).exists(_.children.nonEmpty)
    // Ranges with the same Rust type, such as `string` and `uri`, share it
    val single = slotRanges.map(rustType).distinct.sizeIs == 1
    // A reference is the identifier of the object, also when the slot has several class ranges
    val union = !single && !reference
    RustRange(
      tpe =
        if union then unionType(cls, slot)
        else if reference then referenceType(slotRanges)
        else rustType(slotRanges.head),
      optional = !slot.slot.required,
      container = container,
      isClassRange = single && classRange(slotRanges.head).isDefined,
      isReference = reference,
      boxNeeded = boxNeeded(cls, slot),
      hasClassSubtypes = single && classWithSubtypes(slotRanges.head),
      // The variants of the union enum, which also has the ranges of the slot in the descendants
      members =
        if !union then Nil
        else
          unionRanges(slot, cls).map { r =>
            RustRange(
              rustType(r),
              isClassRange = classRange(r).isDefined,
              hasClassSubtypes = classWithSubtypes(r),
            )
          }.distinctBy(_.tpe),
    )
  }

  /** The Rust type of a reference to an object of [[classes]]: the type of their identifier, or
    * `String` if they have identifiers of different types.
    */
  private def referenceType(classes: Seq[ElementName]): String =
    classes.flatMap(classRange).flatMap(_.identifier)
      .map(i => rustType(ElementName.of(i.derivedRange))).distinct match {
      case Seq(t) => t
      case _ => "String"
    }

  /** The path of the union enum of a slot, in the module of its class. */
  private def unionType(cls: ClassView, slot: SlotView): String =
    RustRenamer.unionModuleName(cls) + "::" + SlotUnion.name(RustRenamer.slotName(slot))

  private val boxes = mutable.HashMap.empty[(ClassName, SlotName), Boolean]

  /** Whether the field of [[slot]] in the struct of [[cls]] needs a `Box`: when its value can
    * contain an object of [[cls]], through the ranges of the slots of the classes in between, or
    * through a subclass in an `OrSubtype` enum.
    */
  private def boxNeeded(cls: ClassView, slot: SlotView): Boolean =
    boxes.getOrElseUpdate(
      (cls.name, slot.name),
      slotMode(slot)._2 == SlotInline.Inline &&
        (reachesBack(slot, cls.name) || containsItself(cls, slot)),
    )

  /** Whether a value of [[slot]], a slot of [[cls]], can contain an object of [[cls]] through one
    * of its class ranges.
    */
  private def reachesBack(slot: SlotView, cls: ClassName): Boolean =
    ranges(slot).exists(r => classRange(r).isDefined && canReach(r, cls))

  /** Whether a value of [[range]], the range of a slot of [[cls]], can contain an object of
    * [[cls]], through the ranges of the slots of the classes in between. As [[cls]] has [[range]]
    * among its [[slotRanges]], that's when both are in the same strongly connected component.
    */
  private def canReach(range: ElementName, cls: ClassName): Boolean =
    rangeComponents(range) == rangeComponents(cls)

  /** The strongly connected components of the graph from each class to its [[slotRanges]]. */
  private lazy val rangeComponents = components(sv.classes.keys, slotRanges)

  private val rangesByClass = mutable.HashMap.empty[ElementName, IndexedSeq[ElementName]]

  /** The ranges of the slots of a class, or none for a type or an enum. */
  private def slotRanges(cls: ElementName): IndexedSeq[ElementName] =
    rangesByClass.getOrElseUpdate(
      cls,
      classRange(cls).fold(Vector.empty)(c => classSlots(c).flatMap(ranges).distinct.toVector),
    )

  /** Whether a value of [[slot]], an inlined slot of [[cls]] that [[canReach]] doesn't box, can
    * contain an object of [[cls]] through fields that have a single, inlined, unboxed value. Such a
    * chain makes the struct infinitely large. A `Vec` or `HashMap` keeps its items on the heap, so
    * it doesn't count. As [[heldDirectly]] of [[cls]] has the classes that [[slot]] holds, that's
    * when one of them is in the same strongly connected component as [[cls]].
    */
  private def containsItself(cls: ClassView, slot: SlotView): Boolean =
    slotMode(slot)._1.isEmpty && held(slot).exists(c =>
      heldComponents(c) == heldComponents(cls.name),
    )

  /** The strongly connected components of the graph from each class to its [[heldDirectly]]. */
  private lazy val heldComponents = components(sv.classes.keys, heldDirectly)

  /** The classes that a value of [[slot]] can be: its class ranges and their descendants. */
  private def held(slot: SlotView): Seq[ClassName] =
    ranges(slot).flatMap(classRange).flatMap(c => c +: descendants(c)).map(_.name)

  private val heldByClass = mutable.HashMap.empty[ElementName, IndexedSeq[ClassName]]

  /** The classes held by the fields of a class that [[containsItself]] follows. */
  private def heldDirectly(cls: ElementName): IndexedSeq[ClassName] =
    heldByClass.getOrElseUpdate(
      cls,
      classRange(cls).fold(Vector.empty) { c =>
        classSlots(c).filter { s =>
          slotMode(s) == (None, SlotInline.Inline) && !reachesBack(s, c.name)
        }.flatMap(held).distinct.toVector
      },
    )

  private val keyValues = mutable.HashMap.empty[ClassName, Option[KeyValue]]

  /** The `InlinedPair` implementation of a class, which lets it be inlined as a dict. `None` unless
    * the class has exactly one key or identifier slot.
    */
  private def keyValue(cls: ClassView): Option[KeyValue] =
    keyValues.getOrElseUpdate(
      cls.name, {
        val (keySlots, others) =
          classSlots(cls).partition(s => s.slot.identifier || s.slot.key)
        Option.when(keySlots.sizeIs == 1) {
          val key = keySlots.head
          val (keyName, keyAlias) = keys(key)
          // The value of the short form `key: value`: the only other slot, or else the only one
          // with the `simple_dict_value` annotation, or else the only required one. Its range
          // must be a type, an enum or a class from `anyClasses`.
          val simple = Seq(
            others,
            others.filter(_.slot.annotations.contains("simple_dict_value")),
            others.filter(_.slot.required),
          ).collectFirst { case Seq(v) => v }.filter { v =>
            !v.slot.multivalued && classRange(ElementName.of(v.derivedRange)).forall(
              anyClasses.contains,
            )
          }
          KeyValue(
            RustRenamer.slotName(key),
            keyName,
            rustType(ElementName.of(key.derivedRange)),
            keyAlias.toSeq,
            simple.map { v =>
              SimpleValue(
                RustRenamer.slotName(v),
                keys(v)._1,
                rustType(ElementName.of(v.derivedRange)),
                !v.slot.required,
              )
            },
            !others.exists(s => !s.slot.multivalued && s.slot.required),
          )
        }
      },
    )

  private def subtypeEnum(cls: ClassView): Option[SubtypeEnum] =
    Option.when(cls.children.nonEmpty) {
      val variants = subtypeVariants(cls)
      val designator = cls.typeDesignator
      SubtypeEnum(
        RustRenamer.subtypeEnumName(cls),
        variants.map(RustRenamer.className),
        designator.map(d => keys(d)._1),
        designator.fold(Map.empty)(_ =>
          variants.map(v => RustRenamer.className(v) -> v.typeDesignatorValues).toMap,
        ),
        keyOrIdentifier(cls).filter(_ => inlinedAsDict(cls))
          .map(k => rustType(ElementName.of(k.derivedRange))),
      )
    }

  /** Whether a class can be inlined as a dict: it has a [[keyValue]], and so has every variant of
    * its `OrSubtype` enum, if it has subclasses.
    */
  private def inlinedAsDict(cls: ClassView): Boolean =
    keyValue(cls).isDefined &&
      (cls.children.isEmpty || subtypeVariants(cls).forall(keyValue(_).isDefined))

  // Traits

  private def supers(cls: ClassView): Seq[ClassView] =
    (cls.cls.isA.toSeq ++ cls.cls.mixins).map(p => sv.classes(ClassName.of(p)))

  private val traitSlotsByClass = mutable.HashMap.empty[ClassName, Seq[SlotView]]

  /** The slots that the trait of [[cls]] has getters for: the slots that its `is_a` parent and its
    * mixins don't have.
    */
  private def traitSlots(cls: ClassView): Seq[SlotView] =
    traitSlotsByClass.getOrElseUpdate(
      cls.name, {
        val inherited = supers(cls).flatMap(s => classSlots(s).map(_.name)).toSet
        classSlots(cls).filterNot(s => inherited(s.name))
      },
    )

  private def polyTrait(cls: ClassView): PolyTrait = {
    val slots = traitSlots(cls)
    val names = slots.map(RustRenamer.slotName)
    val promoted = slots.map(traitRange(cls, _))
    val classes = cls +: descendants(cls)
    PolyTrait(
      RustRenamer.className(cls),
      supers(cls).map(RustRenamer.className),
      names.zip(promoted.map(_.getterType)),
      classes.map { d =>
        val own = slots.map(s => rangeWithSubproperty(d, d.derivedAttributes(s.name)))
        PolyImpl(RustRenamer.className(d), names.lazyZip(own).lazyZip(promoted).toSeq)
      },
      classes.filter(_.children.nonEmpty).map { d =>
        PolySubtypeImpl(
          RustRenamer.subtypeEnumName(d),
          subtypeVariants(d).map(RustRenamer.className),
          names.zip(promoted),
        )
      },
    )
  }

  private val traitRanges = mutable.HashMap.empty[(ClassName, SlotName), RustRange]

  /** The return type of the trait getter of [[slot]]: [[promotedRange]], or a union of the field
    * types of [[slot]] in [[cls]] and its descendants, if [[promotedRange]] can't return all of
    * them.
    */
  private def traitRange(cls: ClassView, slot: SlotView): RustRange =
    traitRanges.getOrElseUpdate(
      (cls.name, slot.name), {
        val promoted = promotedRange(cls, slot)
        val fields = (cls +: descendants(cls))
          .flatMap(d => d.derivedAttributes.get(slot.name).map(rangeWithSubproperty(d, _)))
        if fields.forall(holds(promoted, _)) then promoted
        else
          promoted.copy(
            tpe = unionType(cls, slot),
            isClassRange = false,
            isReference = false,
            boxNeeded = false,
            hasClassSubtypes = false,
            members =
              (unionMembers(promoted) ++ fields.flatMap(unionMembers)).distinctBy(_.typeName),
          )
      },
    )

  /** Whether a getter that returns [[getter]] can return a field of type [[field]]. A field with
    * another container (none, `Vec` or `HashMap`) is ignored, as no return type fits both.
    */
  private def holds(getter: RustRange, field: RustRange): Boolean =
    field.container != getter.container || {
      val names = getter.members.map(_.typeName).toSet
      if getter.isUnion then unionMembers(field).forall(m => names(m.typeName))
      else !field.isUnion && field.valueType == getter.valueType
    }

  /** The variants of a union type, or the type itself if it is not a union. */
  private def unionMembers(range: RustRange): Seq[RustRange] =
    if range.isUnion then range.members
    else
      Seq(
        RustRange(
          range.tpe,
          isClassRange = range.isClassRange && !range.isReference,
          hasClassSubtypes = range.hasClassSubtypes && !range.isReference,
        ),
      )

  /** The classes that have each class as a mixin, by the name of the mixin. */
  private lazy val mixinUsers: Map[ClassName, Seq[ClassView]] =
    sv.sortedClasses.flatMap(c => c.cls.mixins.map(ClassName.of).distinct.map(_ -> c))
      .groupMap(_._1)(_._2)

  /** The return type of the trait getter of [[slot]] as LinkML-Py computes it: the Rust types of
    * the ranges of [[slot]] in [[cls]], its descendants, and the classes that have [[cls]] as a
    * mixin and their descendants, as a union if there is more than one. Optional unless all of them
    * require the slot.
    */
  private def promotedRange(cls: ClassView, slot: SlotView): RustRange =
    if subpropertyEnum(slot).isDefined then rangeWithSubproperty(cls, slot)
    else {
      val users = mixinUsers.getOrElse(cls.name, Nil)
      val holders = (cls +: descendants(cls)) ++
        users.flatMap(u => u +: descendants(u))
      val definitions = holders.flatMap(_.derivedAttributes.get(slot.name))
      // A class range counts only if the slot has `inlined: true`, or if the class is from
      // `anyClasses`
      val types = definitions.flatMap { d =>
        ranges(d).flatMap { r =>
          classRange(r) match {
            case Some(c) if anyClasses.contains(c) => Some(r -> rustType(r))
            case Some(_) if d.slot.inlined => Some(r -> rustType(r))
            case Some(_) => None
            case None => Some(r -> rustType(r))
          }
        }
      }.distinctBy(_._2)
      val container = slotMode(slot)._1
      val optional = !definitions.forall(_.slot.required)
      if types.sizeIs > 1 then
        RustRange(
          unionType(cls, slot),
          optional,
          container,
          members = types.map((_, t) => RustRange(t, isClassRange = !primitives(t))),
        )
      else
        types.headOption.fold(rangeOf(cls, slot)) { (range, t) =>
          RustRange(
            t,
            optional,
            container,
            isClassRange = !primitives(t),
            hasClassSubtypes = classRange(range).exists(_.children.nonEmpty),
          )
        }
    }
}

private object CrateBuilder {

  /** The annotation of a class that makes its struct derive `Merge`. */
  private val mergeAnnotation = "rust.linkml.io/generate/merge"

  private val chrono = RustImport("chrono", version = Some("0.4.41"))

  /** The imports that a generated crate may need, with the crates they come from. The writer drops
    * every import and dependency that the generated code doesn't use.
    */
  private def baseImports(stubgen: Boolean, merge: Boolean, chrono: Boolean): Seq[RustImport] =
    Seq(
      RustImport("std::collections", Seq("HashMap", "BTreeMap")),
      // The pyo3 feature turns on serde, because PyO3 uses serde to read Python values
      RustImport(
        "pyo3",
        Seq("prelude::*", "FromPyObject"),
        Some("0.29.3"),
        if chrono then Seq("chrono") else Nil,
        Some("pyo3"),
        Seq("serde"),
      ),
      // chrono supports serde only when its own serde feature is on
      RustImport(
        "serde",
        Seq("Serialize", "Deserialize"),
        Some("1.0"),
        Seq("derive"),
        Some("serde"),
        if chrono then Seq("chrono/serde") else Nil,
      ),
      RustImport("serde_json", Seq("Value"), Some("1.0"), feature = Some("serde")),
      // Only for the YAML loader that `handwritten_lib` puts in `lib.rs`
      RustImport("yaml_serde", version = Some("0.10"), feature = Some("serde")),
      // Adds the field path to errors when reading data from Python
      RustImport("serde_path_to_error", version = Some("0.1.17"), feature = Some("pyo3")),
    ) ++ Option.when(stubgen)(
      RustImport(
        "pyo3-stub-gen",
        Seq(
          "define_stub_info_gatherer",
          "derive::gen_stub_pyclass",
          "derive::gen_stub_pymethods",
        ),
        Some("0.23.1"),
        feature = Some("stubgen"),
        featureDependencies = Seq("pyo3"),
      ),
    ) ++ Option.when(merge)(RustImport("merge", Seq("Merge"), Some("0.2.0")))

  /** The crate version: the schema version if it is a semantic version such as `1.2.3`, as cargo
    * requires, or else `0.0.0`.
    */
  private def crateVersion(version: Option[String]): String =
    version.filter(_.matches("""\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?(\+[0-9A-Za-z.-]+)?""")).getOrElse(
      "0.0.0",
    )

  /** The Rust types that the trait getters don't treat as classes. */
  private val primitives: Set[String] = Set("String", "bool", "f64", "i64")

  /** The strongly connected component of each node of the graph of [[edges]] that can be reached
    * from [[nodes]], as a number. This is Tarjan's algorithm, with a stack of its own rather than
    * recursion, as the paths can be long.
    */
  private def components(
      nodes: Iterable[ElementName],
      edges: ElementName => IndexedSeq[ElementName],
  ): collection.Map[ElementName, Int] = {
    val index = mutable.HashMap.empty[ElementName, Int]
    // The lowest index that can be reached from a node through the nodes not yet in a component
    val low = mutable.HashMap.empty[ElementName, Int]
    val open = mutable.ArrayBuffer.empty[ElementName]
    val isOpen = mutable.HashSet.empty[ElementName]
    val component = mutable.HashMap.empty[ElementName, Int]
    var components = 0
    // The nodes being visited, each with the position of the next edge to follow
    val path = mutable.Stack.empty[(ElementName, Int)]
    def visit(node: ElementName): Unit = {
      index(node) = index.size
      low(node) = index(node)
      open += node
      isOpen += node
      path.push((node, 0))
    }
    for start <- nodes if !index.contains(start) do {
      visit(start)
      while path.nonEmpty do {
        val (node, next) = path.pop()
        val targets = edges(node)
        if next < targets.size then {
          path.push((node, next + 1))
          val target = targets(next)
          if !index.contains(target) then visit(target)
          else if isOpen(target) then low(node) = low(node) min index(target)
        } else {
          if low(node) == index(node) then {
            var member: ElementName = null
            while member != node do {
              member = open.remove(open.size - 1)
              isOpen -= member
              component(member) = components
            }
            components += 1
          }
          path.headOption.foreach((parent, _) => low(parent) = low(parent) min low(node))
        }
      }
    }
    component
  }
}
