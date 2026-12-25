package eu.neverblink.linkml.generator.csharp

import eu.neverblink.linkml.generator.CharDocumentGenerator
import eu.neverblink.linkml.generator.options.{CSharpDateType, CSharpGeneratorOptions}
import eu.neverblink.linkml.generator.util.{
  DataName,
  DocLines,
  GeneratedHeader,
  GeneratedTypes,
  IndentedCode,
  Literals,
  PackageName,
  TargetName,
  TreeRootDocument,
}
import eu.neverblink.linkml.generator.util.GeneratedTypes.{isDesignatedUnion, isString}
import eu.neverblink.linkml.generator.util.Pruning.pruning
import eu.neverblink.linkml.generator.util.metadataLanguage
import eu.neverblink.linkml.rdf.io.CharSink
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Generates C# records for `System.Text.Json` that load and dump the JSON that the JSON Schema
  * generator describes. The file needs no NuGet packages.
  *
  * A mixin becomes an interface. So does a class with subclasses and a type designator. The
  * interface's JSON converter picks the record by the type designator. Every class that can be
  * loaded has a record.
  */
final class CSharpGenerator(using sv: SchemaView)
    extends CharDocumentGenerator[CSharpGeneratorOptions] {
  import CSharpGenerator.*

  private val renamer = CSharpRenamer()
  import renamer.*

  override protected def defaultOptions: CSharpGeneratorOptions = CSharpGeneratorOptions()

  override protected def writeChars(sink: CharSink, options: CSharpGeneratorOptions): Unit =
    sink.append(generate(options))

  def generate(options: CSharpGeneratorOptions = CSharpGeneratorOptions()): String = {
    options.namespace.foreachFast(PackageName.check(_, PackageName.Language.CSharp))
    val ctx = Context(GeneratedTypes(options.pruning, documentTypeName))(using options)
    checkNames(ctx)
    val out = Code()
    ctx.defs.classes.foreach { cls =>
      if ctx.defs.isInterface(cls) then writeInterface(cls, out, ctx)
      if hasRecord(cls, ctx) then writeRecord(cls, out, ctx)
    }
    ctx.defs.enums.foreach(writeEnum(_, out, ctx))
    ctx.defs.document.foreachFast((root, name) => writeDocument(root, name, out, ctx))
    ctx.converters.foreach { c =>
      out.line(0, c)
      out.blank()
    }
    if ctx.patterns.nonEmpty then {
      out.line(0, "internal static class LinkMLPatterns")
      out.line(0, "{")
      ctx.patterns.foreach { (pattern, name) =>
        out.line(
          1,
          s"internal static readonly Regex $name = " +
            s"new(${csharpString(pattern)}, RegexOptions.CultureInvariant);",
        )
      }
      out.line(0, "}")
      out.blank()
    }
    CSharpHelpers.usedBy(out.result).foreach { code =>
      out.line(0, code)
      out.blank()
    }
    file(namespace(options), out.result.stripTrailing() + "\n")
  }

  /** The namespace of the generated types: the option, or one from the schema's name. */
  def namespace(options: CSharpGeneratorOptions): String =
    options.namespace.getOrElseFast(namespaceName)

  /** The C# type to load a whole document as, if there is a tree root. */
  def rootType(options: CSharpGeneratorOptions = CSharpGeneratorOptions()): Option[String] = {
    val ctx = Context(GeneratedTypes(options.pruning, documentTypeName))(using options)
    ctx.defs.document.map(_._2: String).orElse(
      options.pruning.treeRootClass.filter(ctx.defs.contains).map(typeOf(_, ctx).name),
    )
  }

  /** Fails if two declarations have the same name. */
  private def checkNames(ctx: Context): Unit = {
    val seen = mutable.HashMap.empty[String, String]
    def claim(name: String, owner: String): Unit = {
      ctx.names += name
      seen.put(name, owner).foreachFast { other =>
        throw new IllegalArgumentException(
          s"$owner and $other both map to the C# name '$name'. Rename one of them to generate C#.",
        )
      }
    }
    ctx.defs.classes.foreach { cls =>
      if ctx.defs.isInterface(cls) then claim(interfaceName(cls), s"class '${cls.name}'")
      if hasRecord(cls, ctx) then claim(className(cls), s"class '${cls.name}'")
    }
    ctx.defs.enums.foreach(ev => claim(enumName(ev), s"enum '${ev.name}'"))
    ctx.defs.document.foreachFast((root, name) =>
      claim(name, s"the document type of tree root '${root.name}'"),
    )
  }

  /** Returns whether the class has a record. Only an abstract designated union has none. */
  private def hasRecord(cls: ClassView, ctx: Context): Boolean =
    !(ctx.defs.isInterface(cls) && !cls.isConcrete && isDesignatedUnion(cls))

  /** The type of a value of the class. */
  private def typeOf(cls: ClassView, ctx: Context): CSharpType =
    if ctx.defs.isInterface(cls) then CSharpType.Class(interfaceName(cls), cls)
    else CSharpType.Class(className(cls), cls)

  private def properties(cls: ClassView, ctx: Context): Seq[Property] =
    ctx.properties.getOrElseUpdate(cls.name, makeProperties(cls, ctx))

  private def makeProperties(cls: ClassView, ctx: Context): Seq[Property] = {
    val all = cls.sortedAttributeViews.map(property(_, cls, ctx))
    val seen = mutable.HashMap.empty[String, String]
    all.foreach { p =>
      seen.put(p.name, p.slot).foreachFast { other =>
        throw new IllegalArgumentException(
          s"Slots '$other' and '${p.slot}' of class '${cls.name}' both map to the C# name " +
            s"'${p.name}'. Rename or alias one of them to generate C#.",
        )
      }
    }
    all
  }

  /** Returns the properties that the interface of a class has, also from its parents. A slot is
    * left out where the type in a subclass doesn't fit the type in the class, as C# would reject
    * the record of the subclass.
    */
  private def exposed(cls: ClassView, ctx: Context): Seq[Property] =
    ctx.exposed.getOrElseUpdate(
      cls.name, {
        val own = properties(cls, ctx).filter { p =>
          descendantsOf(cls, ctx).forall { d =>
            properties(d, ctx).find(_.slot == p.slot).forall(fits(_, p, ctx))
          }
        }
        own ++ inheritedBy(cls, ctx).values.flatten.filterNot(p => own.exists(_.slot == p.slot))
      },
    )

  private def inheritedBy(cls: ClassView, ctx: Context): Map[SlotName, Seq[Property]] =
    ctx.defs.interfacesOf(cls).flatMap(exposed(_, ctx)).groupBy(_.slot)

  private def descendantsOf(cls: ClassView, ctx: Context): Seq[ClassView] =
    ctx.descendants.getOrElseUpdate(
      cls.name,
      ctx.defs.subclassesOf(cls).flatMap(c => c +: descendantsOf(c, ctx)).distinctBy(_.name),
    )

  private def property(
      attribute: AttributeView,
      owner: ClassView,
      ctx: Context,
  ): Property = {
    val slot = attribute.slotView
    val (tpe, converter) = propertyType(attribute, ctx)
    val designator =
      if !owner.isConcrete then None
      else
        owner.typeDesignatorView.filter(isString)
          .filter(_.slotView.name == slot.name)
          .flatMap(_ => owner.typeDesignatorValues.lastOption)
          .map(value => (value, owner.typeDesignatorValues))
    val nullable = !slot.slot.required
    Property(
      slot.name,
      slotDataName(slot),
      slotName(slot),
      tpe,
      nullable,
      converter,
      designator,
      defaultValue(slot, tpe, ctx),
      if ctx.options.strict then
        checks(attribute, owner, tpe, valueOf(slotName(slot), tpe, nullable), ctx)
      else jsonNulls(attribute, tpe, nullable, ctx),
      DocLines(slot.slot)(using metadataLanguage(using ctx.options)) ++
        DocLines.reference(attribute, className),
    )
  }

  /** The `ifabsent` value of a slot as C# code, for a single value of a string, integer or boolean
    * type, or of an enum.
    */
  private def defaultValue(slot: SlotView, tpe: CSharpType, ctx: Context): Option[String] =
    if slot.slot.multivalued || slot.slot.ifabsent.isEmpty then None
    else {
      val range = slot.derivedRange.value
      tpe match {
        case CSharpType.Enum(name) =>
          sv.enums.get(EnumName(range)).flatMap(ev =>
            // In full, as the record can have a property with the name of the enum
            slot.ifAbsent(ev).map(pv =>
              s"global::${namespace(ctx.options)}.$name.${permissibleValueName(ev, pv)}",
            ),
          )
        case _ =>
          sv.types.get(TypeName(range)).flatMap(slot.ifAbsent(_)).collect {
            case s: String if tpe == CSharpType.String => csharpString(s)
            case i: Int if tpe == CSharpType.Long => i.toString
            case b: Boolean if tpe == CSharpType.Bool => b.toString
          }
      }
    }

  /** Returns whether a value of an own property can be given as the value of an inherited one. */
  private def fits(own: Property, inherited: Property, ctx: Context): Boolean =
    (!own.nullable || inherited.nullable) && subtype(own.tpe, inherited.tpe, ctx)

  private def subtype(child: CSharpType, parent: CSharpType, ctx: Context): Boolean =
    child == parent || ((child, parent) match {
      case (CSharpType.Class(_, c), CSharpType.Class(name, p)) =>
        ctx.defs.isInterface(p) && interfaceName(p) == name &&
        ctx.defs.interfacesOf(c).exists(typeOf(_, ctx) match {
          case t => t == parent || subtype(t, parent, ctx)
        })
      case (CSharpType.List(c), CSharpType.List(p)) => subtype(c, p, ctx)
      case (CSharpType.Dict(c), CSharpType.Dict(p)) => subtype(c, p, ctx)
      case _ => false
    })

  /** The C# type of one value of a type that is not a union. */
  private def typeOf(tv: TypeView, dotnetDates: Boolean): CSharpType = tv.runtimeType match {
    case IntegerType => CSharpType.Long
    case FloatType | DoubleType => CSharpType.Double
    case BooleanType => CSharpType.Bool
    case DecimalType => CSharpType.Decimal
    case DateType if dotnetDates => CSharpType.Date
    case DateTimeType if dotnetDates => CSharpType.DateTime
    case DateType | DateTimeType | TimeType => CSharpType.String
    case LocalizedTextType | AnyType | UnknownType => CSharpType.Json
    case StringType | UriOrCurieType | UriType | CurieType | NcNameType => CSharpType.String
  }

  private def typeValue(tv: TypeView, ctx: Context): CSharpType =
    if tv.isUnion then union(tv.unionAlternatives.map(typeValue(_, ctx)))
    else typeOf(tv, ctx.options.dateType == CSharpDateType.Dotnet)

  /** `JsonElement`, unless all members have the same type. */
  private def union(members: Seq[CSharpType]): CSharpType =
    members.distinct match {
      case Seq(one) => one
      case _ => CSharpType.Json
    }

  private def single(attribute: AttributeView, ctx: Context): CSharpType = attribute match {
    case _: AnyView => CSharpType.Json
    case ClassInlineAttributeView(_, _, cls, _) =>
      if cls.isAny then CSharpType.Json else typeOf(cls, ctx)
    case ClassReferenceAttributeView(_, _, _, identifier) => typeValue(identifier.typeView, ctx)
    case tav: TypeAttributeView => typeValue(tav.typeView, ctx)
    case EnumAttributeView(_, _, ev) =>
      if definesEnum(ev) then CSharpType.Enum(enumName(ev)) else CSharpType.String
  }

  /** The property's type, and its JSON converter if it isn't the one of the type. */
  private def propertyType(attribute: AttributeView, ctx: Context): (CSharpType, Option[String]) = {
    val alternatives = attribute.rangeAlternatives
    attribute match {
      case ClassInlineAttributeView(_, _, cls, InlineType.dict(form))
          if alternatives.isEmpty && !cls.isAny =>
        (CSharpType.Dict(typeOf(cls, ctx)), Some(dictConverter(cls, form, ctx)))
      case _ =>
        val value =
          if alternatives.nonEmpty then union(alternatives.map(single(_, ctx)))
          else single(attribute, ctx)
        val multivalued = attribute.slotView.slot.multivalued
        val converter = Option.when(value == CSharpType.DateTime)(
          if multivalued then "LinkMLList<DateTimeOffset, LinkMLDateTime>" else "LinkMLDateTime",
        )
        (if multivalued then CSharpType.List(value) else value, converter)
    }
  }

  /** The name of the converter for a dict of `cls`, which is added to the file. */
  private def dictConverter(cls: ClassView, form: DictForm, ctx: Context): String = {
    val keyAttribute = cls.attributeViews(form.key)
    val keyType = single(keyAttribute, ctx)
    val quoted = keyType match {
      case CSharpType.Long | CSharpType.Double | CSharpType.Bool | CSharpType.Decimal => false
      case _ => true
    }
    val value = form match {
      case CollectionForm.SimpleDict(_, value) if !ctx.defs.isInterface(cls) =>
        cls.attributeViews.get(value).filterNot(_.isInstanceOf[ClassInlineAttributeView])
          .map(a => slotDataName(a.slotView))
      case _ => None
    }
    val args = Seq(
      csharpString(slotDataName(keyAttribute.slotView)),
      quoted.toString,
      value.fold("null")(csharpString),
    ).mkString(", ")
    val base = s"LinkMLDict<${typeOf(cls, ctx).name}, ${keyType.name}>($args)"
    ctx.dicts.getOrElseUpdate(
      base, {
        val name = ctx.claim(dictName(cls, _))
        ctx.converters += s"internal sealed class $name() : $base;"
        name
      },
    )
  }

  /** The `--strict` checks of a property.
    *
    * @param whole
    *   the property's value, which isn't null, as a C# expression
    */
  private def checks(
      attribute: AttributeView,
      owner: ClassView,
      tpe: CSharpType,
      whole: String,
      ctx: Context,
  ): Seq[Check] = {
    val value = if tpe.element == tpe then whole else "item"
    val slot = attribute.slotView.slot
    val counts =
      if !slot.multivalued then Nil
      else
        val min = slot.minimumCardinality.orElseFast(slot.exactCardinality)
          .orElseFast(Option.when(slot.required)(1))
        val max = slot.maximumCardinality.orElseFast(slot.exactCardinality)
        min.toSeq.filter(_ > 0).map(n => Check(s"$whole.Count >= $n", s"at least $n values")) ++
          max.toSeq.map(n => Check(s"$whole.Count <= $n", s"at most $n values"))
    val values = Option.when(attribute.rangeAlternatives.isEmpty)(attribute).collect {
      case tav: TypeAttributeView if !tav.typeView.isUnion => tav
      case ClassReferenceAttributeView(_, _, _, id) if !id.typeView.isUnion => id
    }
    val each = values.toSeq.flatMap { tav =>
      def bounds(number: String, literal: String => Option[String]) =
        Literals.decimal(tav.minimumValue)
          .flatMap(b => literal(b).map(l => Check(s"$number >= $l", s"at least $b"))).toSeq ++
          Literals.decimal(tav.maximumValue)
            .flatMap(b => literal(b).map(l => Check(s"$number <= $l", s"at most $b")))
      tav.typeView.runtimeType match {
        case StringType | UriOrCurieType | UriType | CurieType | NcNameType =>
          text(tav, value, ctx)
        case LocalizedTextType =>
          Check(
            s"LinkMLCheck.IsTexts($value)",
            "expected a string or an object of strings by language",
          ) +: text(tav, "text", ctx).map(c =>
            c.copy(condition = s"LinkMLCheck.Texts($value).All(text => ${c.condition})"),
          )
        case DateType | DateTimeType | TimeType
            if typeValue(tav.typeView, ctx) == CSharpType.String =>
          val (test, what) = temporal(tav.typeView)
          Seq(Check(s"LinkMLCheck.$test($value)", s"expected $what"))
        case IntegerType =>
          bounds(value, b => b.toLongOption.map(l => s"${l}L").orElse(doubleLiteral(b)))
        case FloatType | DoubleType => bounds(value, doubleLiteral)
        case DecimalType => bounds(s"$value.ToDouble()", doubleLiteral)
        case _ => Nil
      }
    }
    // A value must fit the slot's ranges in the class and in each ancestor
    val members =
      if values.nonEmpty || tpe.element != CSharpType.Json then Nil
      else
        owner.ancestorsWithSelf.flatMap(_.attributeViews.get(attribute.slotView.name)).flatMap {
          a =>
            val alternatives = a.rangeAlternatives
            memberTests(if alternatives.nonEmpty then alternatives else Seq(a), value, ctx)
        }.toSeq.distinct.map(tests =>
          Check(tests.mkString(" || "), "not a value of any of its types"),
        )
    val elements = each ++ members
    counts ++ (tpe match {
      case CSharpType.List(_) => elements.map(_.copy(each = true))
      case _ => elements
    })
  }

  /** The check that a value of a union or `langstring` isn't null, which C# doesn't check for a
    * `JsonElement`. The checks of `--strict` include it.
    */
  private def jsonNulls(
      attribute: AttributeView,
      tpe: CSharpType,
      nullable: Boolean,
      ctx: Context,
  ): Seq[Check] = {
    val name = slotName(attribute.slotView)
    val alternatives = attribute.rangeAlternatives
    def ranges = if alternatives.nonEmpty then alternatives else Seq(attribute)
    def check(value: String, message: String, each: Boolean) =
      Check(s"$value.ValueKind != JsonValueKind.Null", message, each)
    tpe match {
      case CSharpType.Json if !nullable && memberTests(ranges, name, ctx).nonEmpty =>
        Seq(check(name, "must not be null", false))
      case CSharpType.List(CSharpType.Json) if memberTests(ranges, name, ctx).nonEmpty =>
        Seq(check("item", "must not contain null", true))
      case _ => Nil
    }
  }

  /** Tests of whether a JSON `value` fits one of the ranges, or None if anything fits, as for
    * `Any`. A value fits a class if it loads as one.
    */
  private def memberTests(
      ranges: Seq[AttributeView],
      value: String,
      ctx: Context,
  ): Option[Seq[String]] = {
    def ofType(tv: TypeView): Option[Seq[String]] =
      if tv.isUnion then all(tv.unionAlternatives.map(ofType))
      else
        tv.runtimeType match {
          case StringType | UriOrCurieType | UriType | CurieType | NcNameType =>
            Some(Seq(s"LinkMLCheck.IsString($value)"))
          case IntegerType => Some(Seq(s"LinkMLCheck.IsInteger($value)"))
          case FloatType | DoubleType | DecimalType =>
            Some(Seq(s"$value.ValueKind == JsonValueKind.Number"))
          case BooleanType =>
            Some(Seq(s"$value.ValueKind is JsonValueKind.True or JsonValueKind.False"))
          case DateType | DateTimeType | TimeType =>
            Some(Seq(s"LinkMLCheck.${temporal(tv)._1}($value)"))
          case LocalizedTextType => Some(Seq(s"LinkMLCheck.IsTexts($value)"))
          case AnyType | UnknownType => None
        }
    def all(members: Seq[Option[Seq[String]]]): Option[Seq[String]] =
      if members.exists(_.isEmpty) then None else Some(members.flatten.flatten.distinct)
    all(ranges.map {
      case tav: TypeAttributeView => ofType(tav.typeView)
      case ClassReferenceAttributeView(_, _, _, id) => ofType(id.typeView)
      case EnumAttributeView(_, _, ev) if definesEnum(ev) =>
        Some(Seq(s"LinkMLCheck.Loads<${enumName(ev)}>($value)"))
      case _: EnumAttributeView => Some(Seq(s"LinkMLCheck.IsString($value)"))
      case ClassInlineAttributeView(_, _, cls, _) if !cls.isAny =>
        Some(Seq(s"LinkMLCheck.Loads<${typeOf(cls, ctx).name}>($value)"))
      case _ => None
    })
  }

  /** The name of the test of a date or time type, and what it is in messages. */
  private def temporal(tv: TypeView): (String, String) = tv.runtimeType match {
    case DateType => ("IsDate", "a date")
    case DateTimeType => ("IsDateTime", "a date and time with an offset")
    case _ => ("IsTime", "a time with an offset")
  }

  private def text(tav: TypeAttributeView, name: String, ctx: Context): Seq[Check] =
    tav.minimumLength.map(n =>
      Check(s"LinkMLCheck.Length($name) >= $n", s"at least $n characters"),
    ).toSeq ++
      tav.maximumLength.map(n =>
        Check(s"LinkMLCheck.Length($name) <= $n", s"at most $n characters"),
      ) ++
      tav.pattern.map { p =>
        val regex = ctx.patterns.getOrElseUpdate(p.dotnet, s"Pattern${ctx.patterns.size}")
        Check(s"LinkMLPatterns.$regex.IsMatch($name)", "must match " + p.linkml)
      }

  private def writeInterface(cls: ClassView, out: Code, ctx: Context): Unit = {
    val name = interfaceName(cls)
    val converter = ctx.claim(converterName(name, _))
    out.doc(DocLines(cls.cls)(using metadataLanguage(using ctx.options)), 0)
    out.line(0, s"[JsonConverter(typeof($converter))]")
    out.line(
      0,
      s"public interface $name${supertypes(ctx.defs.interfacesOf(cls).map(interfaceName))}",
    )
    out.line(0, "{")
    val inherited = inheritedBy(cls, ctx)
    val declared = declaredBy(cls, ctx)
    declared.foreach { p =>
      if p ne declared.head then out.blank()
      out.doc(p.doc, 1)
      val hides = if inherited.contains(p.slot) then "new " else ""
      out.line(1, s"$hides${p.csharpType} ${p.name} { get; }")
    }
    out.line(0, "}")
    out.blank()
    ctx.converters += (
      if isDesignatedUnion(cls) then {
        val key = slotDataName(cls.derivedAttributes(cls.typeDesignatorView.get.slotView.name))
        val members = cls.typeDesignatorMembers.flatMap(m =>
          m.typeDesignatorValues.map(v => s"    (${csharpString(v)}, typeof(${className(m)}))"),
        )
        // Without an optional type designator, a value is of the class itself
        val withoutKey =
          if cls.isConcrete && !cls.typeDesignatorView.get.slotView.slot.required then
            s"typeof(${className(cls)})"
          else "null"
        s"""internal sealed class $converter() : LinkMLUnion<$name>(
           |    ${csharpString(key)},
           |    $withoutKey,
           |${members.mkString(",\n")});""".stripMargin
      } else s"internal sealed class $converter() : LinkMLSingle<$name, ${className(cls)}>;"
    )
  }

  /** The properties that the class's interface declares: those that no parent has, that have
    * another type than in a parent, or that more than one parent has.
    */
  private def declaredBy(cls: ClassView, ctx: Context): Seq[Property] = {
    val inherited = inheritedBy(cls, ctx)
    exposed(cls, ctx).filter { p =>
      inherited.getOrElse(p.slot, Nil) match {
        case Seq(one) => one.csharpType != p.csharpType
        case _ => true
      }
    }
  }

  private def supertypes(names: Seq[String]): String =
    if names.isEmpty then "" else names.mkString(" : ", ", ", "")

  private def writeRecord(cls: ClassView, out: Code, ctx: Context): Unit = {
    val name = className(cls)
    val props = properties(cls, ctx)
    val interfaces = if ctx.defs.isInterface(cls) then Seq(cls) else ctx.defs.interfacesOf(cls)
    val checks = props.flatMap(loadChecks)
    val open = ctx.options.open || cls.allowsExtraSlots
    out.doc(DocLines(cls.cls)(using metadataLanguage(using ctx.options)), 0)
    if !open then out.line(0, "[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]")
    if ctx.options.strict then out.line(0, "[JsonNumberHandling(JsonNumberHandling.Strict)]")
    val supers = interfaces.map(interfaceName) ++
      Option.when(checks.nonEmpty)("IJsonOnDeserialized")
    out.line(0, s"public sealed record $name${supertypes(supers)}")
    out.line(0, "{")
    var first = true
    def member(): Unit = {
      if !first then out.blank()
      first = false
    }
    props.foreach { p =>
      member()
      out.doc(p.doc, 1)
      out.line(1, s"[JsonPropertyName(${csharpString(p.key)})]")
      p.converter.foreachFast(c => out.line(1, s"[JsonConverter(typeof($c))]"))
      val initial = p.designator.map((value, _) => csharpString(value))
        .orElse(p.default.filterNot(_ => p.nullable))
      if p.nullable then
        out.line(1, "[JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]")
      else if initial.isDefined then out.line(1, "[JsonRequired]")
      val required = if !p.nullable && initial.isEmpty then "required " else ""
      out.line(
        1,
        s"public $required${p.csharpType} ${p.name} { get; init; }" +
          initial.fold("")(v => s" = $v;"),
      )
    }
    if open then {
      member()
      out.doc(Seq("The properties beyond the ones in the schema, by key."), 1)
      out.line(1, "[JsonExtensionData]")
      out.line(1, "public Dictionary<string, JsonElement>? ExtraProperties { get; init; }")
    }
    explicitProperties(cls, interfaces, props, ctx).foreach { line =>
      member()
      out.line(1, line)
    }
    if checks.nonEmpty then {
      member()
      out.line(1, "void IJsonOnDeserialized.OnDeserialized()")
      out.line(1, "{")
      checks.foreach(out.line(2, _))
      out.line(1, "}")
    }
    out.line(0, "}")
    out.blank()
  }

  /** Returns explicit implementations of the interface properties that have a wider type than the
    * record's property. C# needs them because an implementation can't have a narrower type.
    */
  private def explicitProperties(
      cls: ClassView,
      interfaces: Seq[ClassView],
      props: Seq[Property],
      ctx: Context,
  ): Seq[String] = {
    val bySlot = props.map(p => p.slot -> p).toMap
    val all = mutable.LinkedHashMap.empty[ClassName, ClassView]
    def add(i: ClassView): Unit =
      if !all.contains(i.name) then {
        all(i.name) = i
        ctx.defs.interfacesOf(i).foreach(add)
      }
    interfaces.foreach(add)
    all.values.toSeq.filter(_.name != cls.name).flatMap { i =>
      declaredBy(i, ctx).flatMap { declared =>
        val own = bySlot(declared.slot)
        val sameType = own.tpe == declared.tpe &&
          (own.nullable == declared.nullable || !own.tpe.isValue)
        Option.when(!sameType) {
          val value = (own.tpe, declared.tpe) match {
            case (CSharpType.Dict(_), CSharpType.Dict(item)) =>
              val access = if own.nullable then "?." else "."
              s"${own.name}${access}ToDictionary(e => e.Key, e => (${item.name})e.Value)"
            case _ => own.name: String
          }
          s"${declared.csharpType} ${interfaceName(i)}.${declared.name} => $value;"
        }
      }
    }
  }

  /** Returns the statements that check a property after loading: no nulls, the right type
    * designator, and the checks of the property.
    */
  private def loadChecks(p: Property): Seq[String] = {
    val label = csharpString(p.key)
    val nulls = p.tpe match {
      case CSharpType.List(item) if !item.isValue => Some("NoNulls")
      case tpe if !p.nullable && !tpe.isValue => Some("NotNull")
      case _ => None
    }
    val designator = p.designator.map { (_, values) =>
      val test = values.map(csharpString).mkString(" or ")
      val message = csharpString(s"must be ${values.mkString(" or ")}")
      val guard = if p.nullable then s"${p.name} is null or $test" else s"${p.name} is $test"
      s"LinkMLCheck.That($guard, $label, $message);"
    }
    val (each, whole) = p.checks.partition(_.each)
    def statements(checks: Seq[Check]): Seq[String] =
      checks.map(c => s"LinkMLCheck.That(${c.condition}, $label, ${csharpString(c.message)});")
    val strict = statements(whole) ++
      (if each.isEmpty then Nil
       else Seq(s"foreach (var item in ${p.name})", "{") ++ statements(each).map("    " + _) :+ "}")
    val guarded =
      if strict.isEmpty || !p.nullable then strict
      else Seq(s"if (${p.name} is not null)", "{") ++ strict.map("    " + _) :+ "}"
    val required = if p.nullable then "" else ", required: true"
    nulls.map {
      case "NoNulls" => s"LinkMLCheck.NoNulls(${p.name}, $label$required);"
      case check => s"LinkMLCheck.$check(${p.name}, $label);"
    }.toSeq ++ designator ++ guarded
  }

  private def writeEnum(ev: EnumView, out: Code, ctx: Context): Unit = {
    given CSharpGeneratorOptions = ctx.options
    val name = enumName(ev)
    val converter = ctx.claim(converterName(name, _))
    val values = ev._enum.permissibleValues.values.toSeq
    out.doc(DocLines(ev._enum), 0)
    out.line(0, s"[JsonConverter(typeof($converter))]")
    out.line(0, s"public enum $name")
    out.line(0, "{")
    values.foreach { pv =>
      val doc = DocLines(pv)
      if doc.nonEmpty && (pv ne values.head) then out.blank()
      out.doc(doc, 1)
      out.line(1, s"${permissibleValueName(ev, pv)},")
    }
    out.line(0, "}")
    out.blank()
    val members = values.map(pv =>
      s"    ($name.${permissibleValueName(ev, pv)}, " +
        s"${csharpString(permissibleValueDataName(ev, pv))})",
    )
    ctx.converters +=
      s"internal sealed class $converter() : LinkMLEnum<$name>(\n${members.mkString(",\n")});"
  }

  private def writeDocument(root: ClassView, name: TargetName, out: Code, ctx: Context): Unit = {
    val inline = root.treeRootInlineType(None)
    val item = typeOf(root, ctx)
    val converter = ctx.claim(converterName(name, _))
    val (tpe, base) = inline match {
      case InlineType.dict(form) =>
        (CSharpType.Dict(item), dictConverter(root, form, ctx))
      case _ => (CSharpType.List(item), s"LinkMLList<${item.name}>")
    }
    out.doc(Seq(TreeRootDocument.description(root, inline)), 0)
    out.line(0, s"[JsonConverter(typeof($converter))]")
    out.line(0, s"public sealed record $name(${tpe.name} Root);")
    out.blank()
    ctx.converters +=
      s"""internal sealed class $converter : JsonConverter<$name>
         |{
         |    private static readonly $base Converter = new();
         |
         |    public override $name Read(
         |        ref Utf8JsonReader reader, global::System.Type type, JsonSerializerOptions options) =>
         |        new(Converter.Read(ref reader, typeof(${tpe.name}), options));
         |
         |    public override void Write(
         |        Utf8JsonWriter writer, $name value, JsonSerializerOptions options) =>
         |        Converter.Write(writer, value.Root, options);
         |}""".stripMargin
  }

  private def file(namespace: String, body: String): String = {
    s"""${GeneratedHeader("//")}// <auto-generated/>
       |#nullable enable
       |#pragma warning disable CS1591 // Not every element of the schema has a description
       |
       |using System;
       |using System.Collections.Generic;
       |using System.Linq;
       |using System.Text.Json;
       |using System.Text.Json.Nodes;
       |using System.Text.Json.Serialization;
       |using System.Text.RegularExpressions;
       |
       |namespace $namespace;
       |
       |""".stripMargin + body
  }
}

