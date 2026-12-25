package eu.neverblink.linkml.generator.go

import eu.neverblink.linkml.generator.CharDocumentGenerator
import eu.neverblink.linkml.generator.options.{GoDateType, GoGeneratorOptions}
import eu.neverblink.linkml.generator.util.{
  DataDefinitions,
  DataName,
  DocLines,
  GeneratedHeader,
  Literals,
  PackageName,
  TargetName,
  TreeRootDocument,
}
import eu.neverblink.linkml.generator.util.Pruning.pruning
import eu.neverblink.linkml.generator.util.metadataLanguage
import eu.neverblink.linkml.rdf.io.CharSink
import eu.neverblink.linkml.runtime.FastUtils.*
import eu.neverblink.linkml.schemaview.*

import scala.collection.mutable

/** Generates Go structs that load and dump the JSON that the JSON Schema generator describes, with
  * `encoding/json`. The file uses only the standard library.
  *
  * Each class is a struct with all of its slots, including the inherited ones. A class whose
  * subclasses have a type designator also has an interface, which the structs of the class and its
  * subclasses implement. A slot with such a range has the type of the interface, and the type
  * designator determines the struct when loading.
  */
final class GoGenerator(using sv: SchemaView) extends CharDocumentGenerator[GoGeneratorOptions] {
  import GoGenerator.*

  private val renamer = GoRenamer()
  import renamer.*

  override protected def defaultOptions: GoGeneratorOptions = GoGeneratorOptions()

  override protected def writeChars(sink: CharSink, options: GoGeneratorOptions): Unit =
    sink.append(generate(options))

  def generate(options: GoGeneratorOptions = GoGeneratorOptions()): String = {
    options.`package`.foreachFast(PackageName.check(_, PackageName.Language.Go))
    val ctx = Context(DataDefinitions(options.pruning))(using options)
    checkNames(ctx)
    ctx.defs.classes.foreach { cls =>
      if isUnion(cls, ctx) then writeInterface(cls, ctx)
      if hasStruct(cls, ctx) then writeStruct(cls, ctx)
    }
    ctx.defs.enums.foreach(writeEnum(_, ctx))
    ctx.defs.document.foreachFast(writeDocument(_, ctx))
    ctx.dicts.foreach((spec, name) => writeDict(spec, name, ctx))
    val functions = ctx.runtime.functions
    val imports = (ctx.imports ++ functions.flatMap(_.imports)).toSeq.sorted
    val header = GeneratedHeader.go + s"\npackage ${packageName(options)}\n\n"
    val importBlock =
      if imports.isEmpty then ""
      else imports.map(i => s"\t\"$i\"\n").mkString("import (\n", "", ")\n\n")
    val body = ctx.out.result + functions.map(_.code).mkString("\n")
    (header + importBlock + body).stripTrailing + "\n"
  }

  /** Returns the package of the generated code: the option, or the schema's name. */
  def packageName(options: GoGeneratorOptions): String =
    options.`package`.getOrElseFast(PackageName.ofSchema(sv, PackageName.Language.Go))

  /** Fails if two declarations have the same name. */
  private def checkNames(ctx: Context): Unit = {
    val owners = mutable.HashMap.empty[String, String]
    def claim(name: String, owner: String): Unit = {
      ctx.names += name
      owners.put(name, owner).foreachFast { other =>
        throw new IllegalArgumentException(
          s"$owner and $other both map to the Go name '$name'. " +
            "Rename one of them to generate Go.",
        )
      }
    }
    ctx.defs.classes.foreach { cls =>
      if hasStruct(cls, ctx) then claim(className(cls), s"class '${cls.name}'")
      if isUnion(cls, ctx) then {
        claim(unionName(cls), s"the interface of class '${cls.name}'")
        claim(unmarshalName(cls), s"the function that loads class '${cls.name}'")
      }
    }
    ctx.defs.enums.foreach { ev =>
      claim(enumName(ev), s"enum '${ev.name}'")
      ev._enum.permissibleValues.values.foreach(pv =>
        claim(
          permissibleValueName(ev, pv),
          s"value '${permissibleValueDataName(ev, pv)}' of enum '${ev.name}'",
        ),
      )
    }
    ctx.defs.document.foreachFast(root =>
      claim(documentTypeName, s"the document type of tree root '${root.name}'"),
    )
  }

