package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.javagen.JavaRenamer
import eu.neverblink.linkml.generator.scala.{ScalaModel, ScalaWords}
import eu.neverblink.linkml.generator.scala.ScalaModel.{ClassDef, EnumDef, Field}

import java.util.Locale
import scala.collection.mutable

/** Names in the output of [[JavaBridgeDerivation]] for the classes of `model`. Fields have the
  * names that `JavaGenerator` gives them, except where a class gives an inherited slot another
  * alias.
  */
final class JavaBridgeRenamer(model: ScalaModel) {
  import JavaBridgeRenamer.*

  private[scaladerive] val families = FieldFamilies(model)
  private val builders: Map[String, String] = {
    // Each type is a file, so compare names ignoring case, as macOS and Windows do
    val taken = mutable.HashSet.from(model.typeNames.map(lowerCase))
    model.classes.filter(_.implName.isDefined)
      .map(c => c.name -> free(c.name.concat("Builder"), n => taken.add(lowerCase(n)))).toMap
  }
  model.classes.foreach(check)

  /** Returns the Java name of a field. An inherited field keeps its name, even if the class gives
    * it another key. If mixins give it different keys, its name comes from the Scala name.
    */
  def field(c: ClassDef, f: Field): String =
    families.declarations(c, f).map(_._2.key).distinct match {
      case Seq(key) => JavaRenamer.field(key)
      case _ => JavaRenamer.field(f.scalaName.replace("`", ""))
    }

  def getter(c: ClassDef, f: Field): String = JavaRenamer.accessor("get", field(c, f))

  def setter(c: ClassDef, f: Field): String = JavaRenamer.accessor("set", field(c, f))

  /** Returns the name of the builder of a class, such as `PersonBuilder`. */
  def builder(c: ClassDef): String = builders(c.name)

  /** Returns the names in the builder for each field of a class, in the order of its fields. */
  def builderMembers(c: ClassDef): Seq[BuilderMember] = {
    val taken = mutable.HashSet.from(reservedInBuilder)
    val names = c.fields.map(_.scalaName.replace("`", ""))
    val methods = names.map(free(_, taken.add))
    names.zip(methods).map { (name, javaName) =>
      val method = if (ScalaWords.keywords.contains(javaName)) s"`$javaName`" else javaName
      val variable = "_".concat(name)
      val add = free(JavaRenamer.accessor("add", name), taken.add)
      BuilderMember(javaName, method, add, variable, "isSet".concat(variable))
    }
  }

  /** Fails if two fields of a class have the same Java name. */
  private def check(c: ClassDef): Unit = c.fields.groupBy(field(c, _)).foreach { (name, same) =>
    if (same.sizeIs > 1)
      throw IllegalArgumentException(
        s"Slots ${same.map(f => s"'${f.key}'").mkString(" and ")} of class '${c.linkmlName}' " +
          s"both map to the Java name '$name'. Rename or alias one of them to generate Java.",
      )
  }
}

object JavaBridgeRenamer {

  /** Returns the package of the Java classes for the Scala classes in the package `pkg`. */
  def packageName(pkg: String): String = pkg.concat(".javaapi")

  /** Returns the name of the Java class or interface for a Scala class or enum. */
  def typeName(scalaName: String): String = JavaRenamer.unreserved(scalaName)

  /** Returns the name of the class that wraps values of the case class `impl` of `c`. */
  def wrapper(c: ClassDef, impl: String): String = typeName(if (c.isTrait) impl else c.name)

  /** Returns the names of the constants of an enum, in the order of its cases. */
  def constants(e: EnumDef): Seq[String] = {
    val taken = mutable.HashSet.empty[String]
    e.cases.map { (_, text) =>
      free(JavaRenamer.constant(text), taken.add)
    }
  }

  /** Returns the path of a generated file, relative to the directory of the Scala classes. */
  def path(pkg: String, name: String): String = {
    val javaPackage = packageName(pkg)
    s"${javaPackage.drop(javaPackage.lastIndexOf('.') + 1)}/$name.scala"
  }

  /** The names for one field of a class.
    *
    * @param javaName
    *   the name of the setter in Java
    * @param method
    *   the same name in Scala, with backticks if it needs them
    * @param add
    *   the builder method that adds one value to a list or map
    * @param variable
    *   the builder's private variable
    * @param isSet
    *   the builder's private variable for whether the field is set
    */
  final case class BuilderMember(
      javaName: String,
      method: String,
      add: String,
      variable: String,
      isSet: String,
  )

  /** Names that a setter of a builder can't have: Java keywords, the methods of `Object` and the
    * builder's own methods.
    */
  private val reservedInBuilder: Set[String] = JavaRenamer.keywords ++ Set(
    "build",
    "buildWrapped",
    "clone",
    "create",
    "equals",
    "finalize",
    "from",
    "getClass",
    "hashCode",
    "notify",
    "notifyAll",
    "toString",
    "wait",
  )

  private def lowerCase(name: String): String = name.toLowerCase(Locale.ROOT)

  /** Returns `name` with underscores at the end until `claim` accepts it. */
  private def free(name: String, claim: String => Boolean): String = {
    var result = name
    while (!claim(result)) result = result.concat("_")
    result
  }
}