object CSharpGenerator {

  /** Returns whether the file defines an enum for [[ev]]. An enum without permissible values is a
    * `string` instead.
    */
  def definesEnum(ev: EnumView): Boolean = ev._enum.permissibleValues.nonEmpty

  /** The type of a property, without the `?` of an optional one. */
  private enum CSharpType(val name: String, val isValue: Boolean) {
    case String extends CSharpType("string", false)
    case Long extends CSharpType("long", true)
    case Double extends CSharpType("double", true)
    case Bool extends CSharpType("bool", true)
    case Decimal extends CSharpType("LinkMLDecimal", true)
    case Date extends CSharpType("DateOnly", true)
    case DateTime extends CSharpType("DateTimeOffset", true)

    /** Any JSON value. */
    case Json extends CSharpType("JsonElement", true)
    case Enum(enumName: TargetName) extends CSharpType(enumName, true)

    /** The interface or record of a class. */
    case Class(typeName: TargetName, cls: ClassView) extends CSharpType(typeName, false)
    case List(item: CSharpType) extends CSharpType(s"IReadOnlyList<${item.name}>", false)
    case Dict(item: CSharpType)
        extends CSharpType(s"IReadOnlyDictionary<string, ${item.name}>", false)

    /** The type of the items of a list, or this type. */
    def element: CSharpType = this match {
      case List(item) => item
      case other => other
    }
  }

