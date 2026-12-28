package eu.neverblink.linkml.generator.ossie.expression

import eu.neverblink.linkml.generator.util.SourceName

/** A name as it appears in an Ossie expression: a concept on a concept-level expression or the role
  * in a relationship constraint.
  */
private[ossie] opaque type Ref = String

private[ossie] object Ref {
  def apply(name: SourceName): Ref = name.verbatim

  /** What a name may start with. */
  def isStart(c: Char): Boolean = (c.isLetter && c < 128) || c == '_'

  /** What a name may continue with. */
  def isPart(c: Char): Boolean = isStart(c) || (c >= '0' && c <= '9')

  /** The name for use in an expression: bare if possible, otherwise in double quotes with any quote
    * inside doubled, as in ANSI SQL.
    */
  def quoted(source: SourceName): String = {
    val name = source.verbatim
    if name.nonEmpty && isStart(name.head) && name.forall(isPart) then name
    else "\"" + name.replace("\"", "\"\"") + "\""
  }

  extension (r: Ref) {
    def name: String = r

    /** See [[quoted]]. */
    def written: String = quoted(SourceName(r))
  }
}