  /** Returns whether the class has an interface: the type designator determines the class of a
    * value.
    */
  private def isUnion(cls: ClassView, ctx: Context): Boolean =
    ctx.unions.getOrElseUpdate(
      cls.name,
      cls.isTypeDesignatorUnion && cls.typeDesignatorView.exists(isString) &&
        cls.typeDesignatorMembers.forall(_.typeDesignatorValues.nonEmpty),
    )

  /** Returns whether the class has a struct. Only an abstract class with an interface has none. */
  private def hasStruct(cls: ClassView, ctx: Context): Boolean =
    cls.isConcrete || !isUnion(cls, ctx)

  private def isString(attribute: AttributeView): Boolean = attribute match {
    case TypeAttributeView(slot, _, tv) =>
      !slot.slot.multivalued && !tv.isUnion && (tv.runtimeType match {
        case StringType | UriOrCurieType | UriType | CurieType | NcNameType => true
        case _ => false
      })
    case _ => false
  }

  private def fields(cls: ClassView, ctx: Context): Seq[Field] =
    ctx.fields.getOrElseUpdate(
      cls.name, {
        val all = cls.sortedNarrowedAttributeViews.map(field(_, cls, ctx))
        val seen = mutable.HashMap.empty[String, String]
        all.foreach { f =>
          seen.put(f.name, f.slot).foreachFast { other =>
            throw new IllegalArgumentException(
              s"Slots '$other' and '${f.slot}' of class '${cls.name}' both map to the Go name " +
                s"'${f.name}'. Rename or alias one of them to generate Go.",
            )
          }
        }
        all
      },
    )

  private def field(attribute: AttributeView, owner: ClassView, ctx: Context): Field = {
    val slot = attribute.slotView
    val key = slotDataName(slot)
    if !key.forall(c => Character.isLetterOrDigit(c) || tagPunctuation.contains(c)) then
      throw new IllegalArgumentException(
        s"The key '$key' of class '${owner.name}' can't be in a Go struct tag. " +
          "Give the slot another alias to generate Go.",
      )
    val designator =
      if !owner.isConcrete || !owner.typeDesignatorView.exists(v =>
          v.slotView.name == slot.name && isString(v),
        )
      then Nil
      else owner.typeDesignatorValues
    val default = if designator.isEmpty then defaultValue(attribute) else None
    val required = slot.slot.required
    val value = fieldType(attribute, owner, ctx)
    val tpe =
      if value.kind == Kind.Plain && designator.isEmpty && (!required || default.isDefined) then
        value.pointer
      else value
    val doc = DocLines(slot.slot)(using metadataLanguage(using ctx.options)) ++
      DocLines.reference(attribute, className) ++
      default.map((_, text) => s"Defaults to `$text`.")
    val whenMissing =
      if !required then None
      else default.map(_._1).orElse(Option.when(tpe.kind == Kind.List)(tpe.name + "{}"))
    Field(
      slot.name,
      key,
      slotName(slot),
      tpe,
      required && default.isEmpty,
      designator,
      whenMissing,
      doc,
    )
  }

  /** Returns the `ifabsent` value of a slot with one value, as Go code and as text. */
  private def defaultValue(attribute: AttributeView): Option[(String, String)] = attribute match {
    case _ if attribute.slotView.slot.multivalued || attribute.rangeAlternatives.nonEmpty => None
    case TypeAttributeView(slot, _, tv) if !tv.isUnion =>
      slot.ifAbsent(tv).collect {
        case s: String if tv.runtimeType == StringType => (goString(s), s)
        case i: Int if tv.runtimeType == IntegerType => (i.toString, i.toString)
        case b: Boolean => (b.toString, b.toString)
      }
    case EnumAttributeView(slot, _, ev) if definesEnum(ev) =>
      slot.ifAbsent(ev).map(pv => (permissibleValueName(ev, pv), permissibleValueDataName(ev, pv)))
    case _ => None
  }

