package eu.neverblink.linkml.generator.scaladerive

/** A schema with a given number of classes, for measuring how much code each class adds. The
  * classes form a tree under the tree root `Root`: class `i` holds lists of classes `2i + 1` and
  * `2i + 2`, so a codec of the root reaches all of them. Each class has scalar slots of several
  * types, an enum, a reference, an inlined object, and a dict of identified objects; every fifth
  * class extends the one before it.
  */
object SyntheticSchema {
  def apply(classes: Int): String = {
    val sb = new StringBuilder
    sb.append(
      s"""id: https://example.org/synthetic$classes
         |name: synthetic$classes
         |prefixes:
         |  linkml: https://w3id.org/linkml/
         |  ex: https://example.org/
         |default_prefix: ex
         |default_range: string
         |imports:
         |  - linkml:types
         |enums:
         |""".stripMargin,
    )
    val enums = (classes + 9) / 10
    for (e <- 0 until enums) {
      sb.append(s"  Enum$e:\n    permissible_values:\n")
      for (v <- 0 until 5) sb.append(s"      value_${e}_$v:\n")
    }
    sb.append(
      """classes:
        |  Root:
        |    tree_root: true
        |    attributes:
        |      name:
        |      top:
        |        range: C0
        |        multivalued: true
        |        inlined_as_list: true
        |  Tag:
        |    attributes:
        |      key:
        |        identifier: true
        |      label:
        |      weight:
        |        range: integer
        |""".stripMargin,
    )
    for (i <- 0 until classes) {
      sb.append(s"  C$i:\n")
      if (i % 5 == 4) sb.append(s"    is_a: C${i - 1}\n")
      sb.append("    attributes:\n")
      sb.append(
        s"""      id$i:
           |        identifier: true
           |      title$i:
           |        required: true
           |      count$i:
           |        range: integer
           |      score$i:
           |        range: double
           |      flag$i:
           |        range: boolean
           |      homepage$i:
           |        range: uri
           |      kind$i:
           |        range: Enum${i / 10}
           |      notes$i:
           |        multivalued: true
           |      tag$i:
           |        range: Tag
           |        inlined: true
           |      tags$i:
           |        range: Tag
           |        multivalued: true
           |        inlined: true
           |""".stripMargin,
      )
      if (i > 0) sb.append(s"      parent$i:\n        range: C${(i - 1) / 2}\n")
      for (child <- Seq(2 * i + 1, 2 * i + 2) if child < classes) {
        sb.append(
          s"      children${child}:\n        range: C$child\n        multivalued: true\n" +
            "        inlined_as_list: true\n",
        )
      }
    }
    sb.toString
  }
}
