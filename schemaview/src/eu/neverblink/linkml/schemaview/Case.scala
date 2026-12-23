package eu.neverblink.linkml.schemaview

import java.util.Locale
import java.lang

object Case {
  def isAlphaUpper(c: Char): Boolean = c >= 'A' && c <= 'Z'
  def isAlphaLower(c: Char): Boolean = c >= 'a' && c <= 'z'
  def isNumeric(c: Char): Boolean = c >= '0' && c <= '9'
  def isAlphanumeric(c: Char): Boolean = isAlphaUpper(c) || isAlphaLower(c) || isNumeric(c)
  def isStandard(c: Char): Boolean = isAlphanumeric(c) || c == '_'
  def isAllowedAscii(c: Char): Boolean = c >= ' ' && c <= '~'

  /** Transform the user provided element name into a base name, which is a strict variant of
    * snake_case, and can be converted 1-to-1 to specific framework naming conventions. Base names
    * are ASCII lowercase alphanumeric, with words separated using underscores.
    *
    *   - ASCII non-alphanumeric characters are treated as separators,
    *   - Non-ASCII characters are treated as separators,
    *   - Leading separators are stripped,
    *   - Repeated separators are folded to one; any separator character chain becomes a single
    *     underscore:
    *     - `arrow->cased` becomes `arrow_cased`;
    *   - CapitalCased names are additionally separated based on the change in casing (both rising
    *     and falling edge):
    *     - `PascalCase` becomes `pascal_case`,
    *     - `HTTPRequest` becomes `http_request`,
    *     - `requestHTTPHeader` becomes `request_http_header`,
    *     - `SCREAMING_SNAKE` becomes `screaming_snake`,
    *     - `VoIP_MODE` becomes `vo_ip_mode`;
    *   - Letters and digits next to each other are one word: `neo4j` stays `neo4j`, `Int32Array`
    *     becomes `int32_array`, `HTTP2Server` becomes `http2_server`;
    *   - A word of only digits joins the word before it if that ends in a letter: `line_1` becomes
    *     `line1`, `CWE_440` becomes `cwe440`, but `x86_64` stays `x86_64`.
    * @note
    *   The conversion from user-provided names to `base` itself is NOT 1-to-1.
    */
  def base(input: String): BaseName = BaseName.unchecked(toBase(input))

  private def toBase(input: String): String = {
    val sb = lang.StringBuilder(input.length * 2)
    // whether the last character we pushed was a separator
    var separated = true
    var i = 0
    while (i < input.length) {
      val c = input.charAt(i)
      if isAlphaUpper(c) then {
        // A-Z

        // Falling edge split:
        // prepend '_' before this char if next is lowercase
        if !separated && (i < input.length - 1) then {
          val next = input.charAt(i + 1)
          if isAlphaLower(next) then {
            sb.append('_')
          }
        }

        sb.append(c.toLower)
        separated = false

      } else if isAlphaLower(c) then {
        // a-z

        sb.append(c)
        separated = false

        // lookahead for capitals (rising edge split)
        if i < input.length - 1 then {
          val next = input.charAt(i + 1)
          if isAlphaUpper(next) then {
            sb.append('_')
            separated = true
          }
        }

      } else if isNumeric(c) then {
        // 0-9

        // drop the separator before a number word if the word before ends in a letter
        if separated && sb.length() >= 2 && isAlphaLower(sb.charAt(sb.length() - 2))
          && isNumberWord(input, i)
        then sb.setLength(sb.length() - 1)

        sb.append(c)
        separated = false
      } else if !separated then {
        // we haven't separated the word and hit a non-alphanumeric character, emit the separator
        sb.append('_')
        separated = true
      }
      i += 1
    }
    if sb.length() != 0 && separated then sb.substring(0, sb.length() - 1)
    else sb.toString
  }

  /** Whether the digits from `start` make a whole word in [[base]]. */
  private def isNumberWord(input: String, start: Int): Boolean = {
    var end = start
    while end < input.length && isNumeric(input.charAt(end)) do end += 1
    end == input.length
    || !isAlphanumeric(input.charAt(end))
    || isAlphaUpper(input.charAt(end)) && end < input.length - 1
    && isAlphaLower(input.charAt(end + 1))
  }

  /** Convert a base_name to a SCREAMING_SNAKE name. Can be converted back using [[base]] or
    * `toLowerCase`.
    */
  def baseToScreamingSnake(input: BaseName): String =
    input.toUpperCase(Locale.ROOT)

  /** Convert a base_name to a PascalCase name. Outputs a LinkML variant of PascalCase that can be
    * round-tripped back to the base form via [[base]].
    *
    * Will output underscores as a fallback when:
    *   - a word starts with a digit: `my1_1_mapping` -> `My1_1Mapping` instead of `My11Mapping`
    *   - single-letter words would be merged into the word before: `a_b_c` becomes `A_B_C` instead
    *     of `ABC` (interpreted back as `abc`), `x1_y` becomes `X1_Y` instead of `X1Y`
    */
  def baseToPascal(input: BaseName): String =
    baseToCapital(input, true)

  /** Convert a base_name to a camelCase name. Outputs a LinkML variant of camelCase that can be
    * round-tripped back to the base form via [[base]].
    *
    * Will output underscores as a fallback when:
    *   - a word starts with a digit: `my1_1_mapping` -> `my1_1Mapping` instead of `my11Mapping`
    *   - single-letter words would be merged into the word before: `a_b_c` becomes `aB_C` instead
    *     of `aBC` (interpreted back as `a_bc`), `x1_y` becomes `x1_Y` instead of `x1Y`
    */
  def baseToCamel(input: BaseName): String =
    baseToCapital(input, false)

  private def baseToCapital(input: BaseName, pascal: Boolean): String = {
    val sb = lang.StringBuilder(input.length)
    var capitalize = pascal
    for i <- 0 until input.length do {
      val c = input.charAt(i)
      if capitalize then {
        val numeric = isNumeric(c)

        if i < 2 then ()
        else if numeric then sb.append('_')
        else if !isAlphaLower(sb.charAt(sb.length() - 1))
          && (
            i == input.length - 1
              || input.charAt(i + 1) == '_'
              || isNumeric(input.charAt(i + 1))
          )
        then sb.append('_')
        sb.append(c.toUpper)
        capitalize = false
      } else if c == '_' then capitalize = true
      else sb.append(c)
    }

    sb.toString
  }
}
