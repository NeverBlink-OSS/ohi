package eu.neverblink.linkml.jsbridge

import scala.scalajs.js

/** A field of a bridged class.
  *
  * @param name
  *   the name of the property in JS
  * @param key
  *   the key of the field in JSON
  * @param default
  *   the value of the field when it is left out, if it can be
  * @param written
  *   whether JSON has the field even when it has its default value
  * @param required
  *   whether an object must have a value for the field, although its Scala type can be empty
  * @param read
  *   returns the JS form of the field of an object
  * @param get
  *   the getter of the property in JS
  */
final class Field[T](
    val name: String,
    val key: String,
    convert: Convert[?],
    val default: Option[Any],
    val written: Boolean,
    val required: Boolean,
    val read: T => Any,
    val get: js.ThisFunction0[js.Any, Any],
) {
  private[jsbridge] val any: Convert[Any] = convert.asInstanceOf[Convert[Any]]
}

/** Converts objects of a class, which can be the values of a dict. */
sealed trait ObjectConvert[T] extends Convert[T] {

  /** Returns the value of a dict entry in JSON. Its key is in the dict, so it is not repeated. */
  private[jsbridge] def toJsonEntry(value: T, simple: Boolean): Any

  /** Returns the object for an entry of a dict: an instance, an object with the fields, or only the
    * value of the main field, such as the reference of a prefix.
    */
  private[jsbridge] def fromEntry(key: String, value: Any, where: String, json: Boolean): T

  /** Returns the identifier of `value`, as the key it has in a dict. */
  private[jsbridge] def keyOf(value: T, where: String): String
}

/** The JS side of a Scala class or interface.
  *
  * The JS objects are the Scala objects themselves. Scala.js compiles a case class to a JS class,
  * and [[define]] adds a getter for each field to its prototype. So nothing is wrapped or copied,
  * `===` compares the Scala objects, and passing an object back to Scala costs nothing.
  *
  * @param name
  *   the name of the class in JS
  * @param isInstance
  *   whether a value is an instance of the Scala type
  */
