package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.Case

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** Turns names from other formats, in any script, into names for LinkML elements. [[Case.base]]
  * alone drops every non-ASCII character, so names could become empty or clash.
  */
private[generator] object SourceNames {

  /** The name with each non-ASCII character as `u` and its UTF-16 code, as in Java's `\uXXXX`: `重量`
    * becomes `u91cdu91cf`. Typographic spaces and punctuation become `_`. A name without any
    * letters or digits, such as `+`, has all of its characters encoded.
    *
    * The codes have a fixed length, so different letters never give the same name. The result
    * depends on nothing but the name.
    */
  def encode(name: String): String =
    if name.forall(c => c < 0x80) && name.exists(Case.isAlphanumeric) then name
    else {
      val sb = java.lang.StringBuilder(name.length * 5)
      name.foreach(c =>
        if c < 0x80 then sb.append(c)
        else if isSeparator(c) then sb.append('_')
        else appendCode(sb, c),
      )
      if !name.exists(c => Case.isAlphanumeric(c) || (c >= 0x80 && !isSeparator(c))) then {
        sb.setLength(0)
        name.foreach(appendCode(sb, _))
      }
      sb.toString
    }

  /** Whether [[encode]] changes the name, so that it can't be told from the element's name. */
  def isEncoded(name: String): Boolean = encode(name) != name

  /** [[Case.base]] of the encoded name. Empty only for an empty name. */
  def base(name: String): String = Case.base(encode(name))

  /** The encoded name in PascalCase. */
  def pascal(name: String): String = Case.baseToPascal(base(name))

  /** The name as words for people to read: `acted in` for `actedIn`, and `重量` as it is. */
  def words(name: String): String =
    if isEncoded(name) then name else Case.base(name).replace('_', ' ')

  /** The alias, if it is a name that [[encode]] changes. Importers keep such names in `alias`, and
    * generators write them back.
    */
  def original(alias: Option[String]): Option[String] = alias.filter(isEncoded)

  /** [[original]] by element name, without those that several elements share. */
  def originals(aliases: Iterable[(String, Option[String])]): Map[String, String] =
    aliases.flatMap((name, alias) => original(alias).map(name -> _))
      .groupBy(_._2).values.filter(_.sizeIs == 1).map(_.head).toMap

  /** Permissible values by text. A value that [[encode]] changes is kept in `alias`. */
  def permissibleValues(values: Seq[String]): Map[String, PermissibleValue] = {
    val names = UniqueNames()
    values.foreach(v => if !isEncoded(v) then names.reserve(v))
    VectorMap.from(values.distinct.map { v =>
      val text = if isEncoded(v) then names(encode(v)) else v
      text -> PermissibleValue(text = text, alias = Option.when(text != v)(v))
    })
  }

  // Fixed ranges, as the Unicode version of `Character` depends on the platform
  private def isSeparator(c: Char): Boolean =
    c <= 0xa0 || (c >= 0x2000 && c <= 0x206f) || c == 0x3000

  private def appendCode(sb: java.lang.StringBuilder, c: Char): Unit = {
    val hex = Integer.toHexString(c)
    sb.append('u')
    var i = hex.length
    while i < 4 do {
      sb.append('0')
      i += 1
    }
    sb.append(hex)
  }
}

/** Hands out names that differ in their base names, as generators need. Adds a number to a name
  * that is taken.
  */
private[generator] final class UniqueNames {
  private val taken = mutable.HashSet.empty[String]

  /** Takes a name, whether or not it is free. */
  def reserve(name: String): Unit = taken.addOne(Case.base(name))

  def apply(wanted: String): String =
    Iterator.from(1).map(n => if n == 1 then wanted else s"${wanted}_$n")
      .find(n => taken.add(Case.base(n))).get
}
