package millbuild

import java.security.{DigestInputStream, MessageDigest}
import java.util.HexFormat
import java.util.zip.GZIPOutputStream

/** The released Go module, which includes the compressed library of each platform.
  *
  * Go gets a module from a Git repository and runs none of its code to install it, so the module
  * can't download the library later. For each platform there is a Go file that embeds the library,
  * which Go only compiles for that platform.
  */
object GoModule {

  /** The platforms of a release, as in the names of the archives. */
  val platforms: Seq[String] = Seq("linux", "macos", "windows").flatMap(os =>
    Seq("x86_64", "arm64").map(arch => s"$os-$arch"),
  )

  /** Lay out the module in `dest`.
    *
    * @param sources
    *   the files of the module from `go/`
    * @param archives
    *   the release archives of the library to embed, made by [[NativeLibArchive.pack]]
    */
  def layOut(
      dest: os.Path,
      sources: Seq[os.Path],
      license: os.Path,
      archives: Seq[os.Path],
      work: os.Path,
  ): Unit = {
    sources.foreach(f => os.copy(f, dest / f.last, createFolders = true))
    os.copy(license, dest / "LICENSE")
    archives.foreach(embed(dest, _, work))
  }

  /** Run the tests of the Go bindings on a copy of a module in `work`, with its embedded library.
    * Needs Go.
    *
    * @param tests
    *   the test files from `go/`
    * @param repository
    *   this repository, which has the schemas that the tests use
    */
  def test(
      module: os.Path,
      tests: Seq[os.Path],
      repository: os.Path,
      work: os.Path,
      env: Map[String, String],
      args: Seq[String] = Nil,
  ): Unit = {
    os.copy(module, work)
    tests.foreach(f => os.copy(f, work / f.last))
    // Without cgo, as when Go compiles for another platform
    val goEnv = env ++ Map(
      "CGO_ENABLED" -> "0",
      "LINKML_SCALA_LIB" -> null,
      "LINKML_SCALA_REPO" -> repository.toString,
    )
    run(work, goEnv, Seq("go", "vet", "."))
    // The key of Go's test cache doesn't have the schemas of the repository
    run(work, goEnv, Seq("go", "test", "-count=1", ".") ++ args)
  }

  /** Commit a module to `linkml/` in `checkout`, and push it with the tag `linkml/v<version>`. Does
    * nothing if the remote has the tag.
    */
  def publish(
      module: os.Path,
      checkout: os.Path,
      version: String,
      env: Map[String, String],
  ): Unit = {
    val tag = s"linkml/v$version"
    val existing = os.call(("git", "ls-remote", "origin", s"refs/tags/$tag"), cwd = checkout, env = env)
    if existing.out.trim().nonEmpty then println(s"$tag is already published")
    else {
      os.remove.all(checkout / "linkml")
      os.copy(module, checkout / "linkml")
      def git(args: String*): Unit = run(checkout, env, "git" +: args)
      git("add", "linkml")
      git("commit", "--quiet", "-m", s"linkml v$version")
      git("tag", tag)
      git("push", "--atomic", "origin", "HEAD", tag)
    }
  }

  private def run(cwd: os.Path, env: Map[String, String], command: Seq[String]): Unit = {
    os.call(command, cwd = cwd, env = env, stdout = os.Inherit, stderr = os.Inherit)
    ()
  }

  private def embed(dest: os.Path, archive: os.Path, work: os.Path): Unit = {
    val (os_, arch) = archive.last match {
      case s"ohi-linkml-lib-$os-$arch.$_" => (goOs(os), goArch(arch))
      case other => sys.error(s"$other is not a release archive of the library")
    }
    val prefix = NativeLibArchive.unpack(archive, work / archive.last)
    val library = NativeLibArchive.library(prefix)
    // Go only compiles a file with this ending for the platform
    val name = s"embed_${os_}_$arch"
    val sha256 = compress(library, dest / s"$name.gz")
    os.write(
      dest / s"$name.go",
      s"""//go:build !ohi_linkml_cgo
         |
         |package linkml
         |
         |import _ "embed"
         |
         |//go:embed $name.gz
         |var embeddedGzip []byte
         |
         |func init() {
         |	embeddedLibrary.gzip = embeddedGzip
         |	embeddedLibrary.sha256 = "$sha256"
         |}
         |""".stripMargin,
    )
  }

  private def goOs(os: String): String = if os == "macos" then "darwin" else os

  private def goArch(arch: String): String = if arch == "x86_64" then "amd64" else arch

  /** Compress a file with gzip. Returns the SHA-256 of the uncompressed file. */
  private def compress(file: os.Path, to: os.Path): String = {
    val digest = MessageDigest.getInstance("SHA-256")
    val in = DigestInputStream(os.read.inputStream(file), digest)
    try {
      val out = new GZIPOutputStream(os.write.outputStream(to)) {
        `def`.setLevel(9)
      }
      try in.transferTo(out)
      finally out.close()
    } finally in.close()
    HexFormat.of().formatHex(digest.digest())
  }
}