final class JsClass[T] private[jsbridge] (val name: String, isInstance: Any => Boolean)
    extends ObjectConvert[T] {
  import JsClass.*

  private var make: js.Array[Any] => T = null
  private var fields: js.Array[Field[T]] = js.Array()
  private var idIndex = -1
  private var valueIndex = -1
  private var openToExtraSlots = false
  private var designator: Designator = null

  /** The values that the type designator of an object of this class can have, or null for any. */
  private var ownDesignator: Designator = null
  private val byName = NativeMap()
  private val byKey = NativeMap()

  /** The arguments of the constructor when every field is left out, with [[Missing]] for the
    * required ones.
    */
  private val defaults = js.Array[Any]()

  /** The class as JS code sees it: `new Book({...})`, `Book.fromJSON(...)`, `x instanceof Book`. */
  val constructor: js.Function = {
    val f: js.ThisFunction1[js.Any, js.UndefOr[Any], Any] = (_, init) => {
      if make == null then
        Errors.typeError(s"$name is abstract. Create an object of one of its subclasses")
      init.fold(build(js.Object(), json = false, null))(v => fromJs(v, name, json = false))
    }
    hidden(f, "name", name)
    val hasInstance: js.Function1[Any, Boolean] = v => isInstance(v)
    hidden(f, js.Symbol.hasInstance, hasInstance)
    val fromJson: js.Function1[Any, Any] = v => fromJs(v, name, json = true)
    hidden(f, "fromJSON", fromJson)
    f
  }

  /** Sets the fields of a concrete class and adds their getters to the class.
    *
    * @param make
    *   calls the constructor with the values of the fields, in order
    * @param id
    *   the position of the field that is the key of an object in a dict, or -1
    * @param value
    *   the position of the field that is the value of an entry in a simple dict, or -1
    * @param open
    *   whether JSON objects may have other keys, which are ignored
    */
  def define(
      make: js.Array[Any] => T,
      id: Int = -1,
      value: Int = -1,
      open: Boolean = false,
  )(fields: Field[? <: T]*): Unit = {
    this.make = make
    this.idIndex = id
    this.valueIndex = value
    this.openToExtraSlots = open
    fields.zipWithIndex.foreach { (field, i) =>
      this.fields.push(field.asInstanceOf[Field[T]])
      byName.set(field.name, i)
      byKey.set(field.key, i)
      defaults.push(field.default.getOrElse(Missing))
    }
    // An object without values, only to get to the prototype and to the names that Scala.js uses
    val blank = make(this.fields.map(_ => null))
    val prototype = NativeObject.getPrototypeOf(blank)
    fields.foreach(f => Property.add(blank, f.name, f.get))
    methods.foreach((name, method) => Property.addMethod(blank, name, method))
    hidden(prototype, Self, this)
    hidden(prototype, "constructor", constructor)
    hidden(prototype, js.Symbol.forKey("nodejs.util.inspect.custom"), inspectMethod)
    constructor.asInstanceOf[js.Dynamic].prototype = prototype
  }

  /** Sets the type designator, which selects the class of a plain object or JSON data.
    *
    * @param name
    *   the property name of the type designator
    * @param key
    *   the key of the type designator in JSON
    * @param members
    *   the classes that an object can be of, each with the designator values that select it
    */
  def designated(name: String, key: String)(members: (JsClass[?], Seq[String])*): Unit = {
    designator = Designator(name, key, members)
    members.foreach(m => m._1.ownDesignator = Designator(name, key, Seq(m)))
  }

  def toJs(value: T): Any = value

  def fromJs(value: Any, where: String, json: Boolean): T =
    if isInstance(value) then value.asInstanceOf[T]
    else if Plain.isObject(value) then select(value, where, json).build(value, json, null)
    else Errors.expected(where, s"a $name or an object with its fields", value)

  override def toJson(value: T): Any = {
    val cls = of(value)
    cls.jsonObject(value, skipId = false)
  }

  private[jsbridge] def toJsonEntry(value: T, simple: Boolean): Any = {
    val cls = of(value)
    val json = cls.jsonObject(value, skipId = true)
    if !simple || cls.valueIndex < 0 then json
    else {
      val field = cls.fields(cls.valueIndex)
      val entries = NativeObject.entries(json)
      if entries.length == 1 && entries(0)(0) == field.key && !Plain.isObject(entries(0)(1)) then
        entries(0)(1)
      else json
    }
  }

  private[jsbridge] def fromEntry(key: String, value: Any, where: String, json: Boolean): T = {
    val result =
      if isInstance(value) then value.asInstanceOf[T]
      else if Plain.isObject(value) then select(value, where, json).build(value, json, key)
      else if js.isUndefined(value) || value == null && !valueCanBeNull then
        build(js.Object(), json, key)
      else if valueIndex >= 0 then {
        val field = fields(valueIndex)
        build(
          Plain.fromEntries(Iterator((if json then field.key else field.name, value))),
          json,
          key,
        )
      } else Errors.expected(where, s"a $name or an object with its fields", value)
    val id = keyOf(result, where)
    if id != key then Errors.typeError(s"$where: the $name '$id' is under the key '$key'")
    result
  }

  /** Whether `null` in a simple dict is the value of the main field, not an entry without one. */
  private def valueCanBeNull: Boolean =
    valueIndex >= 0 && fields(valueIndex).default.isEmpty &&
      (fields(valueIndex).any eq Convert.any)

  private[jsbridge] def keyOf(value: T, where: String): String = {
    val cls = of(value)
    if cls.idIndex < 0 then Errors.typeError(s"$where: ${cls.name} has no identifier")
    cls.fields(cls.idIndex).read(value).toString
  }

  private val exact = Exact(this)

  /** Returns the conversion for a field that holds the case class of this class. Unlike this one,
    * it does not accept objects of the subclasses.
    */
  def only[A <: T]: ObjectConvert[A] = exact.asInstanceOf[ObjectConvert[A]]

  /** Returns the class of the object that `init` describes: this one, unless its type designator
    * selects another.
    */
  private def select(init: Any, where: String, json: Boolean): JsClass[T] = {
    val chosen =
      if designator == null then js.undefined
      else NativeReflect.get(init, if json then designator.key else designator.name)
    val selected =
      if js.isUndefined(chosen) || chosen == null then this
      else {
        val value = chosen.toString
        designator.members.find(_._2.contains(value)).fold {
          val all = Errors.listed(designator.members.flatMap(_._2))
          Errors.typeError(
            s"$where: '$value' is not a ${if json then designator.key else designator.name} of " +
              s"$name. Use one of: $all",
          )
        }(_._1.asInstanceOf[JsClass[T]])
      }
    if selected.make == null then {
      val how =
        if designator == null then "Create an object of one of its subclasses"
        else s"Set its ${if json then designator.key else designator.name}"
      Errors.typeError(s"$where: $name is abstract. $how")
    }
    selected
  }

  /** Creates an object from the fields in `init`.
    *
    * @param key
    *   the key of the object in a dict, or null
    */
  private def build(init: Any, json: Boolean, key: String): T = {
    if make == null then
      Errors.typeError(s"$name is abstract. Create an object of one of its subclasses")
    val args = defaults.jsSlice()
    set(args, init, json)
    if key != null && idIndex >= 0 && args(idIndex).asInstanceOf[AnyRef] == defaults(idIndex) then
      args(idIndex) = fields(idIndex).any.fromKey(key, s"$name.${fields(idIndex).name}")
    var i = 0
    while i < args.length do {
      if args(i).asInstanceOf[AnyRef] eq Missing then {
        val field = fields(i)
        Errors.typeError(s"$name.${if json then field.key else field.name} is required")
      }
      i += 1
    }
    make(args)
  }

  /** Sets the arguments for the entries of `init`. A field that is `undefined` counts as left out,
    * and `null` stands for no value, or for the default if the field must have a value.
    */
  private def set(args: js.Array[Any], init: Any, json: Boolean): Unit = {
    val index = if json then byKey else byName
    val entries = NativeObject.entries(init)
    var i = 0
    while i < entries.length do {
      val name = entries(i)(0)
      val value = entries(i)(1)
      val position = index.get(name)
      if js.isUndefined(position) then {
        if !(json && openToExtraSlots) then unknown(name.asInstanceOf[String], json)
      } else if !js.isUndefined(value) then {
        val at = position.asInstanceOf[Int]
        val field = fields(at)
        val isDesignator = ownDesignator != null && field.key == ownDesignator.key
        if isDesignator && value != null then checkDesignator(value, s"${this.name}.$name")
        args(at) = field.default match {
          case Some(default)
              if value == null && (isDesignator || !default.isInstanceOf[Option[?]]) =>
            default
          case _ => field.any.fromJs(value, s"${this.name}.$name", json)
        }
        if field.required && isEmpty(args(at)) then
          Errors.typeError(s"${this.name}.$name is required")
      }
      i += 1
    }
  }

  private def checkDesignator(value: Any, where: String): Unit = {
    val allowed = ownDesignator.members.flatMap(_._2)
    if !allowed.contains(value.toString) then
      Errors.typeError(
        s"$where: '$value' is another class. Leave it out, or use ${allowed.mkString(" or ")}",
      )
  }

  private def isEmpty(value: Any): Boolean = value match {
    case None => true
    case values: Iterable[?] => values.isEmpty
    case _ => false
  }

  private def unknown(name: String, json: Boolean): Nothing = {
    val all = Errors.listed(fields.map(f => if json then f.key else f.name))
    Errors.typeError(s"${this.name} has no field '$name'. Its fields are: $all")
  }

  /** Returns whether JSON leaves the field out, because reading gives the same value without it. */
  private def isLeftOut(field: Field[T], value: Any): Boolean =
    !field.written && field.default.contains(value)

  private def jsonObject(value: T, skipId: Boolean): js.Object = {
    val product = value.asInstanceOf[Product]
    Plain.fromEntries(fields.iterator.zipWithIndex.flatMap { (field, i) =>
      val v = product.productElement(i)
      if skipId && i == idIndex || isLeftOut(field, v) then None
      else Some(field.key -> field.any.toJson(v))
    })
  }

  private def copy(value: T, changes: Any): T = {
    if !Plain.isObject(changes) then
      Errors.expected(s"$name.copy", "an object with the fields to change", changes)
    val args = js.Array[Any]()
    value.asInstanceOf[Product].productIterator.foreach(args.push(_))
    set(args, changes, json = false)
    make(args)
  }

  /** Returns the fields that have a value, as a plain object. */
  private def toObject(value: T): js.Object = {
    val product = value.asInstanceOf[Product]
    Plain.fromEntries(fields.iterator.zipWithIndex.collect {
      case (field, i)
          if product.productElement(i) != None && !isLeftOut(field, product.productElement(i)) =>
        field.name -> field.read(value)
    })
  }
}

