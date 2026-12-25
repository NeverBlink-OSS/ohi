package eu.neverblink.linkml.javabridge.bench;

import eu.neverblink.linkml.metamodel.javaapi.SlotDefinition;
import eu.neverblink.linkml.metamodel.javaapi.SlotDefinitionBuilder;
import eu.neverblink.linkml.runtime.PlainText;
import example.library.javaapi.Book;
import example.library.javaapi.BookBuilder;
import example.library.javaapi.Genre;
import example.library.javaapi.Library;
import example.library.javaapi.LibraryBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;
import scala.Option;
import scala.Some;
import scala.Tuple2;
import scala.jdk.javaapi.CollectionConverters;

/**
 * Ways to do the same: `builder` and `wrapper` with the generated classes, `byHand` with Scala's
 * converters in Java, where that is practical, and `scala` in plain Scala.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 2, jvmArgs = {"-Xms1g", "-Xmx1g", "-XX:+UseParallelGC"})
public class JavaBridgeBench {
  private static final int SIZE = 100;

  String isbn = "1";
  String title = "Dune";
  eu.neverblink.linkml.metamodel.SlotDefinition slot = ScalaBaseline.slot("name", "a");
  example.library.Book[] books = new example.library.Book[SIZE];
  example.library.Book book;
  example.library.Library library;
  List<example.library.Book> bookList;
  Map<String, Book> bookMap = new LinkedHashMap<>();
  String[] tags = new String[SIZE];
  List<String> tagList;

  @Setup
  public void setup() {
    Genre[] genres = Genre.values();
    for (int i = 0; i < SIZE; i++) {
      tags[i] = "tag" + i;
      var b = new Book();
      b.setIsbn("isbn" + i);
      b.setTitle("Title");
      b.setPages((long) i);
      b.setGenre(genres[i * 7 % genres.length]);
      books[i] = b.toScala();
      bookMap.put(b.getIsbn(), Book.of(books[i]));
    }
    tagList = new ArrayList<>(List.of(tags));
    bookList = new ArrayList<>(List.of(books));
    library = ScalaBaseline.library(books);
    book = ScalaBaseline.tags(books[0], tags);
  }

  @Benchmark
  public Object buildSmall_builder() {
    return BookBuilder.create()
        .isbn(isbn)
        .title(title)
        .pages(412)
        .genre(Genre.FICTION)
        .build();
  }

  @Benchmark
  public Object buildSmall_wrapper() {
    var b = new Book();
    b.setIsbn(isbn);
    b.setTitle(title);
    b.setPages(412L);
    b.setGenre(Genre.FICTION);
    return b.toScala();
  }

  @Benchmark
  public Object buildSmall_byHand() {
    return new example.library.Book(
        new Some<>(example.library.Genre.Fiction$.MODULE$),
        isbn,
        new Some<>(412),
        Option.empty(),
        Option.empty(),
        CollectionConverters.asScala(List.<String>of()).toSeq(),
        new PlainText(title));
  }

  @Benchmark
  public Object buildSmall_scala() {
    return ScalaBaseline.book(isbn, title);
  }

  @Benchmark
  public Object buildLarge_builder() {
    return SlotDefinitionBuilder.create().name(isbn).description(title).required(true).build();
  }

  @Benchmark
  public Object buildLarge_wrapper() {
    var s = new SlotDefinition();
    s.setName(isbn);
    s.setDescription(title);
    s.setRequired(true);
    return s.toScala();
  }

  @Benchmark
  public Object buildLarge_scala() {
    return ScalaBaseline.slot(isbn, title);
  }

  @Benchmark
  public Object changeLarge_builder() {
    return SlotDefinitionBuilder.from(slot).description(title).build();
  }

  @Benchmark
  public Object changeLarge_wrapper() {
    var s = SlotDefinition.of(slot);
    s.setDescription(title);
    return s.toScala();
  }

  @Benchmark
  public Object changeLarge_scala() {
    return ScalaBaseline.changeSlot(slot, title);
  }

  @Benchmark
  public Object setList_builder() {
    return BookBuilder.from(book).tags(tagList).build();
  }

  @Benchmark
  public Object setList_wrapper() {
    var b = Book.of(book);
    b.setTags(tagList);
    return b.toScala();
  }

  @Benchmark
  public Object setList_byHand() {
    return book.copy(
        book.genre(),
        book.isbn(),
        book.pages(),
        book.published(),
        book.sequelOf(),
        CollectionConverters.asScala(tagList).toSeq(),
        book.title());
  }

  @Benchmark
  public Object setMap_builder() {
    return LibraryBuilder.create().name("x").books(bookList).build();
  }

  @Benchmark
  public Object setMap_wrapper() {
    var l = new Library();
    l.setName("x");
    l.setBooks(bookMap);
    return l.toScala();
  }

  @Benchmark
  public Object setMap_byHand() {
    List<Tuple2<String, example.library.Book>> entries = new ArrayList<>(bookList.size());
    for (var b : bookList) entries.add(new Tuple2<>(b.isbn(), b));
    return library.copy(
        scala.collection.immutable.Map.from(CollectionConverters.asScala(entries)),
        library.contacts(),
        library.loans(),
        library.name());
  }

  @Benchmark
  public Object setMap_scala() {
    return ScalaBaseline.library(books);
  }

  @Benchmark
  public int readFields_wrapper() {
    int sum = 0;
    for (var b : books) sum += Book.of(b).getPages();
    return sum;
  }

  @Benchmark
  public int readFields_scala() {
    return ScalaBaseline.pages(books);
  }

  @Benchmark
  public int readList_wrapper() {
    int sum = 0;
    for (String tag : Book.of(book).getTags()) sum += tag.length();
    return sum;
  }

  @Benchmark
  public int readList_byHand() {
    int sum = 0;
    for (String tag : CollectionConverters.asJava(book.tags())) sum += tag.length();
    return sum;
  }

  @Benchmark
  public int readList_scala() {
    return ScalaBaseline.tagLengths(book);
  }

  @Benchmark
  public int readMap_wrapper() {
    int sum = 0;
    for (Book b : Library.of(library).getBooks().values()) sum += b.getIsbn().length();
    return sum;
  }

  @Benchmark
  public int readMap_scala() {
    return ScalaBaseline.isbnLengths(library);
  }

  @Benchmark
  public int switchOnEnum_wrapper() {
    int count = 0;
    for (var b : books) {
      switch (Book.of(b).getGenre()) {
        case FICTION -> count++;
        default -> {}
      }
    }
    return count;
  }

  @Benchmark
  public int switchOnEnum_scala() {
    return ScalaBaseline.fictionCount(books);
  }
}
