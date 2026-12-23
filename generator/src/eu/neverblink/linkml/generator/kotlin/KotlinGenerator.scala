package eu.neverblink.linkml.generator.kotlin

import java.util.Locale
import eu.neverblink.linkml.generator.CharDocumentGenerator
import eu.neverblink.linkml.generator.jsonschema.JsonRenamer
import eu.neverblink.linkml.generator.options.{KotlinDateType, KotlinGeneratorOptions}
import eu.neverblink.linkml.generator.util.{
  DataName,
  TargetName,
  DocLines,
  GeneratedHeader,
  Literals,
  PackageName,
  TreeRootDocument,
}
import eu.neverblink.linkml.generator.util.Pruning.pruning
import eu.neverblink.linkml.generator.util.metadataLanguage
import eu.neverblink.linkml.rdf.io.CharSink
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Generates Kotlin data classes for kotlinx.serialization that load and dump the JSON that the
  * JSON Schema generator describes. The file uses only the common Kotlin library.
  *
  * A mixin, and a class whose subclasses its type designator tells apart, is a sealed interface
  * whose serializer picks the class by the type designator. A concrete one also has an `...Impl`
  * data class. Other classes are data classes.
  */
final class KotlinGenerator(using sv: SchemaView)
    extends CharDocumentGenerator[KotlinGeneratorOptions],
      KotlinRenamer {
  import KotlinGenerator.*

  override protected def defaultOptions: KotlinGeneratorOptions = KotlinGeneratorOptions()

  override protected def writeChars(sink: CharSink, options: KotlinGeneratorOptions): Unit =
    sink.append(generate(options))

  def generate(options: KotlinGeneratorOptions = KotlinGeneratorOptions()): String = {
    options.`package`.foreachFast(PackageName.check(_, PackageName.Language.Kotlin))
    val ctx = Context(definitions(options))(using options)
    checkNames(ctx)
    val out = Code()
    ctx.defs.classes.foreach { cls =>
      if isInterface(cls, ctx) then writeInterface(cls, out, ctx)
      if hasDataClass(cls, ctx) then writeDataClass(cls, out, ctx)
    }
    ctx.defs.enums.foreach(writeEnum(_, out)(using options))
    ctx.defs.document.foreachFast((root, name) => writeDocument(root, name, out, ctx))
    ctx.dicts.foreach((spec, name) => writeDict(spec, name, out, ctx))
    ctx.patterns.foreach { (pattern, name) =>
      out.line(0, s"private val $name = Regex(${kotlinString(pattern)})")
      out.blank()
    }
    val bodyWords = words(out.result)
    val helpers = Helpers.used(bodyWords, options.strict)
    helpers.foreach { h =>
      out.line(0, h.code)
      out.blank()
    }
    val allWords = bodyWords ++ words(helpers.map(_.code).mkString)
    file(packageName(options), out.result.stripTrailing() + "\n", allWords, options.strict)
  }

  /** The package of the generated classes: the option, or the schema's name. */
  def packageName(options: KotlinGeneratorOptions): String =
    options.`package`.getOrElseFast {
      val name =
        sv.root.name.toLowerCase(Locale.ROOT).filter(c => Case.isAlphaLower(c) || Case.isNumeric(c))
      if name.isEmpty || !Case.isAlphaLower(name.head) || KotlinRenamer.keywords(name) then "model"
      else name
    }

  /** The serializer of the whole document as Kotlin code, if there is a tree root. */
  def rootSerializer(options: KotlinGeneratorOptions = KotlinGeneratorOptions()): Option[String] = {
    val defs = definitions(options)
    defs.document.map(_._2).orElse {
      options.pruning.treeRootClass.filter(r => defs.classes.exists(_.name == r.name)).map { r =>
        val optional = r.treeRootInlineType(None) == InlineType.optional
        s"serializer<${className(r)}${if optional then "?" else ""}>()"
      }
    }
  }

  private def definitions(options: KotlinGeneratorOptions): Definitions = {
    val query =
      sv.withTypeDesignatorMembers(options.pruning.derivedQuery(true, true), true, true)
    val classes = sv.sortedClasses.filter(c => !c.isAny && query.reachable(c))
    val enums = sv.enums.values.filter(ev => query.reachable(ev) && definesEnum(ev))
      .toVector.sortBy(ev => sv.elementOrder(ev._enum))
    val root = options.pruning.treeRootClass
      .filter(r => classes.exists(_.name == r.name))
      .filter { r =>
        r.treeRootInlineType(None) match {
          case InlineType.list | InlineType.dict(_) => true
          case _ => false
        }
      }
    Definitions(classes, enums, root.map(r => (r, documentTypeName(sv))))
  }

  /** Fails if two declarations have the same name. */
  private def checkNames(ctx: Context): Unit = {
    val seen = mutable.HashMap.empty[String, String]
    def claim(name: String, owner: String): Unit =
      ctx.names += name
      seen.put(name, owner).foreachFast { other =>
        throw new IllegalArgumentException(
          s"$owner and $other both map to the Kotlin name '$name'. " +
            "Rename one of them to generate Kotlin.",
        )
      }
    ctx.defs.classes.foreach { cls =>
      if isInterface(cls, ctx) then claim(className(cls), s"class '${cls.name}'")
      if hasDataClass(cls, ctx) then claim(dataClassName(cls, ctx), s"class '${cls.name}'")
    }
    ctx.defs.enums.foreach(ev => claim(enumName(ev), s"enum '${ev.name}'"))
    ctx.defs.document.foreachFast((root, name) =>
      claim(name, s"the document type of tree root '${root.name}'"),
    )
  }

  /** The generated classes that have this class in `is_a` or `mixins`. */
  private def subclasses(cls: ClassView, ctx: Context): collection.Seq[ClassView] =
    cls.children.filter(c => ctx.generated(c.name))

  /** Whether the class has subclasses, and is a mixin or picks them by its type designator. Without
    * a designator, loading could only give the class itself.
    */
  private def isInterface(cls: ClassView, ctx: Context): Boolean =
    ctx.interfaces.getOrElseUpdate(
      cls.name, {
        val children = subclasses(cls, ctx)
        children.nonEmpty && (cls.cls.mixin || isDesignatedUnion(cls) ||
          children.exists(_.cls.mixins.exists(_.value == cls.name)))
      },
    )

  /** The generated parents that are interfaces. */
  private def parentsOf(cls: ClassView, ctx: Context): Seq[ClassView] =
    cls.parents.filter(p => ctx.generated(p.name) && isInterface(p, ctx))

  /** Only an abstract designated union has no data class. */
  private def hasDataClass(cls: ClassView, ctx: Context): Boolean =
    !(isInterface(cls, ctx) && !cls.isConcrete && isDesignatedUnion(cls))

  private def dataClassName(cls: ClassView, ctx: Context): String =
    if isInterface(cls, ctx) then className(cls).concat("Impl") else className(cls)

  private def serializerOf(cls: ClassView, ctx: Context): String =
    if isInterface(cls, ctx) then s"${className(cls)}.Serializer"
    else s"${className(cls)}.serializer()"

  /** Whether the JSON library can pick the class of a value by its type designator. */
  private def isDesignatedUnion(cls: ClassView): Boolean =
    cls.isTypeDesignatorUnion && cls.typeDesignatorMembers.nonEmpty &&
      cls.typeDesignatorMembers.forall(_.typeDesignatorValues.nonEmpty) &&
      cls.typeDesignatorView.exists(isString)

  private def isString(attribute: AttributeView): Boolean = attribute match {
    case tav: TypeAttributeView =>
      !tav.slotView.slot.multivalued && !tav.typeView.isUnion && typeOf(tav.typeView, false) ==
        "String" && !isTemporal(tav.typeView)
    case _ => false
  }

  private def isTemporal(tv: TypeView): Boolean = tv.runtimeType match {
    case DateType | DateTimeType | TimeType => true
    case _ => false
  }

  /** A slot's property name: its JSON key if all classes give it the same one, otherwise its name
    * in the schema, so that an override keeps the parent's name after an `alias`.
    */
  private def propertyName(slot: SlotName, ctx: Context): TargetName =
    ctx.keysBySlot(slot).toSeq match {
      case Seq(key) => KotlinRenamer.property(key)
      case _ => KotlinRenamer.member(Case.base(slot))
    }

  private def properties(cls: ClassView, ctx: Context): Seq[Property] =
    ctx.properties.getOrElseUpdate(cls.name, makeProperties(cls, ctx))

  private def makeProperties(cls: ClassView, ctx: Context): Seq[Property] = {
    val inherited = parentsOf(cls, ctx).flatMap(properties(_, ctx)).groupBy(_.slot)
    val all = cls.sortedNarrowedAttributeViews.map { a =>
      val own = property(a, cls, None, ctx)
      val fromParents = inherited.getOrElse(own.slot, Seq.empty[Property])
      // A type that can't override the inherited property's takes that one
      fromParents.find(p => !fits(own, p, ctx)).fold(own) { p =>
        property(a, cls, Some(p), ctx)
      }.copy(overrides = fromParents.nonEmpty)
    }
    val seen = mutable.HashMap.empty[String, String]
    all.foreach { p =>
      seen.put(p.name, p.slot).foreachFast { other =>
        throw new IllegalArgumentException(
          s"Slots '$other' and '${p.slot}' of class '${cls.name}' both map to the Kotlin name " +
            s"'${p.name}'. Rename or alias one of them to generate Kotlin.",
        )
      }
    }
    all
  }

  /** With [[inherited]], the property takes its type. */
  private def property(
      attribute: AttributeView,
      owner: ClassView,
      inherited: Option[Property],
      ctx: Context,
  ): Property = {
    val slot = attribute.slotView
    val key = slotName(slot)
    val doc = DocLines(slot.slot)(using metadataLanguage(using ctx.options)) ++
      DocLines.reference(attribute, className)
    val (tpe, dict) = inherited.fold(propertyType(attribute, ctx))(p => (p.tpe, p.dict))
    val required = inherited.fold(slot.slot.required)(!_.nullable)
    val designator =
      if !owner.isConcrete then None
      else
        owner.typeDesignatorView.filter(isString)
          .filter(_.slotView.name == slot.name)
          .flatMap(_ => owner.typeDesignatorValues.lastOption)
          .map(value => (value, owner.typeDesignatorValues))
    Property(
      attribute.slotView.name,
      key,
      propertyName(attribute.slotView.name, ctx),
      tpe,
      !required,
      dict,
      designator,
      if ctx.options.strict then checks(attribute, owner, tpe, ctx) else Nil,
      doc,
      overrides = false,
    )
  }

  private def fits(own: Property, inherited: Property, ctx: Context): Boolean =
    (own.nullable == inherited.nullable || !own.nullable) && subtype(own.tpe, inherited.tpe, ctx)

  private def subtype(child: String, parent: String, ctx: Context): Boolean = {
    def generic(tpe: String, prefix: String) =
      Option.when(tpe.startsWith(prefix) && tpe.endsWith(">"))(
        tpe.substring(prefix.length, tpe.length - 1),
      )
    child == parent || ctx.classByName.get(TargetName(child)).exists(
      _.ancestorsWithSelf.exists(a =>
        ctx.generated(a.name) && isInterface(a, ctx) && className(a) == parent,
      ),
    ) || (generic(child, "List<"), generic(parent, "List<")).match {
      case (Some(c), Some(p)) => subtype(c, p, ctx)
      case _ => false
    } || (generic(child, "Map<String, "), generic(parent, "Map<String, ")).match {
      case (Some(c), Some(p)) => subtype(c, p, ctx)
      case _ => false
    }
  }

  /** The Kotlin type of one value of a type that is not a union. */
  private def typeOf(tv: TypeView, kotlinxDatetime: Boolean): String = tv.runtimeType match {
    case IntegerType => "Long"
    case FloatType | DoubleType => "Double"
    case BooleanType => "Boolean"
    case DecimalType => "Decimal"
    case DateType => if kotlinxDatetime then "LocalDate" else "String"
    case DateTimeType => if kotlinxDatetime then "Instant" else "String"
    case TimeType => "String"
    case LocalizedTextType | AnyType | UnknownType => "JsonElement"
    case StringType | UriOrCurieType | UriType | CurieType | NcNameType => "String"
  }

  private def typeValue(tv: TypeView, ctx: Context): String =
    if tv.isUnion then union(tv.unionAlternatives.map(typeValue(_, ctx)))
    else typeOf(tv, ctx.options.dateType == KotlinDateType.KotlinxDatetime)

  /** `JsonElement`, unless all members have the same type. */
  private def union(members: Seq[String]): String =
    members.distinct match {
      case Seq(one) => one
      case _ => "JsonElement"
    }

  private def single(attribute: AttributeView, ctx: Context): String = attribute match {
    case _: AnyView => "JsonElement"
    case ClassInlineAttributeView(_, _, classView, _) =>
      if classView.isAny then "JsonElement" else className(classView)
    case ClassReferenceAttributeView(_, _, _, identifierView) =>
      typeValue(identifierView.typeView, ctx)
    case tav: TypeAttributeView => typeValue(tav.typeView, ctx)
    case EnumAttributeView(_, _, ev) => if definesEnum(ev) then enumName(ev) else "String"
  }

  /** The property's type, and its dict serializer if it is a dict. */
  private def propertyType(attribute: AttributeView, ctx: Context): (String, Option[String]) = {
    val alternatives = attribute.rangeAlternatives
    val value =
      if alternatives.nonEmpty then union(alternatives.map(single(_, ctx)))
      else
        attribute match {
          case ClassInlineAttributeView(_, _, cls, InlineType.dict(form)) if !cls.isAny =>
            return (s"Map<String, ${className(cls)}>", Some(dictSerializer(cls, form, ctx)))
          case _ => single(attribute, ctx)
        }
    (if attribute.slotView.slot.multivalued then s"List<$value>" else value, None)
  }

  /** The name of the serializer object for a dict of `cls`. */
  private def dictSerializer(cls: ClassView, form: DictForm, ctx: Context): String = {
    val keyAttribute = cls.attributeViews(form.key)
    val quoted = keyAttribute match {
      case tav: TypeAttributeView =>
        typeValue(tav.typeView, ctx) match {
          case "Long" | "Double" | "Boolean" | "Decimal" => false
          case _ => true
        }
      case _ => true
    }
    val value = form match {
      case CollectionForm.SimpleDict(_, value) if !isInterface(cls, ctx) =>
        cls.attributeViews.get(value).filterNot(_.isInstanceOf[ClassInlineAttributeView])
          .map(a => slotName(a.slotView))
      case _ => None
    }
    val spec = DictSpec(cls, slotName(keyAttribute.slotView), quoted, value)
    ctx.dicts.getOrElseUpdate(
      spec, {
        val name = s"${className(cls)}Dict"
        val taken = ctx.dicts.values.toSet ++ ctx.names
        (Iterator.single(name) ++ Iterator.from(2).map(name + _)).find(!taken(_)).get
      },
    )
  }

  /** The `--strict` checks of a property, as Kotlin statements on `value`. */
  private def checks(
      attribute: AttributeView,
      owner: ClassView,
      tpe: String,
      ctx: Context,
  ): Seq[String] = {
    val slot = attribute.slotView.slot
    val counts =
      if !slot.multivalued then Nil
      else
        val min = slot.minimumCardinality.orElseFast(slot.exactCardinality)
          .orElseFast(Option.when(slot.required)(1))
        val max = slot.maximumCardinality.orElseFast(slot.exactCardinality)
        min.toSeq.filter(_ > 0).map(n =>
          s"""require(value.size >= $n) { "at least $n values" }""",
        ) ++
          max.toSeq.map(n => s"""require(value.size <= $n) { "at most $n values" }""")
    val values = Option.when(attribute.rangeAlternatives.isEmpty)(attribute).collect {
      case tav: TypeAttributeView if !tav.typeView.isUnion => tav
      case ClassReferenceAttributeView(_, _, _, id) if !id.typeView.isUnion => id
    }
    val each = values.toSeq.flatMap { tav =>
      def bounds(compare: String => String => String) =
        Literals.decimal(tav.minimumValue).map(b =>
          s"""require(${compare(b)(">=")}) { "at least $b" }""",
        ).toSeq ++
          Literals.decimal(tav.maximumValue).map(b =>
            s"""require(${compare(b)("<=")}) { "at most $b" }""",
          )
      tav.typeView.runtimeType match {
        case StringType | UriOrCurieType | UriType | CurieType | NcNameType =>
          text(tav, "value", ctx)
        case LocalizedTextType =>
          val inner = text(tav, "text", ctx)
          Seq(
            "val texts = linkmlTexts(value)",
            "require(texts != null) { \"expected a string or an object of strings by language\" }",
          ) ++ Option.when(inner.nonEmpty)(s"texts.forEach { text ->\n${indented(inner)}\n}")
        case DateType | DateTimeType | TimeType if typeValue(tav.typeView, ctx) == "String" =>
          val (regex, what) = temporal(tav.typeView)
          Seq(s"""require($regex.matches(value)) { "expected $what" }""")
        case IntegerType =>
          bounds(b =>
            op => if b.contains('.') then s"value.toDouble() $op $b" else s"value $op ${b}L",
          )
        case FloatType | DoubleType =>
          bounds(b => op => s"value $op ${if b.contains('.') then b else b + ".0"}")
        case DecimalType =>
          bounds(b => op => s"value.toDouble() $op ${if b.contains('.') then b else b + ".0"}")
        case _ => Nil
      }
    }
    // A value must fit the slot's ranges in the class and in each ancestor
    val members =
      if values.nonEmpty || !tpe.stripPrefix("List<").startsWith("JsonElement") then Nil
      else
        owner.ancestorsWithSelf.flatMap(_.attributeViews.get(attribute.slotView.name)).flatMap {
          a =>
            val alternatives = a.rangeAlternatives
            memberTests(if alternatives.nonEmpty then alternatives else Seq(a), ctx)
        }.toSeq.distinct.map { tests =>
          s"""require(${tests.mkString(" ||\n    ")}) { "not a value of any of its types" }"""
        }
    val elementChecks = each ++ members match {
      case Seq() => Nil
      case each if tpe.startsWith("List<") => Seq(s"value.forEach { value ->\n${indented(each)}\n}")
      case each => each
    }
    counts ++ elementChecks
  }

  /** Tests of whether a JSON `value` fits one of the ranges, or None if anything fits, as for
    * `Any`. A value fits a class if the class's serializer loads it.
    */
  private def memberTests(ranges: Seq[AttributeView], ctx: Context): Option[Seq[String]] = {
    def ofType(tv: TypeView): Option[Seq[String]] =
      if tv.isUnion then all(tv.unionAlternatives.map(ofType))
      else
        tv.runtimeType match {
          case StringType | UriOrCurieType | UriType | CurieType | NcNameType =>
            Some(Seq("linkmlIsString(value)"))
          case IntegerType => Some(Seq("linkmlIsInteger(value)"))
          case FloatType | DoubleType | DecimalType => Some(Seq("linkmlIsNumber(value)"))
          case BooleanType => Some(Seq("linkmlIsBoolean(value)"))
          case DateType | DateTimeType | TimeType =>
            Some(
              Seq(
                s"linkmlIsString(value) && ${temporal(tv)._1}.matches(value.jsonPrimitive.content)",
              ),
            )
          case LocalizedTextType => Some(Seq("linkmlTexts(value) != null"))
          case AnyType | UnknownType => None
        }
    def all(members: Seq[Option[Seq[String]]]): Option[Seq[String]] =
      if members.exists(_.isEmpty) then None else Some(members.flatten.flatten.distinct)
    all(ranges.map {
      case tav: TypeAttributeView => ofType(tav.typeView)
      case ClassReferenceAttributeView(_, _, _, id) => ofType(id.typeView)
      case EnumAttributeView(_, _, ev) if definesEnum(ev) =>
        val values =
          ev._enum.permissibleValues.values.map(pv => kotlinString(permissibleValueName(ev, pv)))
        Some(Seq(s"linkmlIsOneOf(value, ${values.mkString(", ")})"))
      case _: EnumAttributeView => Some(Seq("linkmlIsString(value)"))
      case ClassInlineAttributeView(_, _, cls, _) if !cls.isAny =>
        Some(Seq(s"linkmlLoads(value, ${serializerOf(cls, ctx)})"))
      case _ => None
    })
  }

  /** The regex helper of a date or time type, and its name for messages. */
  private def temporal(tv: TypeView): (String, String) = tv.runtimeType match {
    case DateType => ("linkmlDate", "a date")
    case DateTimeType => ("linkmlDateTime", "a date and time with an offset")
    case _ => ("linkmlTime", "a time with an offset")
  }

  private def text(tav: TypeAttributeView, name: String, ctx: Context): Seq[String] =
    tav.minimumLength.map(n =>
      s"""require(linkmlLength($name) >= $n) { "at least $n characters" }""",
    ).toSeq ++
      tav.maximumLength.map(n =>
        s"""require(linkmlLength($name) <= $n) { "at most $n characters" }""",
      ) ++
      tav.pattern.map { p =>
        val regex = ctx.patterns.getOrElseUpdate(p.java, s"pattern${ctx.patterns.size}")
        s"""require($regex.containsMatchIn($name)) { ${kotlinString("must match " + p.linkml)} }"""
      }

  private def writeInterface(cls: ClassView, out: Code, ctx: Context): Unit = {
    val name = className(cls)
    val parents = parentsOf(cls, ctx).map(className)
    out.kdoc(DocLines(cls.cls)(using metadataLanguage(using ctx.options)), 0)
    out.line(0, s"@Serializable(with = $name.Serializer::class)")
    out.line(0, s"sealed interface $name${supertypes(parents)} {")
    val props = properties(cls, ctx)
    val inherited = parentsOf(cls, ctx).flatMap(properties(_, ctx)).groupBy(_.slot)
    // Declared again where it changes, or where more than one parent declares it
    val declared = props.filter { p =>
      val same = inherited.getOrElse(p.slot, Seq.empty[Property])
      same.isEmpty || same.sizeIs > 1 || same.exists(s => s.kotlinType != p.kotlinType)
    }
    declared.foreach { p =>
      out.kdoc(p.doc, 1)
      out.line(1, s"${if p.overrides then "override " else ""}val ${p.name}: ${p.kotlinType}")
    }
    if declared.nonEmpty then out.blank()
    val designator = Option.when(isDesignatedUnion(cls)) {
      slotName(cls.derivedAttributes(cls.typeDesignatorView.get.slotView.name))
    }
    out.kdoc(
      Seq(
        designator.fold(s"Loads a value as `${dataClassName(cls, ctx)}`.")(d =>
          s"Picks the class of a value by its `$d`.",
        ),
      ),
      1,
    )
    out.line(1, s"object Serializer : JsonContentPolymorphicSerializer<$name>($name::class) {")
    out.line(2, "override fun selectDeserializer(")
    out.line(3, "element: JsonElement,")
    out.line(2, s"): DeserializationStrategy<$name> =")
    designator match {
      case None => out.line(3, s"${dataClassName(cls, ctx)}.serializer()")
      case Some(key) =>
        out.line(3, s"when (linkmlDesignator(element, ${kotlinString(key)})) {")
        cls.typeDesignatorMembers.foreach { m =>
          val values = m.typeDesignatorValues.map(kotlinString).mkString(", ")
          out.line(4, s"$values -> ${dataClassName(m, ctx)}.serializer()")
        }
        val message = kotlinString(s"not a value of $name's `$key`: ")
        out.line(4, s"else -> throw SerializationException($message + element)")
        out.line(3, "}")
    }
    out.line(1, "}")
    out.line(0, "}")
    out.blank()
  }

  private def supertypes(names: Seq[String]): String =
    if names.isEmpty then "" else names.mkString(" : ", ", ", "")

  private def writeDataClass(cls: ClassView, out: Code, ctx: Context): Unit = {
    val name = dataClassName(cls, ctx)
    val parents = (if isInterface(cls, ctx) then Seq(cls) else parentsOf(cls, ctx)).map(className)
    val props = properties(cls, ctx).map { p =>
      if isInterface(cls, ctx) then p.copy(overrides = true) else p
    }
    out.kdoc(DocLines(cls.cls)(using metadataLanguage(using ctx.options)), 0)
    out.line(0, "@Serializable")
    if props.isEmpty then {
      out.line(0, s"class $name${supertypes(parents)} {")
      out.line(1, s"override fun equals(other: Any?): Boolean = other is $name")
      out.blank()
      out.line(1, s"override fun hashCode(): Int = ${kotlinString(name)}.hashCode()")
      out.blank()
      out.line(1, s"override fun toString(): String = ${kotlinString(name + "()")}")
      out.line(0, "}")
      out.blank()
      return
    }
    out.line(0, s"data class $name(")
    props.foreach { p =>
      out.kdoc(p.doc, 1)
      if p.key != p.name then out.line(1, s"@SerialName(${kotlinString(p.key)})")
      p.dict.foreachFast(d => out.line(1, s"@Serializable(with = $d::class)"))
      val default = p.designator match {
        case Some((value, _)) =>
          out.line(1, "@EncodeDefault")
          s" = ${kotlinString(value)}"
        case None => if p.nullable then " = null" else ""
      }
      val modifier = if p.overrides then "override " else ""
      out.line(1, s"${modifier}val ${p.name}: ${p.kotlinType}$default,")
    }
    val checks = props.flatMap { p =>
      val designator = p.designator.toSeq.map { (_, values) =>
        val test = values.map(v => s"${p.name} == ${kotlinString(v)}").mkString(" || ")
        val message = kotlinString(s"${p.key} must be ${values.mkString(" or ")}")
        s"require($test) { $message }"
      }
      val strict =
        if p.checks.isEmpty then Nil
        else {
          val prefix = kotlinString(p.key + ": ").drop(1).dropRight(1)
          val body = p.checks.map(_.replace("{ \"", "{ \"" + prefix))
          val receiver = if p.nullable then s"${p.name}?.let" else s"${p.name}.let"
          Seq(s"$receiver { value ->\n${indented(body)}\n}")
        }
      designator ++ strict
    }
    if checks.isEmpty then out.line(0, s")${supertypes(parents)}")
    else {
      out.line(0, s")${supertypes(parents)} {")
      out.line(1, "init {")
      checks.foreach(out.line(2, _))
      out.line(1, "}")
      out.line(0, "}")
    }
    out.blank()
  }

  private def writeEnum(ev: EnumView, out: Code)(using options: KotlinGeneratorOptions): Unit = {
    val name = enumName(ev)
    out.kdoc(DocLines(ev._enum), 0)
    out.line(0, "@Serializable")
    out.line(0, s"enum class $name(val value: String) {")
    // Values that map to the same name, such as `g` and `[g]`, get underscores until they differ
    val seen = mutable.HashSet.empty[String]
    ev._enum.permissibleValues.values.foreach { pv =>
      val value = permissibleValueName(ev, pv)
      var constant = KotlinRenamer.constant(value)
      while !seen.add(constant) do constant = TargetName(constant + "_")
      out.kdoc(DocLines(pv), 1)
      out.line(1, s"@SerialName(${kotlinString(value)})")
      out.line(1, s"$constant(${kotlinString(value)}),")
    }
    out.line(1, ";")
    out.blank()
    out.line(1, "override fun toString(): String = value")
    out.line(0, "}")
    out.blank()
  }

  private def writeDocument(root: ClassView, name: String, out: Code, ctx: Context): Unit = {
    val inline = root.treeRootInlineType(None)
    out.kdoc(Seq(TreeRootDocument.description(root, inline)), 0)
    val item = className(root)
    inline match {
      case InlineType.dict(form) =>
        val dict = dictSerializer(root, form, ctx)
        out.line(0, s"object $name : KSerializer<Map<String, $item>> by $dict")
      case _ =>
        val serializer = serializerOf(root, ctx)
        out.line(0, s"object $name : KSerializer<List<$item>> by ListSerializer($serializer)")
    }
    out.blank()
  }

  private def writeDict(spec: DictSpec, name: String, out: Code, ctx: Context): Unit = {
    val args = Seq(
      serializerOf(spec.item, ctx),
      kotlinString(spec.key),
      spec.quotedKey.toString,
      spec.value.fold("null")(kotlinString),
    )
    out.line(
      0,
      s"private object $name : LinkMLDict<${className(spec.item)}>(${args.mkString(", ")})",
    )
    out.blank()
  }
}