  /** A check of the constraints of a slot.
    *
    * @param condition
    *   a C# expression
    * @param each
    *   whether it is about each `item` of a list, not the whole value
    */
  private final case class Check(condition: String, message: String, each: Boolean = false)

  /** A property of a generated record or interface.
    *
    * @param slot
    *   the slot's name in the schema, which doesn't change with an `alias`
    * @param converter
    *   the JSON converter, if it isn't the one of the type
    * @param designator
    *   the default value of the type designator, and every value that marks the class
    * @param default
    *   the `ifabsent` value, as C# code
    * @param checks
    *   the checks of `--strict`, or without it only the checks for null of JSON values
    */
  private final case class Property(
      slot: SlotName,
      key: DataName,
      name: TargetName,
      tpe: CSharpType,
      nullable: Boolean,
      converter: Option[String],
      designator: Option[(String, Seq[String])],
      default: Option[String],
      checks: Seq[Check],
      doc: Seq[String],
  ) {
    def csharpType: String = if nullable then tpe.name + "?" else tpe.name
  }

  /** Mutable state of one generator run. */
  private final class Context(val defs: GeneratedTypes)(using val options: CSharpGeneratorOptions) {
    val properties: mutable.HashMap[ClassName, Seq[Property]] = mutable.HashMap.empty
    val descendants: mutable.HashMap[ClassName, Seq[ClassView]] = mutable.HashMap.empty
    val exposed: mutable.HashMap[ClassName, Seq[Property]] = mutable.HashMap.empty

