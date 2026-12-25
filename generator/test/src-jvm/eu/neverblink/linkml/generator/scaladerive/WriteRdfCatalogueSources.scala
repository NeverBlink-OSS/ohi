package eu.neverblink.linkml.generator.scaladerive

import eu.neverblink.linkml.generator.scala.ScalaGenerator.scalaStringLiteral as lit

/** Writes the catalogue's generated classes and RDF codecs, with test cases, as Scala sources for
  * the catalogue tests of the `rdf.codec` module, which run them on the JVM, Scala.js and Scala
  * Native. Mill runs it to make the sources of those tests.
  *
  * Each case has the Turtle of an instance and, for a valid one, the Turtle that the codec writes
  * on the JVM, which [[RdfCodecSpec]] checks with RDF4J. An invalid instance is in the cases if the
  * codecs must reject it.
  *
  * Usage: `WriteRdfCatalogueSources <output directory>`
  */
object WriteRdfCatalogueSources {
  import RdfCatalogue.*

  def main(args: Array[String]): Unit = {
    val out = os.Path(args(0), os.pwd)
    os.remove.all(out)
    val cases = for
      m <- models
      if m.problem.isEmpty
      d = driverOf(m)
      (instance, valid) <- m.entry.validInstances.distinct.map(_ -> true) ++
        m.entry.invalidInstances.distinct.map(_ -> false)
      turtle <- instance.turtle
      if valid || !RdfCodecSpec.unchecked.contains((m.entry.name, instance.name))
    yield {
      val written = if (valid) s"Some(${lit(d.encode(d.decode(turtle)))})" else "None"
      s"    Case(${lit(m.entry.name)}, ${lit(instance.name)}, ${lit(turtle)}, $written, " +
        s"${m.pkg}.${m.codecs}.rootCodec),\n"
    }
    models.filter(_.problem.isEmpty).foreach { m =>
      m.sources.foreach((file, text) =>
        os.write(out / os.SubPath(m.pkg.replace('.', '/')) / file, text, createFolders = true),
      )
    }
    os.write(
      out / "generated" / "rdf" / "CatalogueCases.scala",
      s"""package generated.rdf
         |
         |import eu.neverblink.linkml.rdf.codec.RdfCodec
         |
         |/** An instance of the catalogue.
         |  *
         |  * @param written
         |  *   for a valid instance, the Turtle that the codec writes on the JVM; None for an invalid
         |  *   one, which the codec must reject
         |  */
         |final case class Case[A](
         |    model: String,
         |    instance: String,
         |    turtle: String,
         |    written: Option[String],
         |    codec: RdfCodec[A],
         |)
         |
         |object CatalogueCases {
         |  val base = ${lit(Base)}
         |
         |  lazy val all: Seq[Case[?]] = Seq(
         |${cases.mkString}  )
         |}
         |""".stripMargin,
      createFolders = true,
    )
    println(s"Wrote ${cases.size} cases to $out")
  }
}
