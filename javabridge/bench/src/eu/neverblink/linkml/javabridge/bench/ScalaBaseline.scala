package eu.neverblink.linkml.javabridge.bench

import eu.neverblink.linkml.metamodel.SlotDefinition
import eu.neverblink.linkml.runtime.*
import example.library.*

import scala.collection.immutable.SeqMap

/** What [[JavaBridgeBench]] does through the bridge, in plain Scala. */
object ScalaBaseline {
  def book(isbn: String, title: String): Book =
    Book(isbn = isbn, title = PlainText(title), pages = Some(412), genre = Some(Genre.Fiction))

  def slot(name: String, description: String): SlotDefinition =
    SlotDefinition(name = name, description = Some(PlainText(description)), required = true)

  def changeSlot(slot: SlotDefinition, description: String): SlotDefinition =
    slot.copy(description = Some(PlainText(description)))

  def tags(book: Book, values: Array[String]): Book = {
    val tags = Seq.newBuilder[String]
    values.foreach(tags.addOne)
    book.copy(tags = tags.result())
  }

  def library(books: Array[Book]): Library =
    Library(name = "x", books = SeqMap.from(books.iterator.map(b => b.isbn -> b)))

  def pages(books: Array[Book]): Int = {
    var sum = 0
    books.foreach(b => sum += b.pages.getOrElse(0))
    sum
  }

  def tagLengths(book: Book): Int = {
    var sum = 0
    book.tags.foreach(t => sum += t.length)
    sum
  }

  def isbnLengths(library: Library): Int = {
    var sum = 0
    library.books.foreachEntry((_, b) => sum += b.isbn.length)
    sum
  }

  def fictionCount(books: Array[Book]): Int = {
    var count = 0
    books.foreach { b =>
      b.genre match {
        case Some(Genre.Fiction) => count += 1
        case _ =>
      }
    }
    count
  }
}
