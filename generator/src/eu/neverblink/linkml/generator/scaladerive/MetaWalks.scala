package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.{ScalaGenerator, ScalaModel}
import eu.neverblink.linkml.generator.scala.ScalaModel.*

/** A walk over the classes of the metamodel, written as one object.
  *
  * @param pkg
  *   the package of the object, which may differ from the model's
  * @param objectName
  *   the name of the object
  */
abstract class MetaWalkDerivation(pkg: String, objectName: String) extends Derivation {

  /** The imports the code needs, besides the model's package. */
  protected def imports: Seq[String]

  /** The rules of the walk, for this model. */
  protected def rules(model: ScalaModel): WalkRules

  /** Returns the public members of the object: one instance for each root, which calls the methods
    * of `walk`.
    */
  protected def instances(model: ScalaModel, walk: Walk): String

  /** What the object is for, as its doc comment. */
  protected def doc: String

  final def files(model: ScalaModel): Seq[(String, String)] = {
    val walk = Walk(model, rules(model))
    val members = instances(model, walk)
    val methods = walk.methods()
    val allImports = (if (pkg == model.pkg) imports else s"${model.pkg}.*" +: imports)
      .map("import ".concat).mkString("\n")
    val content =
      s"""package $pkg
         |
         |$allImports
         |
         |/** $doc */
         |// Every method takes all parameters of the walk, even those it doesn't use
         |@scala.annotation.nowarn("msg=unused explicit parameter")
         |object $objectName {
         |
         |$members
         |$methods}
         |""".stripMargin
    Seq(s"$objectName.scala" -> content)
  }

  /** The class of the model named `name`. */
  protected def classNamed(model: ScalaModel, name: String): ClassDef =
    model.classByName.getOrElse(name, throw IllegalArgumentException(s"No class '$name'"))

  /** Returns true for `domain_of` and `owner`, which SchemaView fills in when it loads a schema. */
  protected def isDerivedField(f: Field): Boolean = f.key == "domain_of" || f.key == "owner"
}

/** Writes collectors of the references in a value of a metamodel class, at any depth, with the kind
  * of element each one refers to, as `ReferenceCollector.derived` in schemaview does.
  *
  * @param roots
  *   (name of the instance, metamodel class, YAML keys of its fields to leave out)
  */
final case class ReferenceCollectorDerivation(
    roots: Seq[(String, String, Seq[String])],
    pkg: String = "eu.neverblink.linkml.schemaview",
    objectName: String = "MetaReferenceCollectors",
) extends MetaWalkDerivation(pkg, objectName) {

  protected def doc: String = "Collectors of the references in metamodel values, at any depth."

  protected def imports: Seq[String] = Seq(
    "eu.neverblink.linkml.runtime.*",
    "eu.neverblink.linkml.runtime.FastUtils.*",
    "eu.neverblink.linkml.schemaview.SchemaReachabilityQuery.{ElementTypeTag, TaggedReference}",
    "scala.collection.mutable",
  )

  private val tags = Map(
    "ClassDefinition" -> "classDef",
    "TypeDefinition" -> "typeDef",
    "SlotDefinition" -> "slotDef",
    "EnumDefinition" -> "enumDef",
    "FunctionDefinition" -> "functionDef",
  )

  protected def rules(model: ScalaModel): WalkRules = new WalkRules {
    def prefix = "c"
    def params = Seq("out" -> "mutable.Growable[TaggedReference]", "sv" -> "SchemaView")
    def result = WalkResult.Effect
    def tracksSteps = false
    override def fields(c: ClassDef): Seq[Field] = c.fields.filterNot(isDerivedField)
    def leaf(v: ValueType, x: String, env: Env): Option[String] = v match {
      case ValueType.Ref(target) =>
        tags.get(target).map(tag => s"${env("out")}.addOne((ElementTypeTag.$tag, $x.value))")
          .orElse(Option.when(target == "Element" || target == "Definition") {
            s"{ val n = $x.value; ${env("sv")}.elements.get(n)" +
              s".foreachFast(ev => ${env("out")}.addOne((ElementTypeTag(ev.inner), n))) }"
          })
      case _ => None
    }
  }

  protected def instances(model: ScalaModel, walk: Walk): String =
    roots.map { (name, className, skipped) =>
      val c = classNamed(model, className)
      val body = walk.root(c, skipped.toSet).fold("()")(m => s"$m(t, out, sv)")
      s"""  val $name: ReferenceCollector[$className] = new ReferenceCollector[$className] {
         |    def collect(t: $className, out: mutable.Growable[TaggedReference])(using
         |        sv: SchemaView,
         |    ): Unit = $body
         |  }
         |""".stripMargin
    }.mkString("\n")
}

