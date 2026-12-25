package eu.neverblink.linkml.generator.jsbridge

import eu.neverblink.linkml.generator.typescript.TypeScriptRenamer
import eu.neverblink.linkml.metamodel.SlotDefinition
import eu.neverblink.linkml.schemaview.{Case, ClassView, FunctionView, SchemaView, SlotView}

/** Names in the JS bridge. Classes, enums and functions are named as in the generated TypeScript.
  * Slots are properties of the Scala objects, so they have `camelCase` names like the Scala fields,
  * not the keys of the JSON data.
  */
trait JsBridgeRenamer extends TypeScriptRenamer {
  import JsBridgeRenamer.*

  override def slotName(el: SlotView): String = {
    val name = TypeScriptRenamer.property(el.baseName)
    if methods.contains(name) then name.concat("_") else name
  }

  override def classAttributeName(el: ClassView, attr: SlotDefinition): String =
    slotName(el.derivedAttributes(attr.name))

  override def functionName(el: FunctionView): String = {
    val name = super.functionName(el)
    if name == helpers then name.concat("_") else name
  }

  /** The name of the TypeScript type of the object that creates an instance, such as `BookInit`. */
  def initName(el: ClassView): String = className(el).concat("Init")

  /** The name of the exception class for an error class, such as `NotFoundException`. */
  def exceptionName(el: ClassView): String = className(el).concat("Exception")

  /** The name of the JS module of a schema, such as `library`. */
  def moduleName(sv: SchemaView): String = Case.base(sv.root.name)

  /** The Scala name of the value with the bridge of a class or enum. Like all names in the bridge
    * object, it starts with a lowercase letter, so it never hides a generated class.
    */
  def bridgeValueName(scalaName: String): String = "js".concat(scalaName)

  /** The Scala name of the method that defines the fields of a class. */
  def defineName(scalaName: String): String = "define".concat(scalaName)

  /** The Scala name of the value that exports a class, an enum or an exception to JS. */
  def exportName(jsName: String): String = s"`export $jsName`"

  /** The Scala name of the method that exports a function to JS. */
  def callName(jsName: String): String = s"`call $jsName`"

  /** The Scala name of the method that keeps the linker from using the name of a property. */
  def reservedName(jsName: String): String = s"`property $jsName`"

  /** The name of the Scala object with the bridge of a schema, such as `LibraryBridge`. */
  def bridgeObjectName(sv: SchemaView): String =
    TypeScriptRenamer.identifier(Case.base(sv.root.name.concat("_bridge")))
}

object JsBridgeRenamer extends JsBridgeRenamer {

  /** The name that the generated TypeScript declarations import the helper types under. */
  val helpers = "bridge"

  /** The members that every object of the bridge has. A slot with such a name gets an underscore.
    */
  private val methods: Set[String] = Set(
    "constructor",
    "copy",
    "equals",
    "hasOwnProperty",
    "isPrototypeOf",
    "propertyIsEnumerable",
    "toJSON",
    "toLocaleString",
    "toObject",
    "toString",
    "valueOf",
  )
}
