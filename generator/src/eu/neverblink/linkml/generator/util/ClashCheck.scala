package eu.neverblink.linkml.generator.util

import eu.neverblink.linkml.runtime.FastUtils.foreachFast
import eu.neverblink.linkml.schemaview.{ClassView, ElementView, FunctionView, SlotView}

import java.util.Locale
import scala.collection.mutable

/** Throws an `IllegalArgumentException` if two schema elements get the same name in the output.
  *
  * @param output
  *   the output format, for the error message, such as `Java`
  * @param usesAlias
  *   whether the output uses the slot's `alias`. The error message then suggests setting it.
  * @param ignoreCase
  *   whether [[claim]] ignores case. Used for file names.
  */
final class ClashCheck(output: String, usesAlias: Boolean = false, ignoreCase: Boolean = false) {
  private val owners = mutable.HashMap.empty[String, String]

  /** Checks a top-level name, such as a type in a package.
    *
    * @param owner
    *   the element with this name, for the error message, such as `class 'Person'`
    */
  def claim(name: String, owner: String): Unit =
    owners.put(if ignoreCase then name.toLowerCase(Locale.ROOT) else name, owner)
      .foreachFast(other => fail(s"$owner and $other both map to the $output name '$name'"))

  /** Checks the slots of a class, including the inherited ones. */
  def slots(cls: ClassView)(nameOf: SlotView => String): Unit =
    check(slotsOf(cls), nameOf) { (one, two, name) =>
      fail(
        s"Slots '${one.name}' and '${two.name}' of class '${cls.name}' both map to the $output " +
          s"name '$name'",
        if usesAlias then "Rename or alias" else "Rename",
      )
    }

  /** Checks the slot names used in the data, such as JSON keys. */
  def dataNames(cls: ClassView): Unit =
    check(slotsOf(cls), _.aliasedName) { (one, two, name) =>
      fail(
        s"Slots '${one.name}' and '${two.name}' of class '${cls.name}' both have the name " +
          s"'$name' in the data",
        "Rename or alias",
      )
    }

  def functions(functions: Iterable[FunctionView])(nameOf: FunctionView => String): Unit =
    check(functions, nameOf) { (one, two, name) =>
      fail(
        s"Functions '${one.name}' and '${two.name}' both map to the $output name '$name'",
      )
    }

  /** Checks the default URIs of classes, enums or types. For example, `foo_bar` and `FooBar` have
    * the same default URI. Explicit URIs are not checked.
    */
  def defaultUris(elements: Iterable[ElementView[?, ?]]): Unit =
    checkUris(elements) { (one, two, uri) =>
      s"'${one.name}' and '${two.name}' both have the default URI '$uri'"
    }

  /** Checks the default URIs of the slots of a class. */
  def defaultSlotUris(cls: ClassView): Unit =
    checkUris(slotsOf(cls)) { (one, two, uri) =>
      s"Slots '${one.name}' and '${two.name}' of class '${cls.name}' both have the default URI " +
        s"'$uri'"
    }

  private def checkUris[A <: ElementView[?, ?]](elements: Iterable[A])(
      clash: (A, A, String) => String,
  ): Unit =
    // Compare canonical names first, because building URIs is slow
    if hasDuplicates(elements, _.canonicalName) then
      check(elements.filter(e => e.uriStr == e.modelUri.iri), _.uriStr) { (one, two, uri) =>
        fail(clash(one, two, uri), "Rename or set the URI of")
      }

  private def slotsOf(cls: ClassView): Iterable[SlotView] = cls.derivedAttributes.values

  private def check[A](items: Iterable[A], nameOf: A => String)(
      clash: (A, A, String) => Unit,
  ): Unit =
    if hasDuplicates(items, nameOf) then {
      val seen = mutable.HashMap.empty[String, A]
      items.foreach { item =>
        val name = nameOf(item)
        seen.put(name, item).foreachFast(clash(_, item, name))
      }
    }

  // Reused for speed
  private val names = java.util.HashSet[String]()

  private def hasDuplicates[A](items: Iterable[A], nameOf: A => String): Boolean = {
    names.clear()
    items.exists(item => !names.add(nameOf(item)))
  }

  private def fail(clash: String, fix: String = "Rename"): Nothing =
    throw new IllegalArgumentException(s"$clash. $fix one of them to generate $output.")
}
