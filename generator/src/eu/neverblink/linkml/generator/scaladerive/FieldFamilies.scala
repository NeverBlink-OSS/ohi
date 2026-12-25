package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaModel
import eu.neverblink.linkml.generator.scala.ScalaModel.{ClassDef, Field}

import scala.collection.mutable

/** Groups the fields of the classes of `model` that override or implement each other. A Java getter
  * and setter need the same name and type in all of these classes.
  */
private final class FieldFamilies(model: ScalaModel) {
  private type Key = (String, String)

  // Links a field to another field of its family. Following the links from any field of a family
  // ends at the same field.
  private val links = mutable.HashMap.empty[Key, Key]
  private val declared = mutable.ArrayBuffer.empty[(ClassDef, Field)]
  for {
    c <- model.classes
    f <- c.fields
  } {
    val inherited =
      c.parents.filter(p => model.classByName(p).fields.exists(_.scalaName == f.scalaName))
    if (inherited.isEmpty) declared += c -> f
    inherited.foreach { p =>
      val (own, parent) = (last(key(c, f)), last((p, f.scalaName)))
      if (own != parent) links.put(own, parent)
    }
  }
  private val families = declared.toSeq.groupBy((c, f) => last(key(c, f)))

  private def key(c: ClassDef, f: Field): Key = (c.name, f.scalaName)

  private def last(key: Key): Key = links.get(key).fold(key)(last)

  /** Returns the fields of a family that don't override another one, with their classes. There is
    * more than one if a class gets the same field from several mixins.
    */
  def declarations(c: ClassDef, f: Field): Seq[(ClassDef, Field)] = families(last(key(c, f)))
}
