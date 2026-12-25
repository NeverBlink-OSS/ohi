package millbuild

import java.util.zip.{ZipEntry, ZipInputStream, ZipOutputStream}

/** The release archive of the shared library, in the layout that C, C++ and Rust users expect:
  *
  * {{{
  * libohi-linkml-<version>-<platform>/
  *   include/ohi_linkml.h the C header
  *   lib/libohi_linkml.*  (bin/ for the Windows DLL, as is usual there)
  *   ohi-linkml.pc        pkg-config, so `pkg-config --cflags --libs ohi-linkml` works
  *   LICENSE
  *   README.md
  * }}}
  *
  * That is what `make install` and `cmake --install` produce, so `-I<prefix>/include
  * -L<prefix>/lib -lohi_linkml` works. The archive is `ohi-linkml-lib-<platform>.tar.gz`, or `.zip`
  * for Windows platforms.
  */
object NativeLibArchive {

  /** The platform name of this machine, like `linux-x86_64` or `windows-arm64`. */
  def currentPlatform: String = {
    val os =
      if scala.util.Properties.isWin then "windows"
      else if scala.util.Properties.isMac then "macos"
      else "linux"
    val arch = System.getProperty("os.arch") match {
      case "aarch64" | "arm64" => "arm64"
      case _ => "x86_64"
    }
    s"$os-$arch"
  }

  private def isWindows(platform: String) = platform.startsWith("windows-")

  /** The name of the folder in the archive. */
  def prefixName(version: String, platform: String) = s"libohi-linkml-$version-$platform"

  /** Pack the shared library build in `build` (the output of `nativelib.native.sharedLibrary`, or a
    * CI artifact of it) into an archive in `outDir`, staging it in `staging`. Returns the archive.
    */
  def pack(
      version: String,
      platform: String,
      build: os.Path,
      license: os.Path,
      staging: os.Path,
      outDir: os.Path,
  ): os.Path = {
    val prefix = staging / prefixName(version, platform)
    os.remove.all(prefix)
    // Windows keeps DLLs in bin/ and the import library in lib/. Everywhere else the shared object
    // goes in lib/.
    val runtimeDir = prefix / (if isWindows(platform) then "bin" else "lib")

    // Sort the files by extension rather than by name: the exact set differs per platform, and
    // Windows adds an import library.
    val files = os.list(build).filter(os.isFile)
    val libraries = files.filter(f => Set("so", "dylib", "dll").contains(f.ext))
    if libraries.isEmpty then sys.error(s"No shared library (.so, .dylib or .dll) in $build")
    for file <- files do file.ext match {
      case "h" => os.copy(file, prefix / "include" / file.last, createFolders = true)
      case "so" | "dylib" | "dll" =>
        os.copy(file, runtimeDir / file.last, createFolders = true)
        // A shared library is not run directly, but 755 is what every distribution ships and what
        // `cmake --install` sets.
        if !scala.util.Properties.isWin then os.perms.set(runtimeDir / file.last, "rwxr-xr-x")
      case "lib" | "a" => os.copy(file, prefix / "lib" / file.last, createFolders = true)
      case _ => println(s"Ignoring the unexpected build output ${file.last}")
    }

    os.copy(license, prefix / "LICENSE")
    os.write(prefix / "ohi-linkml.pc", pkgConfig(version))
    os.write(prefix / "README.md", readme(version, platform))

    os.makeDir.all(outDir)
    if isWindows(platform) then {
      val archive = outDir / s"ohi-linkml-lib-$platform.zip"
      zip(prefix, archive)
      archive
    } else {
      val archive = outDir / s"ohi-linkml-lib-$platform.tar.gz"
      os.call(("tar", "-czf", archive, "-C", staging, prefix.last))
      archive
    }
  }

  /** Unpack an archive made by [[pack]] into `dest`. Returns the folder in it. */
  def unpack(archive: os.Path, dest: os.Path): os.Path = {
    os.makeDir.all(dest)
    if archive.ext == "zip" then {
      val in = new ZipInputStream(os.read.inputStream(archive))
      try
        Iterator.continually(in.getNextEntry).takeWhile(_ != null).filterNot(_.isDirectory).foreach {
          // Read the entry's bytes first: os.write would close `in` after the first entry.
          entry =>
            os.write(dest / os.RelPath(entry.getName), in.readAllBytes(), createFolders = true)
        }
      finally in.close()
    } else os.call(("tar", "-xzf", archive, "-C", dest))
    os.list(dest).filter(os.isDir) match {
      case Seq(prefix) => prefix
      case found => sys.error(s"Expected one folder in $archive, found ${found.map(_.last)}")
    }
  }