object JsClass {

  private final class Exact[T](cls: JsClass[T]) extends ObjectConvert[T] {
    private def check(value: Any, where: String): Unit = {
      val actual = of(value)
      if actual != null && !(actual eq cls) then
        Errors.expected(where, s"a ${cls.name}, and not one of its subclasses", value)
    }

    def toJs(value: T): Any = value
    override def toJson(value: T): Any = cls.toJson(value)

    def fromJs(value: Any, where: String, json: Boolean): T = {
      check(value, where)
      cls.fromJs(value, where, json)
    }

    def toJsonEntry(value: T, simple: Boolean): Any = cls.toJsonEntry(value, simple)

    def fromEntry(key: String, value: Any, where: String, json: Boolean): T = {
      check(value, where)
      cls.fromEntry(key, value, where, json)
    }

    def keyOf(value: T, where: String): String = cls.keyOf(value, where)
  }

  /** Stands for the value of a required field that was not given. */
  private object Missing

  private final class Designator(
      val name: String,
      val key: String,
      val members: Seq[(JsClass[?], Seq[String])],
  )

  /** The key of the property that holds the [[JsClass]] of a bridged object. */
  private val Self: js.Symbol = js.Symbol("linkml.class")

  /** Returns the class of a bridged object, or null if `value` is not one. */
  private[jsbridge] def of[T](value: T): JsClass[T] =
    if !Plain.isReference(value) then null
    else
      NativeReflect.get(value, Self) match {
        case cls: JsClass[?] => cls.asInstanceOf[JsClass[T]]
        case _ => null
      }

