package eu.neverblink.linkml.generator.scala

/** The Scala classes, enums and document type that [[ScalaGenerator]] generates for a schema, as
  * data.
  *
  * Generators of code for the generated classes, such as codecs, read this instead of the classes.
  * The runtime macros get the same facts from the compiled classes; this model gets them from the
  * schema, so the code can be plain source.
  *
  * [[ScalaGenerator.model]] builds it from the same fields that [[ScalaGenerator.generate]] prints,
  * and fails if the type of a field here differs from the printed type.
  *
  * @param pkg
  *   the package of the generated classes
  * @param schemaName
  *   the name of the root schema
  * @param schemaTypeName
  *   the name of the root schema as a Scala type name, such as `Meta` for `meta`
  * @param classes
  *   one per LinkML class, except `linkml:Any`, in the order of the schema
  * @param enums
  *   the enums that have permissible values
  * @param treeRoot
  *   the type of the tree root's instances, if the schema has a tree root other than linkml:Any
  * @param document
  *   the document type, if [[ScalaGenerator.generate]] generates one
  */
final case class ScalaModel(
    pkg: String,
    schemaName: String,
    schemaTypeName: String,
    classes: Seq[ScalaModel.ClassDef],
    enums: Seq[ScalaModel.EnumDef],
    treeRoot: Option[ScalaModel.ValueType],
    document: Option[ScalaModel.Document],
) {
  lazy val classByName: Map[String, ScalaModel.ClassDef] = classes.map(c => c.name -> c).toMap
  lazy val classByImpl: Map[String, ScalaModel.ClassDef] =
    classes.flatMap(c => c.implName.map(_ -> c)).toMap

  /** The case classes that implement each class, including its own, by the name of the class. */
  lazy val implementations: Map[String, Seq[String]] =
    classes.map { c =>
      c.name -> classes.filter(d => d.name == c.name || d.ancestors.contains(c.name))
        .flatMap(_.implName)
    }.toMap
  lazy val enumByName: Map[String, ScalaModel.EnumDef] = enums.map(e => e.name -> e).toMap

  /** The names of every generated type: interfaces, case classes, enums and the document type. */
  lazy val typeNames: Set[String] =
    (classes.flatMap(c => c.name +: c.implName.toSeq) ++ enums.map(_.name) ++
      document.map(_.name)).toSet
}

object ScalaModel {

  /** A value type that the runtime library defines. `scalaName` is its name in Scala. */
  enum Builtin(val scalaName: String) {
    case Str extends Builtin("String")
    case NcName extends Builtin("NcName")
    case Int32 extends Builtin("Int")
    case Float32 extends Builtin("Float")
    case Float64 extends Builtin("Double")
    case Bool extends Builtin("Boolean")
    case Decimal extends Builtin("BigDecimal")
    case Any extends Builtin("LinkmlAny")
    case Text extends Builtin("LocalizedText")
    case UriOrCurie extends Builtin("UriOrCurie")
    case Uri extends Builtin("Uri")
    case Curie extends Builtin("Curie")
    case Date extends Builtin("LinkmlDate")
    case Time extends Builtin("LinkmlTime")
    case DateTime extends Builtin("LinkmlDateTime")

    /** A type that LinkML does not know. Its Scala name is the name of its base type. */
    case Unknown(base: String) extends Builtin(base)
  }

  /** The type of the values of a field, without its `Option`, `Seq` or `Map`. */
  enum ValueType {

    /** A runtime type. `alias` is the name of the type alias that the field uses, if it uses one.
      */
    case Scalar(builtin: ScalaModel.Builtin, alias: Option[String] = None)

    /** A `union_of` type. `members` are its alternatives, each a scalar or the alias of one.
      * `alias` is the name of the type alias that the field uses, if it uses one.
      */
    case Union(members: Seq[ValueType], alias: Option[String])

    /** `Reference[name]`: the identifier of an instance of the class `name`. */
    case Ref(className: String)