object KotlinGenerator {

  /** Whether the file defines an enum for [[ev]]. An enum without permissible values is a `String`
    * instead.
    */
  def definesEnum(ev: EnumView): Boolean = ev._enum.permissibleValues.nonEmpty

  private final case class Definitions(
      classes: Seq[ClassView],
      enums: Seq[EnumView],
      document: Option[(ClassView, String)],
  )

  /** A dict of objects of a class, by the JSON key of their key slot.
    *
    * @param quotedKey
    *   whether the key is a string in the objects, rather than a number or boolean
    * @param value
    *   the JSON key of the value slot, if an entry can be written as just its value
    */
  private final case class DictSpec(
      item: ClassView,
      key: String,
      quotedKey: Boolean,
      value: Option[String],
  )

  /** A property of a generated class or interface.
    *
    * @param slot
    *   the slot's name in the schema, which doesn't change with an `alias`
    * @param dict
    *   the serializer of the dict, if it is one
    * @param designator
    *   the default value of the type designator, and every value that marks the class
    * @param checks
    *   the checks of `--strict`, on `value`
    */
  private final case class Property(
      slot: SlotName,
      key: DataName,
      name: TargetName,
      tpe: String,
      nullable: Boolean,
      dict: Option[String],
      designator: Option[(String, Seq[String])],
      checks: Seq[String],
      doc: Seq[String],
      overrides: Boolean,
  ) {
    def kotlinType: String = if nullable then tpe + "?" else tpe
  }