  /** Returns the type of a slot, before an optional one becomes a pointer. */
  private def fieldType(attribute: AttributeView, owner: ClassView, ctx: Context): GoType = {
    val alternatives = attribute.rangeAlternatives
    lazy val value =
      if alternatives.isEmpty then valueType(attribute, ctx)
      else union(alternatives.map(valueType(_, ctx)))
    attribute match {
      case ClassInlineAttributeView(_, _, cls, InlineType.dict(form))
          if alternatives.isEmpty && !cls.isAny =>
        GoType.value(dictType(cls, form, ctx), Kind.Dict)
      case _ if attribute.slotView.slot.multivalued => value.list
      // Go structs can't contain themselves
      case _ if value.kind == Kind.Plain && contains(attribute, owner.name, ctx) => value.pointer
      case _ => value
    }
  }

  /** Returns whether a value of a slot is the struct of `cls`, or contains it. */
  private def contains(
      attribute: AttributeView,
      cls: ClassName,
      ctx: Context,
      seen: mutable.HashSet[ClassName] = mutable.HashSet.empty,
  ): Boolean = {
    val alternatives = attribute.rangeAlternatives
    (if alternatives.isEmpty then Seq(attribute) else alternatives).exists {
      case ClassInlineAttributeView(_, _, range, _) if !range.isAny && !isUnion(range, ctx) =>
        range.name == cls || seen.add(range.name) && range.narrowedAttributeViews.values.exists(a =>
          a.slotView.slot.required && !a.slotView.slot.multivalued && contains(a, cls, ctx, seen),
        )
      case _ => false
    }
  }

  /** Returns the type of one value of a slot. */
  private def valueType(attribute: AttributeView, ctx: Context): GoType = attribute match {
    case ClassInlineAttributeView(_, _, cls, _) if !cls.isAny => classType(cls, ctx)
    case ClassReferenceAttributeView(_, _, _, identifier) => typeOf(identifier.typeView, ctx)
    case TypeAttributeView(_, _, tv) => typeOf(tv, ctx)
    case EnumAttributeView(_, _, ev) if definesEnum(ev) =>
      // Without an empty value, an empty string can stand for a missing one
      val hasEmpty =
        ev._enum.permissibleValues.values.exists(permissibleValueDataName(ev, _).isEmpty)
      GoType.value(enumName(ev), if hasEmpty then Kind.Plain else Kind.Enum)
    case _: EnumAttributeView => GoType.value("string", Kind.Plain)
    case _ => GoType.value("any", Kind.Interface)
  }

  private def classType(cls: ClassView, ctx: Context): GoType =
    if isUnion(cls, ctx) then GoType(unionName(cls), unmarshalName(cls), Kind.Interface)
    else GoType.value(className(cls), Kind.Plain)

  private def typeOf(tv: TypeView, ctx: Context): GoType =
    if tv.isUnion then union(tv.unionAlternatives.map(typeOf(_, ctx)))
    else
      tv.runtimeType match {
        case IntegerType => GoType.value("int64", Kind.Plain)
        case FloatType | DoubleType => GoType.value("float64", Kind.Plain)
        case BooleanType => GoType.value("bool", Kind.Plain)
        case DecimalType =>
          GoType(
            "json.Number",
            GoRuntime.Decimal.name,
            Kind.Plain,
            Set(GoRuntime.Decimal),
            Set("encoding/json"),
          )
        case DateTimeType if ctx.options.dateType == GoDateType.Time =>
          GoType.value("time.Time", Kind.Plain).copy(imports = Set("time"))
        case LocalizedTextType | AnyType | UnknownType => GoType.value("any", Kind.Interface)
        case StringType | UriOrCurieType | UriType | CurieType | NcNameType | DateType |
            DateTimeType | TimeType =>
          GoType.value("string", Kind.Plain)
      }

  /** `any`, unless all members have the same type. */
  private def union(members: Seq[GoType]): GoType =
    members.distinct match {
      case Seq(one) => one
      case _ => GoType.value("any", Kind.Interface)
    }