    /** An enum with permissible values. */
    case Enum(name: String)

    /** The case class of a concrete class. */
    case Impl(name: String)

    /** The interface of a class: an abstract class or trait. A value is one of its implementations.
      */
    case Interface(name: String)

    /** The Scala type as it appears in the generated classes. */
    def scalaType: String = this match {
      case Scalar(s, alias) => alias.getOrElse(s.scalaName)
      case Union(ms, alias) => alias.getOrElse(ms.map(_.scalaType).mkString(" | "))
      case Ref(c) => s"Reference[$c]"
      case Enum(n) => n
      case Impl(n) => n
      case Interface(n) => n
    }

    /** This type without type aliases, with `NcName` as `String` and nested unions flattened, as
      * the macros resolve it. Aliases of the same type are then equal.
      */
    def dealiased: ValueType = this match {
      case Scalar(Builtin.NcName, _) => Scalar(Builtin.Str)
      case Scalar(s, _) => Scalar(s)
      case Union(_, _) => Union(flatMembers, None)
      case other => other
    }

    /** The alternatives of this type, [[dealiased]]: the flattened members of a union, without
      * duplicates, or this type alone.
      */
    def flatMembers: Seq[ValueType] = this match {
      case Union(ms, _) => ms.flatMap(_.flatMembers).distinct
      case other => Seq(other.dealiased)
    }

    /** A name for this type that can be part of a Scala identifier. */
    def key: String = this match {
      case Scalar(s, _) => s"S${s.scalaName.filter(_.isLetterOrDigit)}"
      case Union(ms, _) => ms.map(_.key).mkString("U", "_", "")
      case Ref(c) => s"R${ScalaModel.ident(c)}"
      case Enum(n) => s"E${ScalaModel.ident(n)}"
      case Impl(n) => s"C${ScalaModel.ident(n)}"
      case Interface(n) => s"I${ScalaModel.ident(n)}"
    }
  }

  /** How the values of a field are held. */
  enum Wrapper {

    /** The value itself, for a required single-valued slot. */
    case Plain

    /** `Option[...]`. */
    case Optional

    /** A `Boolean` that is `false` when absent, used for an optional boolean slot in place of
      * `Option[Boolean]`.
      */
    case FalseByDefault

    /** `Seq[...]`. */
    case Many

    /** `Map[String, ...]`, keyed by the identifiers of the values. */
    case Dict(form: DictForm)

    /** How many values the field holds, without the details of how they are stored. */
    def shape: Shape = this match {
      case Plain | FalseByDefault => Shape.One
      case Optional => Shape.Opt
      case Many => Shape.Many
      case Dict(_) => Shape.Dict
    }
  }

  /** How many values a field holds: one, an `Option`, a `Seq` or a `Map`. */
  enum Shape {
    case One, Opt, Many, Dict

    /** Returns the Scala type of a field of this shape whose values are of type `valueType`. */
    def scalaType(valueType: String): String = this match {
      case One => valueType
      case Opt => s"Option[$valueType]"
      case Many => s"Seq[$valueType]"
      case Dict => s"Map[String, $valueType]"
    }
  }

  /** The dict form of a `Map` field: `@simpleDict` or `@compactDict`. */
  enum DictForm {
    case Simple, Compact
  }

  /** What a field is for, in the dict forms of its class. */
  enum Role {
    case Regular

    /** `@id`: the key of the object in a dict. */
    case Id

    /** `@value`: the value of the object in a simple dict. */
    case Value
  }

