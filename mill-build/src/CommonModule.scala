package millbuild

import mill.*
import com.goyeau.mill.scalafix.ScalafixModule
import mill.contrib.scoverage.ScoverageModule
import mill.javalib.publish.{Developer, License, PomSettings, VersionControl}
import mill.scalalib.{PlatformScalaModule, ScalaModule}
import mill.scalalib.scalafmt.ScalafmtModule

trait CommonBuildModule
    extends ScalaModule,
      PlatformScalaModule,
      ScalafixModule,
      ScalafmtModule,
      ScoverageModule,
      CompilerStackModule {
  final def v: Version.type = Version

  /** The JDK to build and test with: 17, the oldest supported one, unless `LINKML_JDK` names
    * another.
    */
  def jvmVersion = Task.Input(Task.env.getOrElse("LINKML_JDK", "17"))

  final def scoverageVersion = "2.5.2"

  final def scalaVersion = v.scala

  /** Whether to run the Scala 3 optimizer. It makes compiling much slower, so on CI it only runs
    * for releases.
    */
  def optimize = Task.Input(
    !Task.env.contains("CI") || Task.env.get("GITHUB_REF_TYPE").contains("tag"),
  )

  def scalacOptions = Task {
    Seq("-release", "17", "-Wunused:all", "-Xcheck-macros", "-explain") ++
      Option.when(optimize())("-opt")
  }
}

trait CommonModule extends CommonBuildModule, GitVersionPublishModule {

  /** Removes Inkuire, the search by type signature, which does nothing without
    * `-Ygenerate-inkuire`. The search bar starts its worker on every page, hence the empty worker.
    */
  override def scalaDocGenerated: T[PathRef] = Task {
    val docs = Task.dest / "docs"
    os.copy(super.scalaDocGenerated().path, docs)
    os.remove(docs / "scripts" / "inkuire.js")
    os.write.over(docs / "scripts" / "inkuire-worker.js", "")
    PathRef(docs)
  }

  final def pomSettings = PomSettings(
    description =
      "A Scala 3 cross-platform library and CLI for LinkML schema validation and multi-format code generation (Scala, JSON Schema, SHACL, RDFS)",
    organization = CommonModule.organization,
    url = "https://github.com/NeverBlink-OSS/ohi",
    licenses = Seq(License.`Apache-2.0`),
    versionControl = VersionControl.github("NeverBlink-OSS", "linkml-scala"),
    Seq(
      Developer(
        id = "NeverBlink",
        name = "NeverBlink",
        url = "https://neverblink.eu",
        organization = Some("NeverBlink"),
        organizationUrl = Some("https://neverblink.eu"),
      ),
    ),
  )
}

object CommonModule {
  val organization = "eu.neverblink.linkml"
}