  /** Returns the name of the type of a dict of `cls`. */
  private def dictType(cls: ClassView, form: DictForm, ctx: Context): String = {
    val keyAttribute = cls.attributeViews(form.key)
    val quoted = valueType(keyAttribute, ctx).name match {
      case "int64" | "float64" | "bool" | "json.Number" => false
      case _ => true
    }
    val value = form match {
      case CollectionForm.SimpleDict(_, value) if !isUnion(cls, ctx) =>
        cls.attributeViews.get(value).filterNot(_.isInstanceOf[ClassInlineAttributeView])
          .map(a => slotDataName(a.slotView))
      case _ => None
    }
    val spec = DictSpec(cls, slotDataName(keyAttribute.slotView), quoted, value)
    ctx.dicts.getOrElseUpdate(
      spec, {
        val name = dictName(cls, ctx.names)
        ctx.names += name
        name
      },
    )
  }

  /** Returns the classes whose interfaces the struct of a class implements. */
  private def unionsOf(cls: ClassView, ctx: Context): Seq[ClassView] =
    if cls.isConcrete then unionAncestors(cls, ctx) else Nil

  /** Returns those of the class and its ancestors that have an interface. */
  private def unionAncestors(cls: ClassView, ctx: Context): Seq[ClassView] = {
    val ancestors = cls.ancestorsWithSelf.map(_.name).toSet
    ctx.defs.classes.filter(u => ancestors(u.name) && isUnion(u, ctx))
  }

  /** Returns the fields that all structs of an interface have with the same type, so that the
    * interface can have a method for each.
    */
  private def sharedFields(union: ClassView, ctx: Context): Seq[Field] =
    ctx.shared.getOrElseUpdate(
      union.name, {
        val members = union.typeDesignatorMembers.map(fields(_, ctx))
        val names = members.flatten.map(_.name).toSet
        members.head.filter { f =>
          !names(getterName(f.name)) &&
          members.forall(_.exists(o => o.name == f.name && o.tpe.name == f.tpe.name))
        }
      },
    )

  private def writeInterface(cls: ClassView, ctx: Context): Unit = {
    val out = ctx.out
    val name = unionName(cls)
    val key = slotDataName(cls.typeDesignatorView.get.slotView)
    val doc = DocLines(cls.cls)(using metadataLanguage(using ctx.options))
    val members = cls.typeDesignatorMembers.map(m => s"[*${className(m)}]").mkString(", ")
    out.doc(0, doc ++ Option.when(doc.nonEmpty)("") :+ s"The type is one of $members.")
    out.line(0, s"type $name interface {")
    sharedFields(cls, ctx).foreach { f =>
      out.doc(1, f.doc)
      out.line(1, s"${getterName(f.name)}() ${f.tpe.name}")
    }
    // Also the methods of the interfaces of the ancestors, so that a value is assignable to those
    unionAncestors(cls, ctx).foreach(u => out.line(1, s"is${unionName(u)}()"))
    out.line(0, "}")
    out.blank()
    ctx.imports += "fmt"
    out.doc(0, Seq(s"${unmarshalName(cls)} loads an object as the struct for its `$key`."))
    out.line(0, s"func ${unmarshalName(cls)}(data []byte) ($name, error) {")
    out.line(1, s"designator, err := ${ctx.runtime(GoRuntime.Designator)}(data, ${goString(key)})")
    out.line(1, "if err != nil {")
    out.line(2, "return nil, err")
    out.line(1, "}")
    out.line(1, "switch designator {")
    val seen = mutable.HashSet.empty[String]
    cls.typeDesignatorMembers.foreach { m =>
      val values = m.typeDesignatorValues.filter(seen.add)
      if values.nonEmpty then {
        out.line(1, s"case ${values.map(goString).mkString(", ")}:")
        out.line(2, s"return ${ctx.runtime(GoRuntime.Value)}[*${className(m)}](data)")
      }
    }
    out.line(1, "}")
    val message = goString(s"$key: %q is not a type of $name")
    out.line(1, s"return nil, fmt.Errorf($message, designator)")
    out.line(0, "}")
    out.blank()
  }

