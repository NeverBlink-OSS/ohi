package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.generator.csharp.CSharpRenamer
import eu.neverblink.linkml.generator.javagen.JavaRenamer
import eu.neverblink.linkml.generator.kotlin.KotlinRenamer
import eu.neverblink.linkml.generator.scala.ScalaWords

/** Check of the `package` option of the Scala, Java and Kotlin generators, and of the `namespace`
  * option of the C# generator.
  */
object PackageName {

  /** The language of the generated code.
    *
    * @param backticks
    *   whether a part may be any text in backticks, such as `` `type` ``
    * @param noun
    *   what the language calls such a name
    */
  enum Language(
      val title: String,
      val keywords: Set[String],
      val backticks: Boolean,
      val noun: String = "package name",
  ) {
    case Scala extends Language("Scala", ScalaWords.keywords, true)
    case Java extends Language("Java", JavaRenamer.keywords, false)
    case Kotlin extends Language("Kotlin", KotlinRenamer.keywords, true)
    case CSharp extends Language("C#", CSharpRenamer.keywords, false, "namespace")
  }

  /** Fails unless [[name]] is identifiers separated by dots, none of them a keyword.
    *
    * @throws IllegalArgumentException
    *   if the name is not a valid package name
    */
  def check(name: String, language: Language): Unit = {
    def fail(reason: String): Nothing =
      throw new IllegalArgumentException(
        s"Invalid ${language.title} ${language.noun} '$name': $reason",
      )
    if name.isEmpty then fail("it is empty.")
    name.split("\\.", -1).foreach { part =>
      val quoted = language.backticks && part.length > 2 && part.head == '`' && part.last == '`'
      if part.isEmpty then fail("parts between dots can't be empty.")
      else if quoted then {
        if part.view.slice(1, part.length - 1).exists(c => c == '`' || c == '\n' || c == '\r') then
          fail(s"$part can't contain backticks or line breaks.")
      } else if language.keywords(part) || part == "_" then
        fail(
          if language.backticks then
            s"'$part' is a ${language.title} keyword. Write it in backticks: `$part`."
          else s"'$part' is a ${language.title} keyword.",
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