/** Writes validators of the references, URIs and CURIEs in a value of a metamodel class, at any
  * depth, as `MacroValidator.derived` in schemaview does.
  *
  * @param roots
  *   (name of the instance, metamodel class)
  */
final case class MacroValidatorDerivation(
    roots: Seq[(String, String)],
    pkg: String = "eu.neverblink.linkml.schemaview",
    objectName: String = "MetaValidators",
) extends MetaWalkDerivation(pkg, objectName) {

  protected def doc: String =
    "Validators of the references, URIs and CURIEs in metamodel values, at any depth."

  protected def imports: Seq[String] = Seq("eu.neverblink.linkml.runtime.*")

  protected def rules(model: ScalaModel): WalkRules = new WalkRules {
    def prefix = "v"
    def params = Seq("sv" -> "SchemaView", "vc" -> "ValidatorContext")
    def result = WalkResult.Combined(
      "ValidatorResult",
      "ValidatorResult.ok",
      r => s"$r.isEmpty",
      (a, b) => s"$a + $b",
      (r, step) =>
        step match {
          case Step.Field(key) =>
            s"$r.prependedPath(${ScalaGenerator.scalaStringLiteral(key + "/")})"
          case Step.Index(i) => s"""$r.prependedPath($i.toString.concat("/"))"""
          case Step.Key(k) => s"""$r.prependedPath($k.concat("/"))"""
        },
    )
    def tracksSteps = true

    private def validate(validator: String, x: String, env: Env) =
      s"MacroValidator.$validator.validate($x)(using ${env("sv")}, ${env("vc")})"

    def leaf(v: ValueType, x: String, env: Env): Option[String] = v match {
      case ValueType.Scalar(Builtin.Uri, _) => Some(validate("uriValidator", x, env))
      case ValueType.Scalar(Builtin.Curie, _) => Some(validate("curieValidator", x, env))
      case ValueType.Scalar(Builtin.UriOrCurie, _) =>
        Some(validate("uriOrCurieValidator", x, env))
      // `MacroValidator` checks only references to elements. It treats other references as strings.
      case ValueType.Ref(target) if isElement(target) =>
        Some(validate(s"referenceValidator[$target]", x, env))
      case _ => None
    }

    private def isElement(className: String): Boolean =
      className == "Element" || model.classByName.get(className).exists(
        _.ancestors.contains("Element"),
      )

    // Some slot references are scoped to the enclosing class and may refer to its attributes.
    override def enterClass(c: ClassDef, x: String, env: Env): Env =
      if (c.name == "ClassDefinition") env.updated("vc", s"${env("vc")}.withClassScope($x.name)")
      else env

    override def enterField(c: ClassDef, f: Field, env: Env): Env = {
      val vc = env("vc")
      f.key match {
        case "range" => env.updated("vc", s"$vc.asRange")
        case "returns" => env.updated("vc", s"$vc.asOptionalRange")
        case "imports" => env.updated("vc", s"$vc.asImport")
        case "unique_key_slots" | "defining_slots" | "slot_group" =>
          env.updated("vc", s"$vc.asLocalSlotRef")
        case _ => env
      }
    }

    // A missing `range` means the default range, which the schema may not allow. The macro checks
    // every `None` inside a range, but ranges hold only references, and a missing `returns` has no
    // default, so `range` is the only field to check.
    override def whenNone(c: ClassDef, f: Field, env: Env): Option[String] =
      Option.when(f.key == "range") {
        val vc = env("vc")
        s"if (!$vc.defaultRangeAllowed) " +
          s"ValidatorResult(invalidDefaultRanges = Seq(InvalidDefaultRange(\"\", $vc.fromSchema))) " +
          "else ValidatorResult.ok"
      }
  }

  protected def instances(model: ScalaModel, walk: Walk): String =
    roots.map { (name, className) =>
      val c = classNamed(model, className)
      val body = walk.root(c).fold("ValidatorResult.ok")(m => s"$m(t, sv, vc)")
      s"""  val $name: MacroValidator[$className] = new MacroValidator[$className] {
         |    def validate(t: $className)(using sv: SchemaView, vc: ValidatorContext): ValidatorResult =
         |      $body
         |  }
         |""".stripMargin
    }.mkString("\n")
}