  private def writeStruct(cls: ClassView, ctx: Context): Unit = {
    val out = ctx.out
    val name = className(cls)
    val all = fields(cls, ctx)
    out.doc(0, DocLines(cls.cls)(using metadataLanguage(using ctx.options)))
    if all.isEmpty then out.line(0, s"type $name struct{}")
    else {
      out.line(0, s"type $name struct {")
      out.columns(all.map(f => (f.doc, Seq(f.name, f.tpe.name, f.tag))))
      out.line(0, "}")
    }
    out.blank()
    val unions = unionsOf(cls, ctx)
    unions.foreach { u =>
      out.line(0, s"func (x *$name) is${unionName(u)}() {}")
      out.blank()
    }
    unions.flatMap(sharedFields(_, ctx)).map(f => f.name -> f.tpe.name).distinct.foreach {
      (field, tpe) =>
        out.doc(0, Seq(s"${getterName(field)} returns the field $field."))
        // Not on one line, because gofmt splits the long ones
        out.line(0, s"func (x *$name) ${getterName(field)}() $tpe {")
        out.line(1, s"return x.$field")
        out.line(0, "}")
        out.blank()
    }
    writeUnmarshal(name, all, ctx)
    if all.exists(f => f.designator.nonEmpty || f.whenMissing.isDefined) then
      writeMarshal(name, all, ctx)
  }

  private def writeUnmarshal(name: String, all: Seq[Field], ctx: Context): Unit = {
    val out = ctx.out
    ctx.runtime(GoRuntime.Object)
    out.doc(
      0,
      Seq("UnmarshalJSON loads an object. It fails for missing, unknown and mistyped values."),
    )
    out.line(0, s"func (x *$name) UnmarshalJSON(data []byte) error {")
    out.line(1, "object := linkmlParse(data)")
    all.foreach { f =>
      ctx.use(f.tpe)
      out.line(
        1,
        s"linkmlField(object, ${goString(f.key)}, ${f.required}, &x.${f.name}, ${f.tpe.load})",
      )
    }
    all.flatMap(f => f.designator.map(_ => f)).headOption match {
      case Some(f) =>
        out.line(1, "if err := object.done(); err != nil {")
        out.line(2, "return err")
        out.line(1, "}")
        out.line(1, s"return ${checkType(f, ctx)}")
      case None => out.line(1, "return object.done()")
    }
    out.line(0, "}")
    out.blank()
  }

  /** Returns the call that sets a missing type designator and checks its value. */
  private def checkType(f: Field, ctx: Context): String = {
    val values = f.designator.map(goString).mkString(", ")
    s"${ctx.runtime(GoRuntime.Type)}(${goString(f.key)}, &x.${f.name}, $values)"
  }

  /** Writes a method that fills in the values that Go code can leave out, but the data can't. */
  private def writeMarshal(name: String, all: Seq[Field], ctx: Context): Unit = {
    val out = ctx.out
    ctx.imports += "encoding/json"
    out.doc(
      0,
      Seq(
        "MarshalJSON writes an object, with its type designator and the defaults of required slots.",
      ),
    )
    out.line(0, s"func (x $name) MarshalJSON() ([]byte, error) {")
    all.foreach { f =>
      if f.designator.nonEmpty then {
        out.line(1, s"if err := ${checkType(f, ctx)}; err != nil {")
        out.line(2, "return nil, err")
        out.line(1, "}")
      }
      f.whenMissing.foreachFast { value =>
        if f.tpe.kind == Kind.Pointer then
          out.line(1, s"${ctx.runtime(GoRuntime.Default)}(&x.${f.name}, $value)")
        else {
          val missing = if f.tpe.kind == Kind.List then "nil" else "\"\""
          out.line(1, s"if x.${f.name} == $missing {")
          out.line(2, s"x.${f.name} = $value")
          out.line(1, "}")
        }
      }
    }
    // A type without methods, because json.Marshal would call this method again
    out.line(1, s"type plain $name")
    out.line(1, "return json.Marshal(plain(x))")
    out.line(0, "}")
    out.blank()
  }

