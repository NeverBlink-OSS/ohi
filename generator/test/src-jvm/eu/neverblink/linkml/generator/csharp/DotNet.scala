package eu.neverblink.linkml.generator.csharp

import eu.neverblink.linkml.tests.TestEnvironment

/** Runs `dotnet` from the .NET SDK, whose path is in `LINKML_DOTNET`. */
object DotNet {
  private lazy val dotnet: String = sys.env.get("LINKML_DOTNET").filter(_.nonEmpty).getOrElse(
    TestEnvironment.missing("LINKML_DOTNET is not set. Install the .NET 10 SDK."),
  )

  private val project: String =
    """<Project Sdk="Microsoft.NET.Sdk">
      |  <PropertyGroup>
      |    <OutputType>Exe</OutputType>
      |    <TargetFramework>net10.0</TargetFramework>
      |    <Nullable>enable</Nullable>
      |    <TreatWarningsAsErrors>true</TreatWarningsAsErrors>
      |    <InvariantGlobalization>true</InvariantGlobalization>
      |  </PropertyGroup>
      |</Project>
      |""".stripMargin

  /** Builds all C# files under `dir` into a program, with warnings as errors. Returns the
    * compiler's messages on failure.
    */
  def build(dir: os.Path): Option[String] = {
    os.write.over(dir / "Test.csproj", project)
    // Without build servers, which would keep running after the tests
    val result = os.call(
      Seq(dotnet, "build", "--nologo", "-v", "quiet", "-nodeReuse:false") ++
        Seq("-p:UseSharedCompilation=false", "-o", (dir / "bin").toString),
      cwd = dir,
      env = environment,
      check = false,
      mergeErrIntoOut = true,
    )
    Option.when(result.exitCode != 0)(result.out.text())
  }

  /** Runs the program that [[build]] made, with `input` as its input, and returns its output. */
  def run(dir: os.Path, input: String): String =
    os.call((dotnet, dir / "bin" / "Test.dll"), cwd = dir, env = environment, stdin = input)
      .out.text()

  private def environment: Map[String, String] =
    Map("DOTNET_CLI_TELEMETRY_OPTOUT" -> "1", "DOTNET_NOLOGO" -> "1")
}
