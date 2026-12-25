package eu.neverblink.linkml.jsbridge

import scala.scalajs.js
import scala.scalajs.js.annotation.JSExport

/** Adds properties to the JS classes that Scala.js compiles from Scala classes.
  *
  * The linker can shorten the names of Scala members, for example to `r`, which could also be the
  * name of a slot. It never uses a name that a class exports with `@JSExport`. So the generated
  * code exports the names of its slots, this object exports the other names, and [[add]] checks for
  * clashes.
  */
private[jsbridge] object Property {
  @JSExport("copy") def copyName: Unit = ()
  @JSExport("equals") def equalsName: Unit = ()
  @JSExport("error") def errorName: Unit = ()
  @JSExport("message") def messageName: Unit = ()
  @JSExport("name") def nameName: Unit = ()
  @JSExport("toJSON") def toJsonName: Unit = ()
  @JSExport("toObject") def toObjectName: Unit = ()

  /** Adds a property with a getter to the class of an object. */
  def add(instance: Any, name: String, get: js.ThisFunction0[js.Any, Any]): Unit = {
    checkUnused(instance, name)
    define(instance, name, get)
  }

  /** Adds a property like [[add]], and hides an inherited property with the same name. */
  def replace(instance: Any, name: String, get: js.ThisFunction0[js.Any, Any]): Unit =
    define(instance, name, get)

  /** Adds a method to the class of an object. */
  def addMethod(instance: Any, name: String, function: js.Function): Unit = {
    checkUnused(instance, name)
    JsClass.hidden(NativeObject.getPrototypeOf(instance), name, function)
  }

  private def define(instance: Any, name: String, get: js.ThisFunction0[js.Any, Any]): Unit =
    NativeObject.defineProperty(
      NativeObject.getPrototypeOf(instance),
      name,
      js.Dynamic.literal(get = get, configurable = true),
    )

  private def checkUnused(instance: Any, name: String): Unit =
    if NativeReflect.has(instance, name) then
      throw IllegalStateException(
        s"The property '$name' would replace a member of a Scala class. Export the name with " +
          "@JSExport, as the generated code does, so that the linker doesn't use it",
      )
}