  /** Mutable state of one generator run. */
  private final case class Context(defs: Definitions)(using val options: KotlinGeneratorOptions) {
    val generated: Set[ClassName] = defs.classes.map(_.name).toSet
    val classByName: Map[TargetName, ClassView] =
      defs.classes.map(c => KotlinRenamer.className(c) -> c).toMap
    val properties: mutable.HashMap[ClassName, Seq[Property]] = mutable.HashMap.empty
    val interfaces: mutable.HashMap[ClassName, Boolean] = mutable.HashMap.empty

    /** The JSON keys that the classes give each slot, by slot name. */
    lazy val keysBySlot: Map[SlotName, Set[DataName]] =
      defs.classes.flatMap(_.attributeViews.values).groupMap(_.slotView.name)(a =>
        JsonRenamer.slotName(a.slotView),
      ).view.mapValues(_.toSet).toMap
    val dicts: mutable.LinkedHashMap[DictSpec, String] = mutable.LinkedHashMap.empty

    /** The names of the classes, enums and document type of the file. */
    val names: mutable.HashSet[String] = mutable.HashSet.empty
    val patterns: mutable.LinkedHashMap[String, String] = mutable.LinkedHashMap.empty
  }

  /** A helper of the generated code, written at the end of the file if used. */
  private final case class Helper(name: String, code: String, strictOnly: Boolean = false)

