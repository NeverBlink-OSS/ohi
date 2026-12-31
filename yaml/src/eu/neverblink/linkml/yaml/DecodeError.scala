package eu.neverblink.linkml.yaml

import eu.neverblink.yaml.{Yaml, YamlError}

import scala.util.control.NoStackTrace

/** Failure to decode a YAML node into a metamodel type.
  *
  * @param problem
  *   What is wrong, without the place and the source.
  * @param line
  *   The line of the node in the source, from 1, or 0 if the node was not read from text. Callers
  *   use the place to report the failure structurally instead of scraping it out of the message.
  * @param column
  *   The column of the node, from 1, or 0.
  * @param width
  *   The length of a scalar node that is on one line, or 0.
  * @param expected
  *   What the node should have been.
  * @param sourceLine
  *   The line of the source with the node, or an empty string if it is not at hand.
  */
class DecodeError(
    val problem: String,
    val line: Int = 0,
    val column: Int = 0,
    val width: Int = 0,
    val expected: Option[String] = None,
    sourceLine: String = "",
) extends RuntimeException(YamlError(problem, line, column, sourceLine).getMessage),
      NoStackTrace {

  /** This error with the line of `text` that it is about in its message. */
  def withSource(text: String): DecodeError =
    DecodeError(problem, line, column, width, expected, DecodeError.lineOf(text, line))
}

object DecodeError {

  def at(problem: String, node: Yaml, expected: Option[String] = None): DecodeError =
    DecodeError(problem, node.line, node.column, node.width, expected)

  private def lineOf(text: String, line: Int): String =
    text.linesIterator.drop(line - 1).nextOption().getOrElse("")
}
