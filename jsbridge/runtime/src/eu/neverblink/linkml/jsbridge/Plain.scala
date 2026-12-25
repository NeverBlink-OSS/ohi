package eu.neverblink.linkml.jsbridge

import scala.scalajs.js
import scala.scalajs.js.annotation.JSGlobal

/** The parts of the JS `Object` and `Reflect` that the bridge uses. */
@js.native
@JSGlobal("Object")
private[jsbridge] object NativeObject extends js.Object {
  def getPrototypeOf(value: Any): js.Object = js.native
  def defineProperty(target: Any, name: js.Any, descriptor: js.Object): Unit = js.native
  def freeze(value: Any): Unit = js.native
  def entries(value: Any): js.Array[js.Array[Any]] = js.native
  def fromEntries(entries: js.Array[js.Array[Any]]): js.Object = js.native
  def hasOwn(value: Any, name: js.Any): Boolean = js.native
  def create(prototype: js.Object): js.Object = js.native
}

@js.native
@JSGlobal("Reflect")
private[jsbridge] object NativeReflect extends js.Object {
  def has(value: Any, name: js.Any): Boolean = js.native
  def get(value: Any, name: js.Any): Any = js.native
}

/** Helpers for plain JS objects. */
private[jsbridge] object Plain {

  /** Returns whether `value` is an object of any kind, not a primitive or null. */
  def isReference(value: Any): Boolean = value != null && js.typeOf(value) == "object"

  /** Returns whether `value` is a plain object, rather than an array or an instance of a class. */
  def isObject(value: Any): Boolean =
    isReference(value) && {
      val prototype = NativeObject.getPrototypeOf(value)
      // Not compared with `Object.prototype`, as an object from another window or `vm` has its own
      prototype == null || NativeObject.getPrototypeOf(prototype) == null
    }

  def has(value: Any, name: js.Any): Boolean = NativeReflect.has(value, name)

  def entries(value: Any): Iterator[(String, Any)] =
    NativeObject.entries(value).iterator.map(e => (e(0).asInstanceOf[String], e(1)))

  /** Returns an object with these entries. A key such as `__proto__` is an entry like any other. */
  def fromEntries(entries: Iterator[(String, Any)]): js.Object = {
    val array = js.Array[js.Array[Any]]()
    entries.foreach((k, v) => array.push(js.Array[Any](k, v)))
    NativeObject.fromEntries(array)
  }

  def freeze(value: js.Object): js.Object = {
    NativeObject.freeze(value)
    value
  }

  def deepFreeze(value: Any): Any = {
    if isReference(value) then {
      NativeObject.entries(value).foreach(e => deepFreeze(e(1)))
      NativeObject.freeze(value)
    }
    value
  }
}

private[jsbridge] object Errors {

  def typeError(message: String): Nothing =
    throw js.JavaScriptException(new js.TypeError(message))

  def expected(where: String, what: String, value: Any): Nothing =
    typeError(s"$where: expected $what, got ${describe(value)}")

  /** Returns a list of names for a message. A long list is cut off. */
  def listed(names: Iterable[String]): String = {
    val shown = 10
    val rest = names.size - shown
    names.take(shown).mkString(", ") + (if rest > 0 then s" and $rest more" else "")
  }

  private def describe(value: Any): String = {
    val cls = JsClass.of(value)
    if value == null then "null"
    else if cls != null then s"a value of the class ${cls.name}"
    else if js.isUndefined(value) then "undefined"
    else if js.Array.isArray(value.asInstanceOf[js.Any]) then "an array"
    else
      js.typeOf(value) match {
        case "string" =>
          val text = js.JSON.stringify(value.asInstanceOf[js.Any])
          if text.length > 60 then s"${text.take(60)}…" else text
        case "number" | "boolean" => value.toString
        case "object" => "an object"
        case other => s"a $other"
      }
  }
}
