package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.rdf.LanguageLiteral
import eu.neverblink.linkml.runtime.SchemaConversionException

/** RDF literals in a language from the schema: its `in_language`, or a key of a multilingual text.
  */
object LanguageTags {

  /** `value` as a literal in `language`.
    *
    * @throws SchemaConversionException
    *   if `language` isn't a language tag that RDF allows, such as `en` or `en-GB`
    */
  def literal(value: String, language: String): LanguageLiteral =
    if LanguageLiteral.isLanguageTag(language) then LanguageLiteral(value, language)
    else
      throw SchemaConversionException(
        s"Invalid language tag '$language'. A language tag is letters, followed by parts of " +
          "letters and digits that each start with -, such as en or en-GB",
      )
}
