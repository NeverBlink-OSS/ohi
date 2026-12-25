package example.edge

/** The functions of the edge schema. */
object EdgeImpl extends EdgeFunctions {
  private var pings = 0

  def lastPing(): Int = pings

  def ping(): Unit = pings += 1

  def reset(items: Seq[String], union: Option[FloatOrString]): Unit = pings = 0

  def partSize(
      animal: Option[Animal],
      numbered: Map[String, Numbered],
      part: Option[PartImpl],
      shape: Option[Shape],
  ): Int = part.flatMap(_.size).getOrElse(0)
}
