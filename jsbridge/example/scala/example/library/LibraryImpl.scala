package example.library

/** The functions of the example schema, written by hand in Scala. */
object LibraryImpl extends LibraryFunctions {

  def countPages(genre: Option[Genre], library: Library): Int =
    library.books.iterator
      .filter(book => genre.forall(book.genre.contains))
      .map(_.pages.getOrElse(0))
      .sum

  def findBook(isbn: String, library: Library): Book =
    library.books.find(_.isbn == isbn).getOrElse(throw NotFoundException(NotFound(isbn = isbn)))

  def search(library: Library, limit: Option[Int], query: String): SearchResult = {
    val needle = query.toLowerCase
    val matches = library.books.filter(_.title.toLowerCase.contains(needle))
    SearchResult(matches = matches.take(limit.getOrElse(Int.MaxValue)), total = matches.size)
  }
}
