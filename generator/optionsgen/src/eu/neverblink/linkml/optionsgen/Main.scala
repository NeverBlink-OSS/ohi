package eu.neverblink.linkml.optionsgen

import eu.neverblink.linkml.schemaview.{FileSystemImporter, SchemaIssues, SchemaView}

/** Writes the code generated from `model/converter/all_converters.yaml`.
  *
  * @param root
  *   the root of the repository
  * @param part
  *   `cli` for the command line options, `bindings` for the C, Python, Rust and .NET bindings,
  *   `docs` for the data of the generator and importer pages of the docs, the tests of their
  *   examples, the output of the example schemas, and the pages about the metamodel
  */
@main def generateOptions(root: String, part: String): Unit = {
  val repo = os.Path(root)
  given SchemaView = SchemaIssues.orThrow(
    SchemaView.loadSchemaViewFromUri(
      (repo / "model" / "converter" / "all_converters.yaml").toString,
      FileSystemImporter,
    ),
  )
  val schema = OptionsSchema()

  part match {
    case "cli" =>
      val dir = repo / "cli" / "options" / "src" / os.RelPath(CliGen.pkg.replace('.', '/'))
      os.remove.all(dir)
      CliGen(schema).foreach((file, content) => os.write(dir / file, content, createFolders = true))
    case "bindings" =>
      os.write.over(repo / "python" / "ohi_linkml" / "_generated.py", PyBindingsGen(schema))
      os.write.over(
        repo / "rust" / "src" / "generated.rs",
        RustBindingsGen(schema, OptionsClass(summon[SchemaView].classes("SerializeOptions"))),
        createFolders = true,
      )
      os.write.over(repo / "rust" / "src" / "options.rs", RustBindingsGen.options)
      val dotnet = repo / "dotnet" / "src"
      os.write.over(dotnet / "Generators.cs", CSharpBindingsGen(schema), createFolders = true)
      os.write.over(dotnet / "Options.cs", CSharpBindingsGen.options)
      os.write.over(
        repo / "nativelib" / "src" / "eu" / "neverblink" / "linkml" / "nativelib" /
          "LinkMlCGenerators.scala",
        CApiGen(schema),
      )
    case "docs" =>
      os.write.over(
        repo / "website" / "src" / "generated" / "converters.json",
        DocsGen(schema),
        createFolders = true,
      )
      os.write.over(
        repo / "website" / "src" / "generated" / "examples.json",
        ExamplesGen(repo / "website" / "examples"),
      )
      os.write.over(repo / "python" / "test_snippets.py", SnippetTests.python(schema))
      os.write.over(repo / "rust" / "tests" / "snippets.rs", SnippetTests.rust(schema))
      os.write.over(
        repo / "dotnet" / "test" / "SnippetTests.cs",
        SnippetTests.csharp(schema),
        createFolders = true,
      )
      os.write.over(repo / "nativelib" / "snippets.c", SnippetTests.c(schema))
      os.write.over(
        repo / "generator" / "npm" / "snippets.test.mjs",
        SnippetTests.javaScript(schema),
      )
      os.write.over(
        repo / "cli" / "test" / "src" / "eu" / "neverblink" / "linkml" / "cli" / "DocSnippetsSpec.scala",
        SnippetTests.scala(schema),
      )
      val metamodel = repo / "website" / "src" / "content" / "docs" / "metamodel"
      os.remove.all(metamodel)
      MetamodelDocs().foreach { f =>
        os.write(metamodel / os.RelPath(f.path), f.content, createFolders = true)
      }
    case other => sys.error(s"Unknown part '$other', expected cli, bindings or docs")
  }
}
