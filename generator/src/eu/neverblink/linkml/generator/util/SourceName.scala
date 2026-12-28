package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.metamodel.PermissibleValue
import eu.neverblink.linkml.schemaview.{BaseName, Case, ClassName, ElementName}
import eu.neverblink.linkml.yaml.LinkmlYamlCodec

import scala.collection.immutable.VectorMap
import scala.collection.mutable

/** A name in another format, in any script. Not a String, so that it can't be used as an element
  * name or go to [[Case.base]], which removes symbols and non-ASCII characters.
  */
opaque type SourceName = String

object SourceName {
  def apply(name: String): SourceName = name

  given Ordering[SourceName] = Ordering.String

  private[generator] val stringCodec: LinkmlYamlCodec[String] = LinkmlYamlCodec.derived

  /** For this type and its subtypes, which are all strings at runtime. */
  private[generator] def codec[N <: SourceName]: LinkmlYamlCodec[N] =
    stringCodec.asInstanceOf[LinkmlYamlCodec[N]]

  given LinkmlYamlCodec[SourceName] = codec

  extension (name: SourceName) {

    /** The name as it is in the source. */
    def verbatim: String = name

    /** Replaces non-ASCII characters and the symbols `#$%&*+<=>@` with `u` and their UTF-16 code:
      * `重量` becomes `u91cdu91cf`, `C++` becomes `Cu002bu002b`. Replaces typographic spaces and
      * punctuation with `_`. Encodes all characters of a name without letters or digits, such as
      * `-`.
      *
      * The codes have a fixed length. Otherwise `ሴ5` and `𒍅` would both become `u12345`.
      */
    def encoded: ElementName = ElementName(encode(name))

    /** Whether [[encoded]] differs from the name. */
    def isEncoded: Boolean = encode(name) != name

    /** [[Case.base]] of the encoded name. Empty only for an empty name. */
    def base: BaseName = Case.base(encode(name))

    /** The encoded name in PascalCase. */
    def className: ClassName = ClassName.from(name.base)

    /** The name as readable words: `acted in` for `actedIn`. Doesn't change encoded names. */
    def words: String = if name.isEncoded then name else Case.base(name).replace('_', ' ')
  }

  /** The alias, if [[encoded]] changes it. Importers keep the original name there. */
  def original(alias: Option[String]): Option[SourceName] = alias.filter(_.isEncoded)

  /** [[original]] by element name. Leaves out aliases that several elements share. */
  def originals[N <: ElementName](
      aliases: Iterable[(N, Option[String])],
  ): Map[N, SourceName] =
    aliases.flatMap((name, alias) => original(alias).map(name -> _))
      .groupBy(_._2).values.filter(_.sizeIs == 1).map(_.head).toMap

  /** Permissible values by text. Encoded values keep the original in `alias`. */
  def permissibleValues(values: Seq[String]): Map[String, PermissibleValue] = {
    val names = UniqueNames()
    values.foreach(v => if !v.isEncoded then names.reserve(ElementName(v)))
    VectorMap.from(values.distinct.map { v =>
      val text = if v.isEncoded then names(v.encoded) else v
      text -> PermissibleValue(text = text, alias = Option.when(text != v)(v))
    })
  }

  private def encode(name: String): String =
    if name.forall(c => c < 0x80 && !isSymbol(c)) && name.exists(Case.isAlphanumeric) then name
    else {
      val sb = java.lang.StringBuilder(name.length * 5)
      name.foreach(c =>
        if isSymbol(c) then appendCode(sb, c)
        else if c < 0x80 then sb.append(c)
        else if isSeparator(c) then sb.append('_')
        else appendCode(sb, c),
      )
      if !name.exists(c => Case.isAlphanumeric(c) || (c >= 0x80 && !isSeparator(c))) then {
        sb.setLength(0)
        name.foreach(appendCode(sb, _))
      }
      sb.toString
    }

  /** ASCII symbols to encode. [[Case.base]] treats the other ones as separators. */
  private def isSymbol(c: Char): Boolean = "#$%&*+<=>@".indexOf(c) >= 0

  // `Character` has a different Unicode version on each platform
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

/** Makes names with unique base names, by adding a number to a name that is taken. */
private[generator] final class UniqueNames {
  private val taken = mutable.HashSet.empty[BaseName]

  /** Marks a name as taken. */
  def reserve(name: ElementName): Unit = taken.addOne(Case.base(name))

  // The cast is safe, as all element names are strings at runtime
  def apply[N <: ElementName](wanted: N): N =
    Iterator.from(1).map(n => if n == 1 then wanted else s"${wanted}_$n".asInstanceOf[N])
      .find(n => taken.add(Case.base(n))).get
}