  /** A field of a case class.
    *
    * @param scalaName
    *   the name of the field in Scala, with backticks if it needs them
    * @param key
    *   the key of the field in YAML and JSON
    * @param default
    *   the Scala expression of its default value, if it has one
    * @param serializeDefault
    *   whether encoding outputs the field even when it has its default value. True for a default
    *   from `ifabsent` and for a type designator.
    * @param required
    *   whether the field is required although its type is an `Option`, for example when a
    *   `slot_usage` makes an optional slot required
    * @param rank
    *   the `rank` of the slot in the class, if it has one
    */
  final case class Field(
      scalaName: String,
      key: String,
      valueType: ValueType,
      wrapper: Wrapper,
      role: Role,
      default: Option[String],
      serializeDefault: Boolean,
      required: Boolean,
      rank: Option[Int] = None,
  ) {
    def scalaType: String = wrapper.shape.scalaType(valueType.scalaType)

    /** Whether a value read from data must have this field: it has no default, or is required. */
    def mustBePresent: Boolean = default.isEmpty || required

    /** The default that encoding leaves out: the field's default, unless it is
      * [[serializeDefault]].
      */
    def skippedDefault: Option[String] = default.filterNot(_ => serializeDefault)
  }

  /** The Scala classes of a LinkML class.
    *
    * @param name
    *   the name of the interface, or of the case class when there is only a case class
    * @param linkmlName
    *   the name of the class in the schema
    * @param implName
    *   the name of the case class, if the class is concrete
    * @param fields
    *   the fields of the case class, in constructor order. Also set for an abstract class, which
    *   has no case class.
    * @param extraSlotsAllowed
    *   whether a value may have slots that the class doesn't declare
    * @param inferred
    *   the fields that an `equals_expression` computes, in order
    * @param ancestors
    *   the names of the classes it inherits from, at any depth, by `is_a` or as mixins
    * @param designator
    *   the `@typeDesignator` annotation of the interface, if it has one
    */
  final case class ClassDef(
      name: String,
      linkmlName: String,
      implName: Option[String],
      fields: Seq[Field],
      extraSlotsAllowed: Boolean,
      inferred: Seq[Inferred],
      ancestors: Seq[String],
      designator: Option[Designator],
  ) {

    /** The `@id` field: the key of a value in a dict. */
    def idField: Option[Field] = fields.find(_.role == Role.Id)

    /** The `@value` field: the value of an entry in a simple dict. */
    def valueField: Option[Field] = fields.find(_.role == Role.Value)
  }

  /** A field that an `equals_expression` computes.
    *
    * @param scalaName
    *   the name of the field
    * @param slotName
    *   the name of the slot, for error messages
    * @param optional
    *   whether the field is an `Option`. Inference fills in an `Option` field and only checks a
    *   required one.
    * @param expression
    *   a Scala expression of type `String` that computes the value from the fields of a value named
    *   `x`
    */
  final case class Inferred(
      scalaName: String,
      slotName: String,
      optional: Boolean,
      expression: String,
  )

  /** The type designator of a class.
    *
    * @param key
    *   the key of the designator slot
    * @param members
    *   the case classes that a value can be, with the designator values that select each. Encoding
    *   checks them in this order.
    */
  final case class Designator(key: String, members: Seq[(String, Seq[String])])

  /** An enum: a class with a case object per permissible value. The class is sealed unless the enum
    * is abstract.
    *
    * @param cases
    *   the object name and the text of each permissible value
    */
  final case class EnumDef(name: String, cases: Seq[(String, String)])

  /** The type of a whole document, when the tree root has a `tree_root_as` other than `plain`.
    *
    * @param name
    *   the name of the type alias or class
    * @param element
    *   the type of the tree root's instances
    * @param wrapper
    *   [[Wrapper.Optional]], [[Wrapper.Many]] or [[Wrapper.Dict]]. A dict document is a case class
    *   with one `@flatten` field, `entries`, so it is encoded as the map alone.
    */
  final case class Document(name: String, element: ValueType, wrapper: Wrapper)

  /** Returns `name` without the characters other than letters, digits and `_`, so that it can be
    * part of an identifier.
    */
  def ident(name: String): String = name.filter(c => c.isLetterOrDigit || c == '_')
}
