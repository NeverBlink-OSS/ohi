package eu.neverblink.linkml.generator

import eu.neverblink.linkml.tests.TestEnvironment

import java.nio.charset.StandardCharsets.UTF_8
import java.util.zip.GZIPInputStream

/** Folders of linkml-benchmark-schemas with one entry per folder, which Mill passes to the tests in
  * environment variables.
  *
  * @param folders
  *   The folders, for the message about a missing corpus, such as "`owl` and `rdfs` folders"
  * @param file
  *   The file of each entry, such as `main.nt.gz`
  * @param variables
  *   The environment variables with the folders
  */
final class BenchmarkCorpus(folders: String, file: String, variables: String*) {

  private val roots: Seq[os.Path] =
    variables.flatMap(v => Option(System.getenv(v)).filter(_.nonEmpty).map(os.Path(_, os.pwd)))

  /** The file of the entry, in the first folder that has it. */
  def fileOf(name: String): Option[os.Path] = roots.map(_ / name / file).find(os.exists)

  /** The text of the entry's file, unzipped if it is gzipped. Cancels the test if the corpus is
    * missing, and fails it in CI.
    */
  def text(name: String): String = {
    val path = fileOf(name).getOrElse(
      TestEnvironment.missing(
        s"$name is missing. Set ${variables.mkString(" and ")} to the $folders of " +
          "linkml-benchmark-schemas",
      ),
    )
    if path.ext == "gz" then {
      val in = GZIPInputStream(os.read.inputStream(path))
      try String(in.readAllBytes(), UTF_8)
      finally in.close()
    } else os.read(path)
  }
}