  private object Helpers {

    /** The helpers that [[body]] uses, the strict serializers with [[strict]], and the helpers that
      * those use.
      */
    def used(bodyWords: collection.Set[String], strict: Boolean): Seq[Helper] = {
      var used = all.filter(h => if h.strictOnly then strict else bodyWords(h.name))
      var more = true
      while more do {
        val text = words(used.map(_.code).mkString)
        val next = all.filter(h => used.contains(h) || !h.strictOnly && text(h.name))
        more = next.sizeIs > used.size
        used = next
      }
      used
    }

    def names: Set[String] = all.map(_.name).toSet

    private val all: Seq[Helper] = Seq(
      Helper(
        "Decimal",
        """|/** A decimal number as its JSON text, so that no digits are lost. */
           |@Serializable(with = Decimal.Serializer::class)
           |data class Decimal(val text: String) {
           |    fun toDouble(): Double = text.toDouble()
           |
           |    override fun toString(): String = text
           |
           |    /** Reads and writes a JSON number. */
           |    object Serializer : KSerializer<Decimal> {
           |        override val descriptor: SerialDescriptor =
           |            PrimitiveSerialDescriptor("LinkMLDecimal", PrimitiveKind.STRING)
           |
           |        override fun deserialize(decoder: Decoder): Decimal {
           |            val value = linkmlPrimitive(decoder)
           |            if (value.isString || value.content.toDoubleOrNull() == null) {
           |                throw SerializationException("expected a number, but got $value")
           |            }
           |            return Decimal(value.content)
           |        }
           |
           |        override fun serialize(encoder: Encoder, value: Decimal) =
           |            (encoder as JsonEncoder).encodeJsonElement(JsonUnquotedLiteral(value.text))
           |    }
           |}
           |""".stripMargin,
      ),
      Helper(
        "LinkMLDict",
        """|/**
           | * A dict of objects by their key slot. Loading fills in the key slot from the dict key,
           | * and dumping removes it. A null entry is an object with just the key. With [value], an
           | * entry can be just the value of that slot.
           | */
           |open class LinkMLDict<T>(
           |    private val item: KSerializer<T>,
           |    private val key: String,
           |    private val quotedKey: Boolean,
           |    private val value: String?,
           |) : KSerializer<Map<String, T>> {
           |    override val descriptor: SerialDescriptor =
           |        MapSerializer(serializer<String>(), item).descriptor
           |
           |    override fun deserialize(decoder: Decoder): Map<String, T> {
           |        val json = decoder as JsonDecoder
           |        val entries = json.decodeJsonElement() as? JsonObject
           |            ?: throw SerializationException("expected an object of objects by key")
           |        return entries.mapValues { (k, v) ->
           |            json.json.decodeFromJsonElement(item, withKey(k, v))
           |        }
           |    }
           |
           |    private fun withKey(k: String, v: JsonElement): JsonObject {
           |        val fields = when {
           |            v is JsonObject -> v
           |            v is JsonNull -> JsonObject(emptyMap())
           |            value != null -> JsonObject(mapOf(value to v))
           |            else -> throw SerializationException("expected an object for \"$k\"")
           |        }
           |        val own = fields[key]
           |        if (own != null && (own !is JsonPrimitive || own.content != k)) {
           |            throw SerializationException("the entry \"$k\" has $key $own")
           |        }
           |        val keyValue = if (quotedKey) JsonPrimitive(k) else JsonUnquotedLiteral(k)
           |        return JsonObject(fields + (key to keyValue))
           |    }
           |
           |    override fun serialize(encoder: Encoder, value: Map<String, T>) {
           |        val json = encoder as JsonEncoder
           |        val entries = value.mapValues { (_, v) ->
           |            val fields = json.json.encodeToJsonElement(item, v) as JsonObject
           |            val rest = fields - key
           |            val bare = this.value?.let { rest[it] }
           |            if (bare != null && rest.size == 1 && bare !is JsonObject) bare
           |            else JsonObject(rest)
           |        }
           |        json.encodeJsonElement(JsonObject(entries))
           |    }
           |}
           |""".stripMargin,
      ),
      Helper(
        "linkmlDesignator",
        """|/** The value of the type designator of an object, if it has one. */
           |private fun linkmlDesignator(element: JsonElement, key: String): String? =
           |    ((element as? JsonObject)?.get(key) as? JsonPrimitive)?.content
           |""".stripMargin,
      ),
      Helper(
        "linkmlLength",
        """|/** The length of a string in code points, as JSON Schema counts it. */
           |private fun linkmlLength(text: String): Int = text.length - text.count { it.isLowSurrogate() }
           |""".stripMargin,
      ),
      Helper(
        "linkmlTexts",
        """|/**
           | * The texts of a `langstring`: a string, or an object of strings by language. Null if
           | * the value is neither.
           | */
           |private fun linkmlTexts(value: JsonElement): List<String>? = when {
           |    value is JsonPrimitive && value.isString -> listOf(value.content)
           |    value is JsonObject && value.isNotEmpty() &&
           |        value.values.all { it is JsonPrimitive && it.isString } ->
           |        value.values.map { (it as JsonPrimitive).content }
           |    else -> null
           |}
           |""".stripMargin,
      ),
      Helper(
        "linkmlIsString",
        """|private fun linkmlIsString(value: JsonElement): Boolean =
           |    value is JsonPrimitive && value.isString
           |""".stripMargin,
      ),
      Helper(
        "linkmlIsInteger",
        """|private fun linkmlIsInteger(value: JsonElement): Boolean =
           |    value is JsonPrimitive && !value.isString && value.content.toLongOrNull() != null
           |""".stripMargin,
      ),
      Helper(
        "linkmlIsNumber",
        """|private fun linkmlIsNumber(value: JsonElement): Boolean =
           |    value is JsonPrimitive && !value.isString && value.content.toDoubleOrNull() != null
           |""".stripMargin,
      ),
      Helper(
        "linkmlIsBoolean",
        """|private fun linkmlIsBoolean(value: JsonElement): Boolean =
           |    value is JsonPrimitive && !value.isString && value.booleanOrNull != null
           |""".stripMargin,
      ),
      Helper(
        "linkmlLoads",
        """|/** Whether a serializer loads a JSON value. */
           |private fun <T> linkmlLoads(value: JsonElement, serializer: KSerializer<T>): Boolean =
           |    runCatching { Json.decodeFromJsonElement(serializer, value) }.isSuccess
           |""".stripMargin,
      ),
      Helper(
        "linkmlIsOneOf",
        """|private fun linkmlIsOneOf(value: JsonElement, vararg values: String): Boolean =
           |    linkmlIsString(value) && value.jsonPrimitive.content in values
           |""".stripMargin,
      ),
      Helper(
        "linkmlDate",
        """|/** A date, as in RFC 3339. */
           |private val linkmlDate = Regex("\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])")
           |""".stripMargin,
      ),
      Helper(
        "linkmlTime",
        """|/** A time with an offset, as in RFC 3339. */
           |private val linkmlTime =
           |    Regex("([01]\\d|2[0-3]):[0-5]\\d:([0-5]\\d|60)(\\.\\d+)?([Zz]|[+-]([01]\\d|2[0-3]):[0-5]\\d)")
           |""".stripMargin,
      ),
      Helper(
        "linkmlDateTime",
        """|/** A date and time with an offset, as in RFC 3339. */
           |private val linkmlDateTime = Regex(linkmlDate.pattern + "[Tt]" + linkmlTime.pattern)
           |""".stripMargin,
      ),
      Helper(
        "LinkMLString",
        """|/** Reads only a JSON string. */
           |private object LinkMLString : KSerializer<String> {
           |    override val descriptor: SerialDescriptor =
           |        PrimitiveSerialDescriptor("LinkMLString", PrimitiveKind.STRING)
           |
           |    override fun deserialize(decoder: Decoder): String {
           |        val value = linkmlPrimitive(decoder)
           |        if (!value.isString) throw SerializationException("expected a string, but got $value")
           |        return value.content
           |    }
           |
           |    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
           |}
           |
           |/** Reads only a JSON number without a fraction. */
           |private object LinkMLLong : KSerializer<Long> {
           |    override val descriptor: SerialDescriptor =
           |        PrimitiveSerialDescriptor("LinkMLLong", PrimitiveKind.LONG)
           |
           |    override fun deserialize(decoder: Decoder): Long {
           |        val value = linkmlPrimitive(decoder)
           |        return (if (value.isString) null else value.content.toLongOrNull())
           |            ?: throw SerializationException("expected an integer, but got $value")
           |    }
           |
           |    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)
           |}
           |
           |/** Reads only a JSON number. */
           |private object LinkMLDouble : KSerializer<Double> {
           |    override val descriptor: SerialDescriptor =
           |        PrimitiveSerialDescriptor("LinkMLDouble", PrimitiveKind.DOUBLE)
           |
           |    override fun deserialize(decoder: Decoder): Double {
           |        val value = linkmlPrimitive(decoder)
           |        return (if (value.isString) null else value.content.toDoubleOrNull())
           |            ?: throw SerializationException("expected a number, but got $value")
           |    }
           |
           |    override fun serialize(encoder: Encoder, value: Double) = encoder.encodeDouble(value)
           |}
           |
           |/** Reads only a JSON boolean. */
           |private object LinkMLBoolean : KSerializer<Boolean> {
           |    override val descriptor: SerialDescriptor =
           |        PrimitiveSerialDescriptor("LinkMLBoolean", PrimitiveKind.BOOLEAN)
           |
           |    override fun deserialize(decoder: Decoder): Boolean {
           |        val value = linkmlPrimitive(decoder)
           |        return (if (value.isString) null else value.booleanOrNull)
           |            ?: throw SerializationException("expected a boolean, but got $value")
           |    }
           |
           |    override fun serialize(encoder: Encoder, value: Boolean) = encoder.encodeBoolean(value)
           |}
           |""".stripMargin,
        strictOnly = true,
      ),
      Helper(
        "linkmlPrimitive",
        """|/** The next JSON value, which must not be an object or array. */
           |private fun linkmlPrimitive(decoder: Decoder): JsonPrimitive =
           |    (decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive
           |        ?: throw SerializationException("expected a single value, not an object or array")
           |""".stripMargin,
      ),
    )
  }