  // The methods of every bridged object. They are the same functions for every class.

  private val methods: Seq[(String, js.Function)] = {
    val copy: js.ThisFunction1[js.Any, Any, Any] = (self, changes) =>
      of[Any](self).copy(self, changes)
    val equal: js.ThisFunction1[js.Any, Any, Boolean] = (self, other) =>
      self.asInstanceOf[Any] == other
    val toObject: js.ThisFunction0[js.Any, Any] = self => of[Any](self).toObject(self)
    val toJson: js.ThisFunction0[js.Any, Any] = self => of[Any](self).toJson(self)
    Seq("copy" -> copy, "equals" -> equal, "toObject" -> toObject, "toJSON" -> toJson)
  }

  /** What Node prints for an object: the class name and the fields that have a value. */
  private val inspectMethod: js.ThisFunction0[js.Any, Any] = self => {
    val cls = of[Any](self)
    // Node takes the name from the constructor, but only if `instanceof` works with it
    val named: js.ThisFunction0[js.Any, Any] = _ => js.undefined
    hidden(named, "name", cls.name)
    val prototype = named.asInstanceOf[js.Dynamic].prototype.asInstanceOf[js.Object]
    val out = NativeObject.create(prototype)
    NativeObject.entries(cls.toObject(self)).foreach { e =>
      NativeObject.defineProperty(
        out,
        e(0).asInstanceOf[String],
        js.Dynamic.literal(value = e(1).asInstanceOf[js.Any], enumerable = true),
      )
    }
    out
  }

  private[jsbridge] def hidden(target: Any, name: js.Any, value: Any): Unit =
    NativeObject.defineProperty(
      target,
      name,
      js.Dynamic.literal(value = value.asInstanceOf[js.Any], configurable = true, writable = true),
    )
}