  private def writeEnum(ev: EnumView, ctx: Context): Unit = {
    val out = ctx.out
    given GoGeneratorOptions = ctx.options
    val name = enumName(ev)
    val values = ev._enum.permissibleValues.values.toSeq
    out.doc(0, DocLines(ev._enum))
    out.line(0, s"type $name string")
    out.blank()
    out.line(0, "const (")
    out.columns(values.map { pv =>
      val value = goString(permissibleValueDataName(ev, pv))
      (DocLines(pv), Seq(permissibleValueName(ev, pv), s"$name = $value"))
    })
    out.line(0, ")")
    out.blank()
    out.doc(0, Seq("UnmarshalJSON loads one of the values of the enum."))
    out.line(0, s"func (x *$name) UnmarshalJSON(data []byte) error {")
    val names = values.map(permissibleValueName(ev, _)).mkString(", ")
    out.line(1, s"return ${ctx.runtime(GoRuntime.Enum)}(data, x, $names)")
    out.line(0, "}")
    out.blank()
  }

  private def writeDocument(root: ClassView, ctx: Context): Unit = {
    val out = ctx.out
    val inline = root.treeRootInlineType(None)
    val name = documentTypeName
    out.doc(0, Seq(TreeRootDocument.description(root, inline)))
    inline match {
      case InlineType.dict(form) =>
        out.line(0, s"type $name = ${dictType(root, form, ctx)}")
        out.blank()
      case _ =>
        val list = classType(root, ctx).list
        ctx.use(list)
        ctx.imports += "encoding/json"
        out.line(0, s"type $name ${list.name}")
        out.blank()
        out.doc(0, Seq("UnmarshalJSON loads a list."))
        out.line(0, s"func (x *$name) UnmarshalJSON(data []byte) error {")
        out.line(1, s"list, err := ${list.load}(data)")
        out.line(1, "*x = list")
        out.line(1, "return err")
        out.line(0, "}")
        out.blank()
        out.doc(0, Seq("MarshalJSON writes a list. A nil list is an empty one."))
        out.line(0, s"func (x $name) MarshalJSON() ([]byte, error) {")
        out.line(1, "if x == nil {")
        out.line(2, """return []byte("[]"), nil""")
        out.line(1, "}")
        out.line(1, s"return json.Marshal(${list.name}(x))")
        out.line(0, "}")
        out.blank()
    }
  }

  private def writeDict(spec: DictSpec, name: String, ctx: Context): Unit = {
    val out = ctx.out
    val item = classType(spec.item, ctx)
    ctx.use(item)
    val key = goString(spec.key)
    val value = goString(spec.value.getOrElse(""))
    out.doc(
      0,
      Seq(
        s"$name is a dict of ${className(spec.item)} by `${spec.key}`. Loading sets that key in each " +
          "object, and dumping leaves it out.",
      ),
    )
    out.line(0, s"type $name map[string]${item.name}")
    out.blank()
    out.doc(0, Seq("UnmarshalJSON loads a dict."))
    out.line(0, s"func (x *$name) UnmarshalJSON(data []byte) error {")
    val load = ctx.runtime(GoRuntime.LoadDict)
    out.line(1, s"dict, err := $load(data, $key, ${spec.quotedKey}, $value, ${item.load})")
    out.line(1, "*x = dict")
    out.line(1, "return err")
    out.line(0, "}")
    out.blank()
    out.doc(0, Seq("MarshalJSON writes a dict. A nil dict is an empty one."))
    out.line(0, s"func (x $name) MarshalJSON() ([]byte, error) {")
    out.line(1, s"return ${ctx.runtime(GoRuntime.DumpDict)}(x, $key, $value)")
    out.line(0, "}")
    out.blank()
  }
}

object GoGenerator {
  export DataDefinitions.definesEnum

  /** The punctuation that `encoding/json` allows in the key of a struct tag. */
  private val tagPunctuation = "!#$%&()*+-./:;<=>?@[]^_{|}~ "

  /** The Go value of a type that stands for a missing value. */
  private enum Kind {

    /** None, so an optional value needs a pointer. */
    case Plain

    /** An empty string. */
    case Enum

    /** `nil`. */
    case Pointer, Interface, List, Dict
  }

