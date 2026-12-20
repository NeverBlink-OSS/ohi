package eu.neverblink.linkml.schemaview

/** An Importer implementation that reads the schema text from a file path with Node.js. This is the
  * default importer used by SchemaView.
  */
object FileSystemImporter extends StringImporter {
  def read(path: String): String = {
    Importer.refuseUrl(path)
    val fs = PlatformSpecificUtils.fs
    val file = filePath(path)
    Importer.refuseIrregularFile(
      fs.existsSync(file).asInstanceOf[Boolean],
      fs.statSync(file).isFile().asInstanceOf[Boolean],
    )
    fs.readFileSync(file, "utf-8").asInstanceOf[String]
  }

  /** The path of the file to read, with `\` separators on Windows. */
  private def filePath(path: String): String =
    if (PlatformSpecificUtils.isWindows) Importer.windowsFilePath(path) else path
}
