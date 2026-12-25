package millbuild

/** Runs the .NET SDK for the packages in `dotnet/` and `ohi/dotnet/`. Requires `dotnet` 10 on the
  * PATH.
  */
object DotNet {

  /** Copy builds of the shared library into the folder layout of a NuGet package, like
    * `linux-x64/native/libohi_linkml.so`.
    *
    * @param builds
    *   the platform, as in [[NativeLibArchive]], and the output of `nativelib.native.sharedLibrary`
    *   or a CI artifact of it
    * @return
    *   [[dest]], for the `NativeLibraries` property of the project
    */
  def layOutLibraries(builds: Seq[(String, os.Path)], dest: os.Path): os.Path = {
    for (platform, folder) <- builds do {
      val library = os.list(folder).find(f => Set("so", "dylib", "dll").contains(f.ext))
        .getOrElse(sys.error(s"No shared library in $folder"))
      val runtimeId =
        platform.replace("macos-", "osx-").replace("windows-", "win-").replace("x86_64", "x64")
      os.copy.into(library, dest / runtimeId / "native", createFolders = true)
    }
    dest
  }

  /** Pack the project of a NuGet package at `version`.
    *
    * @param files
    *   the README and the `src` folder with the project
    * @param dest
    *   an empty folder for the build. The package goes to `packages` in it, with its symbols.
    * @param properties
    *   more MSBuild properties
    * @return
    *   the folder with the packages
    */
  def pack(
      files: Seq[os.Path],
      version: String,
      dest: os.Path,
      env: Map[String, String],
      properties: (String, String)*,
  ): os.Path = {
    // Built from a copy, as dotnet writes next to the project
    files.foreach(f => copySources(f, dest / "sources" / f.last))
    val packages = dest / "packages"
    dotnet(
      env,
      Seq("pack", (dest / "sources" / "src").toString, "--output", packages.toString),
    )(
      (properties :+ ("Version" -> version))*,
    )
    packages
  }

  /** Run a test project, which is a program. `args` are for the xUnit runner. */
  def test(project: os.Path, env: Map[String, String], args: Seq[String] = Nil): Unit =
    dotnet(env, Seq("run", "--project", project.toString), args)()

  /** Run a copy of a test project in `dest` against a package that [[pack]] made, as a user would
    * install it.
    */
  def testPackage(
      project: os.Path,
      packages: os.Path,
      version: String,
      dest: os.Path,
      env: Map[String, String],
  ): Unit = {
    copySources(project, dest / "test")
    dotnet(env, Seq("run", "--project", (dest / "test").toString))(
      "TestedVersion" -> version,
      "RestoreAdditionalProjectSources" -> packages.toString,
      // Not the user's NuGet cache, which would keep this package under its version
      "RestorePackagesPath" -> (dest / "nuget").toString,
    )
  }

  private def copySources(from: os.Path, to: os.Path): Unit =
    if os.isFile(from) then os.copy(from, to, createFolders = true)
    else
      os.walk(from, skip = p => Set("bin", "obj").contains(p.last)).filter(os.isFile)
        .foreach(f => os.copy(f, to / f.relativeTo(from), createFolders = true))

  /** Run dotnet without leaving its build servers running. `programArgs` are for the program that
    * `dotnet run` starts.
    */
  private def dotnet(
      env: Map[String, String],
      command: Seq[String],
      programArgs: Seq[String] = Nil,
  )(properties: (String, String)*): Unit =
    os.call(
      Seq("dotnet") ++ command ++
        (properties :+ ("UseSharedCompilation" -> "false")).map((k, v) => s"-p:$k=$v") ++
        (if programArgs.isEmpty then Nil else "--" +: programArgs),
      env = env ++ Map("DOTNET_CLI_TELEMETRY_OPTOUT" -> "1", "MSBUILDDISABLENODEREUSE" -> "1"),
      stdout = os.Inherit,
      stderr = os.Inherit,
    )
}