  /** The serializers that `--strict` uses for every value of these types in the file. */
  private val strictSerializers = Seq("LinkMLString", "LinkMLLong", "LinkMLDouble", "LinkMLBoolean")

  /** A whole file, with the imports that [[body]] needs. */
  private def file(pkg: String, body: String, used: collection.Set[String], strict: Boolean)(using
      SchemaView,
  ): String = {
    val sb = java.lang.StringBuilder(GeneratedHeader("//"))
    val optIn = used("EncodeDefault") || used("JsonUnquotedLiteral")
    if optIn then
      sb.append("@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)\n")
    if strict then
      sb.append(strictSerializers.map(_ + "::class").mkString("@file:UseSerializers(", ", ", ")\n"))
    if optIn || strict then sb.append('\n')
    sb.append("package ").append(pkg).append("\n\n")
    val names = imports.filter { (name, _) =>
      if extensions(name) then used("." + name)
      else used(name) || strict && name == "UseSerializers"
    }.values.toSeq.sorted
    names.foreach(i => sb.append("import ").append(i).append('\n'))
    if names.nonEmpty then sb.append('\n')
    sb.append(body).toString
  }

  /** The words of `code` that are imports or helpers, in one pass. A word after a `.` is kept with
    * the `.`, as only extensions follow one.
    */
  private def words(code: String): collection.Set[String] = {
    def part(c: Char) = c.isLetterOrDigit || c == '_'
    val found = mutable.HashSet.empty[String]
    var i = 0
    while i < code.length do {
      if part(code.charAt(i)) then {
        val start = i
        while i < code.length && part(code.charAt(i)) do i += 1
        // Only words that can be wanted ones are copied out
        if i - start <= longestWanted && wantedInitials.indexOf(code.charAt(start)) >= 0 then {
          val word = code.substring(start, i)
          if start > 0 && code.charAt(start - 1) == '.' then {
            if extensions(word) then found += "." + word
          } else if wanted(word) then found += word
        }
      } else i += 1
    }
    found
  }

