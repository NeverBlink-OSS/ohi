package millbuild

import mill.*
import mill.javalib.JavaHomeModule

/** Uses the JDK of [[jvmVersion]] that GitHub's runner images and `actions/setup-java` name in
  * `JAVA_HOME_<version>_<arch>`, such as `JAVA_HOME_25_X64`, instead of downloading it. Without
  * one, Mill downloads the JDK as usual.
  */
trait RunnerJdk extends JavaHomeModule {
  def runnerJavaHomes: T[Map[String, String]] = Task.Input {
    Task.env.filter((name, _) => name.startsWith("JAVA_HOME_"))
  }

  override def javaHome: T[Option[PathRef]] = Task {
    val version = jvmVersion()
    val homes = runnerJavaHomes()
    val cacheCustomizer = coursierCacheCustomizer()
    val indexVersion = jvmIndexVersion()
    val config = coursierConfigModule().coursierConfig()
    val runner = homes.collectFirst {
      case (name, home) if name.startsWith(s"JAVA_HOME_${version}_") => os.Path(home)
    }
    runner
      .orElse(Option.when(version.nonEmpty) {
        mill.util.Jvm
          .resolveJavaHome(
            id = version,
            coursierCacheCustomizer = cacheCustomizer,
            ctx = Some(Task.ctx()),
            jvmIndexVersion = indexVersion,
            useShortPaths = useShortJvmPath(version),
            config = config,
          )
          .get
      })
      .map(PathRef(_, quick = true).withRevalidateOnce)
  }
}
