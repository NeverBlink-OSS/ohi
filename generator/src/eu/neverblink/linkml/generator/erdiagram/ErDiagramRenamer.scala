package eu.neverblink.linkml.generator.erdiagram

import java.util.Locale
import eu.neverblink.linkml.generator.util.{Renamer, TargetName}
import eu.neverblink.linkml.metamodel.{PermissibleValue, SlotDefinition}
import eu.neverblink.linkml.schemaview.{
  Case,
  ClassView,
  EnumView,
  FunctionView,
  SlotName,
  SlotView,
  TypeView,
}

trait ErDiagramRenamer extends Renamer {

  /** Any line containing `direction` followed by whitespace and a direction keyword is swallowed
    * whole by Mermaid's lexer and silently reinterpreted as a direction statement - the enclosing
    * quotes do not protect it.
    */
  private val reserved = Set(
    "direction",
    "TB",
    "BT",
    "RL",
    "LR",
  )

  private val keyKeywords = ErKey.values.map(_.toString.toLowerCase(Locale.ROOT)).toSet

  /** Mermaid's lexer is case-insensitive, so these cannot be unquoted entity names. `u` is included
    * because `u` directly before a connector lexes as `MD_PARENT`. `end` and `subgraph` are still
    * free in Mermaid 11, but are reserved by its unreleased subgraph support.
    */
  private val reservedEntities =
    Set("one", "many", "to", "class", "classdef", "style", "erdiagram", "u", "end", "subgraph")

  private def prefix(str: String): TargetName = TargetName(
    if str.isEmpty then "_"
    else if str.head.isDigit || reserved.contains(str) then "_" + str
    else if keyKeywords.contains(str) then str + "_"
    else str,
  )

  override def className(el: ClassView): TargetName =
    val str = Case.baseToPascal(el.baseName)
    val lower = str.toLowerCase(Locale.ROOT)
    TargetName(
      if str.isEmpty then "_"
      else if str.head.isDigit || reservedEntities.contains(lower) then "\"" + str + "\""
      else if reserved.contains(lower) then "_" + str
      else str,
    )

  override def classAttributeName(el: ClassView, attr: SlotDefinition): TargetName =
    slotName(el.derivedAttributes(SlotName(attr.name)))

  override def slotName(el: SlotView): TargetName =
    prefix(el.baseName)

  override def typeName(el: TypeView): TargetName =
    prefix(el.baseName)

  override def enumName(el: EnumView): TargetName =
    prefix(Case.baseToPascal(el.baseName))

  override def functionName(el: FunctionView): TargetName =
    prefix(el.baseName)

  override def permissibleValueName(el: EnumView, pv: PermissibleValue): TargetName =
    prefix(Case.base(pv.text))
}

object ErDiagramRenamer extends ErDiagramRenamer