  /** The words that [[words]] looks for. */
  private lazy val wanted: Set[String] = imports.keySet ++ Helpers.names
  private lazy val longestWanted = wanted.map(_.length).max
  private lazy val wantedInitials = wanted.map(_.head).mkString

  /** The extensions in [[imports]], which follow a `.`. */
  private val extensions = Set("booleanOrNull", "jsonPrimitive")

  /** The declarations that generated code may use, by simple name. */
  private val imports: Map[String, String] = Seq(
    "kotlinx.datetime.LocalDate",
    "kotlin.time.Instant",
    "kotlinx.serialization.DeserializationStrategy",
    "kotlinx.serialization.EncodeDefault",
    "kotlinx.serialization.KSerializer",
    "kotlinx.serialization.SerialName",
    "kotlinx.serialization.Serializable",
    "kotlinx.serialization.SerializationException",
    "kotlinx.serialization.UseSerializers",
    "kotlinx.serialization.builtins.ListSerializer",
    "kotlinx.serialization.builtins.MapSerializer",
    "kotlinx.serialization.serializer",
    "kotlinx.serialization.descriptors.PrimitiveKind",
    "kotlinx.serialization.descriptors.PrimitiveSerialDescriptor",
    "kotlinx.serialization.descriptors.SerialDescriptor",
    "kotlinx.serialization.encoding.Decoder",
    "kotlinx.serialization.encoding.Encoder",
    "kotlinx.serialization.json.JsonContentPolymorphicSerializer",
    "kotlinx.serialization.json.JsonDecoder",
    "kotlinx.serialization.json.Json",
    "kotlinx.serialization.json.JsonElement",
    "kotlinx.serialization.json.JsonEncoder",
    "kotlinx.serialization.json.JsonNull",
    "kotlinx.serialization.json.JsonObject",
    "kotlinx.serialization.json.JsonPrimitive",
    "kotlinx.serialization.json.JsonUnquotedLiteral",
    "kotlinx.serialization.json.booleanOrNull",
    "kotlinx.serialization.json.jsonPrimitive",
  ).map(fqn => fqn.substring(fqn.lastIndexOf('.') + 1) -> fqn).toMap

