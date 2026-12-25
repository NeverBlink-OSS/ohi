package eu.neverblink.linkml.generator.util

/** Builds the text of a code file, four spaces per level of indentation. */
private[generator] class IndentedCode {
  private val sb = java.lang.StringBuilder()

  /** Writes [[text]] at [[level]]. The lines of a multi-line text keep their own indentation. */
  def line(level: Int, text: String): Unit =
    text.split('\n').foreach { l =>
      if l.nonEmpty then sb.append("    " * level).append(l)
      sb.append('\n')
    }

  def blank(): Unit = sb.append('\n')

  def result: String = sb.toString
}