    /** The declarations of the JSON converters, in the order they are needed. */
    val converters: mutable.ListBuffer[String] = mutable.ListBuffer.empty

    /** The names of the dict converters, by their base class with its arguments. */
    val dicts: mutable.HashMap[String, TargetName] = mutable.HashMap.empty

    /** The names of the types in the file. */
    val names: mutable.HashSet[String] = mutable.HashSet.empty
    val patterns: mutable.LinkedHashMap[String, String] = mutable.LinkedHashMap.empty

    /** Adds a name that is made to differ from those in the file. */
    def claim(make: (String => Boolean) => TargetName): TargetName = {
      val name = make(names)
      names += name
      name
    }
  }

  /** The value of a property that isn't null, as a C# expression. */
  private def valueOf(name: TargetName, tpe: CSharpType, nullable: Boolean): String =
    if nullable && tpe.isValue then name.concat(".Value") else name

  /** A bound as a `double` literal, or None if it is out of range. */
  private def doubleLiteral(bound: String): Option[String] =
    bound.toDoubleOption.filterNot(_.isInfinite).map(_ => bound + "d")

  /** Builds the body of a C# file. */
  private final class Code extends IndentedCode {

    /** Writes an XML doc comment, unless `lines` is empty. */
    def doc(lines: Seq[String], level: Int): Unit =
      if lines.nonEmpty then {
        val escaped = lines.map(xmlText)
        if escaped.sizeIs == 1 && escaped.head.length + level * 4 + 23 <= 100 then
          line(level, s"/// <summary>${escaped.head}</summary>")
        else {
          line(level, "/// <summary>")
          escaped.foreach(l => line(level, s"/// $l".stripTrailing))
          line(level, "/// </summary>")
        }
      }
  }

  /** The text for a doc comment. Characters that XML doesn't allow, and those that end a line in C#
    * but not in the schema's text, become spaces.
    */
  private def xmlText(text: String): String =
    text.flatMap {
      case '&' => "&amp;"
      case '<' => "&lt;"
      case '>' => "&gt;"
      case '\u0085' | '\u2028' | '\u2029' | '\ufffe' | '\uffff' => " "
      case c if c < ' ' && c != '\t' => " "
      case c => c.toString
    }

  /** A C# string literal. Everything outside printable ASCII is escaped. */
  def csharpString(value: String): String = Literals.string(value, cp => cp < ' ' || cp > '~')
}