  /** @param load
    *   the Go function that loads a value of the type
    * @param functions
    *   the functions of the file that `load` uses
    * @param imports
    *   the packages that the type is from
    */
  private final case class GoType(
      name: String,
      load: String,
      kind: Kind,
      functions: Set[GoRuntime] = Set.empty,
      imports: Set[String] = Set.empty,
  ) {
    def pointer: GoType = wrapped("*", GoRuntime.Pointer, Kind.Pointer)

    def list: GoType = wrapped("[]", GoRuntime.List, Kind.List)

    private def wrapped(prefix: String, function: GoRuntime, kind: Kind): GoType =
      GoType(prefix + name, s"${function.name}($load)", kind, functions + function, imports)
  }

  private object GoType {

    /** A type that `encoding/json` can load. */
    def value(name: String, kind: Kind): GoType =
      GoType(name, s"${GoRuntime.Value.name}[$name]", kind, Set(GoRuntime.Value))
  }

  /** A field of a struct.
    *
    * @param required
    *   whether the data must have a value
    * @param designator
    *   the values that mark the class, if this is its type designator
    * @param whenMissing
    *   the value that is dumped if the field has none, as Go code
    */
  private final case class Field(
      slot: SlotName,
      key: DataName,
      name: TargetName,
      tpe: GoType,
      required: Boolean,
      designator: Seq[String],
      whenMissing: Option[String],
      doc: Seq[String],
  ) {
    def tag: String =
      if !required && designator.isEmpty then s"`json:\"$key,omitzero\"`"
      // A tag with only `-` would leave out the field
      else if key == "-" then "`json:\"-,\"`"
      else s"`json:\"$key\"`"
  }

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

  /** Mutable state of one generator run. */
  private final case class Context(defs: DataDefinitions)(using val options: GoGeneratorOptions) {
    val out: Code = Code()
    val imports: mutable.HashSet[String] = mutable.HashSet.empty
    val runtime: GoRuntime.Used = GoRuntime.Used()
    val fields: mutable.HashMap[ClassName, Seq[Field]] = mutable.HashMap.empty
    val unions: mutable.HashMap[ClassName, Boolean] = mutable.HashMap.empty
    val shared: mutable.HashMap[ClassName, Seq[Field]] = mutable.HashMap.empty
    val dicts: mutable.LinkedHashMap[DictSpec, String] = mutable.LinkedHashMap.empty

    /** The names of the types, constants and functions of the file. */
    val names: mutable.HashSet[String] = mutable.HashSet.empty

    /** Adds what a type needs to the file. */
    def use(tpe: GoType): Unit = {
      tpe.functions.foreach(runtime(_))
      imports ++= tpe.imports
    }
  }

  /** Builds the declarations of a Go file, in the format of gofmt. */
  private final class Code {
    private val sb = java.lang.StringBuilder()

    def line(level: Int, text: String): Unit = {
      var i = 0
      while i < level do {
        sb.append('\t')
        i += 1
      }
      sb.append(text).append('\n')
    }

    def blank(): Unit = sb.append('\n')

    def doc(level: Int, lines: Seq[String]): Unit =
      lines.foreach(l => line(level, s"// $l".stripTrailing))

    /** Writes rows of cells, each with a doc comment. Like gofmt, aligns the cells of rows that
      * have no comment between them.
      */
    def columns(rows: Seq[(Seq[String], Seq[String])]): Unit = {
      var rest = rows
      while rest.nonEmpty do {
        val (same, next) = rest.tail.span(_._1.isEmpty)
        val block = rest.head +: same
        val widths = block.map(_._2.map(_.length)).transpose.map(_.max)
        doc(1, rest.head._1)
        block.foreach { (_, cells) =>
          line(1, cells.zip(widths).map((c, w) => c.padTo(w, ' ')).mkString(" ").stripTrailing)
        }
        rest = next
      }
    }

    def result: String = sb.toString
  }

  /** Returns a Go string literal. Everything outside printable ASCII is escaped. */
  def goString(value: String): String =
    // `\u` escapes of surrogates are not valid in Go
    Literals.string(value, cp => cp < ' ' || cp == 0x7f || (cp > '~' && cp < 0x10000))
}
