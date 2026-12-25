package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.generator.go.GoRenamer
import eu.neverblink.linkml.generator.javagen.JavaRenamer
import eu.neverblink.linkml.generator.kotlin.KotlinRenamer
import eu.neverblink.linkml.generator.scala.ScalaWords
import eu.neverblink.linkml.schemaview.{Case, SchemaView}

import java.util.Locale

/** Check of the `package` option of the Scala, Java, Kotlin and Go generators. */
object PackageName {

  /** The language of the generated code.
    *
    * @param backticks
    *   whether a part may be any text in backticks, such as `` `type` ``
    * @param dots
    *   whether a name can have several parts, separated by dots
    */
  enum Language(val keywords: Set[String], val backticks: Boolean, val dots: Boolean = true) {
    case Scala extends Language(ScalaWords.keywords, true)
    case Java extends Language(JavaRenamer.keywords, false)
    case Kotlin extends Language(KotlinRenamer.keywords, true)
    case Go extends Language(GoRenamer.keywords, false, dots = false)
  }

  /** Returns the package for a schema when the option isn't set: the schema's name, or `model` if
    * that isn't a valid package name.
    */
  def ofSchema(sv: SchemaView, language: Language): String = {
    val name =
      sv.root.name.toLowerCase(Locale.ROOT).filter(c => Case.isAlphaLower(c) || Case.isNumeric(c))
    if name.isEmpty || !Case.isAlphaLower(name.head) || language.keywords(name) then "model"
    else name
  }

  /** Fails unless [[name]] is identifiers separated by dots, none of them a keyword. In a language
    * without dots, it must be one identifier.
    *
    * @throws IllegalArgumentException
    *   if the name is not a valid package name
    */
  def check(name: String, language: Language): Unit = {
    def fail(reason: String): Nothing =
      throw new IllegalArgumentException(s"Invalid $language package name '$name': $reason")
    if name.isEmpty then fail("it is empty.")
    if !language.dots && name.contains('.') then fail("it can't contain dots.")
    name.split("\\.", -1).foreach { part =>
      val quoted = language.backticks && part.length > 2 && part.head == '`' && part.last == '`'
      if part.isEmpty then fail("parts between dots can't be empty.")
      else if quoted then {
        if part.view.slice(1, part.length - 1).exists(c => c == '`' || c == '\n' || c == '\r') then
          fail(s"$part can't contain backticks or line breaks.")
      } else if language.keywords(part) || part == "_" then
        fail(
          if language.backticks then
            s"'$part' is a $language keyword. Write it in backticks: `$part`."
          else s"'$part' is a $language keyword.",
        )
      else {
        val c = part.head
        if !(Character.isLetter(c) || c == '_') ||
          !part.forall(c => Character.isLetterOrDigit(c) || c == '_')
        then
          fail(s"'$part' must start with a letter or '_' and contain only letters, digits and '_'.")
      }
    }
  }
}