  private def indent(level: Int): String = "    " * level

  /** Statements, one level deeper. */
  private def indented(statements: Seq[String]): String =
    statements.flatMap(_.split('\n')).map(l => if l.isEmpty then l else "    " + l).mkString("\n")

  /** Builds the body of a Kotlin file, four spaces per level of indentation. */
  final class Code {
    private val sb = java.lang.StringBuilder()

    /** Writes [[text]] at [[level]]. The lines of a multi-line text keep their own indentation. */
    def line(level: Int, text: String): Unit =
      text.split('\n').foreach { l =>
        if l.nonEmpty then sb.append(indent(level)).append(l)
        sb.append('\n')
      }

    def blank(): Unit = sb.append('\n')

    /** Writes a doc comment, unless `lines` is empty. */
    def kdoc(lines: Seq[String], level: Int): Unit =
      if lines.nonEmpty then {
        // Kotlin comments nest, so `/*` would need its own `*/`
        val escaped = lines.map(_.replace("*/", "*&#47;").replace("/*", "/&#42;"))
        if escaped.sizeIs == 1 && escaped.head.length + level * 4 + 7 <= 100 then
          line(level, s"/** ${escaped.head} */")
        else {
          line(level, "/**")
          escaped.foreach(l => line(level, if l.isEmpty then " *" else s" * $l"))
          line(level, " */")
        }
      }

    def result: String = sb.toString
  }

  /** A Kotlin string literal. Everything outside printable ASCII is escaped, and so is `$`, which
    * starts a template.
    */
  def kotlinString(value: String): String =
    Literals.string(value, cp => cp < ' ' || cp > '~').replace("$", "\\$")
}