  /** The shared library in an archive unpacked into `prefix`. */
  def library(prefix: os.Path): os.Path = {
    // bin/ for the Windows DLL, see `pack`
    val folders = Seq(prefix / "bin", prefix / "lib").filter(os.isDir)
    folders.flatMap(os.list(_)).find(f => Set("so", "dylib", "dll").contains(f.ext))
      .getOrElse(sys.error(s"No shared library (.so, .dylib or .dll) in $prefix"))
  }

  /** Check that an archive unpacked into `prefix` is usable from C on this platform: compile each
    * C program of `programs` against it, as a C user would, then run it in the folder given with
    * it. Builds in `work`. Needs cc, or cl on Windows (with the MSVC environment set up).
    */
  def checkFromC(prefix: os.Path, programs: Seq[(os.Path, os.Path)], work: os.Path): Unit = {
    val include = prefix / "include"
    if !os.isDir(include) then sys.error(s"$prefix has no include folder")
    val windows = scala.util.Properties.isWin
    val runtimeDir = prefix / (if windows then "bin" else "lib")
    println(s"Found ${library(prefix).last}")
    os.makeDir.all(work)

    for (source, cwd) <- programs do {
      if windows then {
        val importLibrary = os.list(prefix / "lib").find(_.ext == "lib")
          .getOrElse(sys.error(s"No import library (.lib) in ${prefix / "lib"}"))
        val program = work / s"${source.baseName}.exe"
        // _CRT_SECURE_NO_WARNINGS: MSVC deprecates sscanf, which smoke.c uses to read the handle
        // back.
        os.call(
          ("cl", "-nologo", "-D_CRT_SECURE_NO_WARNINGS", s"-I$include", source, s"-Fe:$program",
            "-link", importLibrary),
          stdout = os.Inherit,
          stderr = os.Inherit,
        )
        // The loader finds a DLL through PATH. System.getenv, unlike sys.env, ignores the case of
        // the name, which Windows doesn't keep the same.
        val path = s"$runtimeDir${java.io.File.pathSeparator}${System.getenv("PATH")}"
        os.call(
          program,
          cwd = cwd,
          env = Map("PATH" -> path),
          stdout = os.Inherit,
          stderr = os.Inherit,
        )
      } else {
        val program = work / source.baseName
        // An rpath rather than LD_LIBRARY_PATH/DYLD_LIBRARY_PATH: it is baked into the program, so
        // it runs from anywhere, and it survives macOS stripping DYLD_* from protected processes.
        os.call(
          ("cc", source, "-o", program, s"-I$include", s"-L$runtimeDir", "-lohi_linkml",
            s"-Wl,-rpath,$runtimeDir"),
          stdout = os.Inherit,
          stderr = os.Inherit,
        )
        // Deliberately no library path in the environment: if this runs, the rpath is right.
        os.call(program, cwd = cwd, stdout = os.Inherit, stderr = os.Inherit)
      }
    }
  }

  private def zip(folder: os.Path, archive: os.Path): Unit = {
    val out = new ZipOutputStream(os.write.over.outputStream(archive))
    try
      for file <- os.walk(folder).filter(os.isFile).sorted do {
        out.putNextEntry(new ZipEntry(file.relativeTo(folder / os.up).segments.mkString("/")))
        out.write(os.read.bytes(file))
        out.closeEntry()
      }
    finally out.close()
  }

  // ${pcfiledir} keeps it relocatable, so it works wherever the archive is unpacked.
  private def pkgConfig(version: String) =
    s"""prefix=$${pcfiledir}
       |includedir=$${prefix}/include
       |libdir=$${prefix}/lib
       |
       |Name: ohi-linkml
       |Description: LinkML schema validation and multi-format code generation
       |URL: https://github.com/NeverBlink-OSS/ohi
       |Version: $version
       |Cflags: -I$${includedir}
       |Libs: -L$${libdir} -lohi_linkml
       |""".stripMargin

  private def readme(version: String, platform: String) =
    s"""# ohi LinkML shared library $version ($platform)
       |
       |LinkML schema validation and code generation as a native shared library, with a C ABI.
       |
       |See include/ohi_linkml.h for the full API: one function per generator, plus loading, linting
       |and the lifecycle. Two conventions cover all of it.
       |
       |Options are one JSON string, and may be NULL for defaults, so the common case needs no JSON:
       |
       |    char *err = NULL;
       |    char *shacl = linkml_shacl(thread, handle, NULL, &err);
       |
       |Failure is NULL plus a message written to the error out-param. Everything the library hands back --
       |documents, reports and error messages alike -- is yours, and must be released with `linkml_free`.
       |
       |Create an isolate with `graal_create_isolate` and attach any further threads with
       |`graal_attach_thread` before calling in.
       |
       |The options each generator accepts, and a worked example in Python, are documented at:
       |
       |  https://linkml.ohi.dev/docs/python-bindings/
       |
       |Licensed under the Apache License 2.0. See LICENSE.
       |""".stripMargin
}
