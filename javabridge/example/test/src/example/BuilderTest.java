package example;

import static org.junit.jupiter.api.Assertions.*;

import eu.neverblink.linkml.runtime.*;
import example.library.Book;
import example.library.Library;
import example.library.javaapi.BookBuilder;
import example.library.javaapi.BookLoanBuilder;
import example.library.javaapi.ContactBuilder;
import example.library.javaapi.Genre;
import example.library.javaapi.LibraryBuilder;
import example.library.javaapi.RoomLoanBuilder;
import example.types.javaapi.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import scala.jdk.javaapi.CollectionConverters;

/** Builds Scala values with the builders, and reads them with the wrappers. */
class BuilderTest {
  private static final Book DUNE =
      BookBuilder.create()
          .isbn("1")
          .title("Dune")
          .pages(412)
          .genre(Genre.FICTION)
          .published(LocalDate.of(1965, 8, 1))
          .tags("desert", "spice")
          .build();

  private static example.library.javaapi.Book read(Book book) {
    return example.library.javaapi.Book.of(book);
  }

  private static example.library.javaapi.Library read(Library library) {
    return example.library.javaapi.Library.of(library);
  }

  @Test
  void buildsWhatTheWrapperReads() {
    var book = read(DUNE);
    assertEquals("1", book.getIsbn());
    assertEquals("Dune", book.getTitle());
    assertEquals(412L, book.getPages());
    assertEquals(Genre.FICTION, book.getGenre());
    assertEquals(LocalDate.of(1965, 8, 1), book.getPublished());
    assertEquals(List.of("desert", "spice"), book.getTags());
    assertNull(book.getSequelOf());
    // The same as with setters
    var other = new example.library.javaapi.Book();
    other.setIsbn("1");
    other.setTitle("Dune");
    other.setPages(412L);
    other.setGenre(Genre.FICTION);
    other.setPublished(LocalDate.of(1965, 8, 1));
    other.setTags(List.of("desert", "spice"));
    assertEquals(DUNE, other.toScala());
  }

  @Test
  void buildsWrappers() {
    example.library.javaapi.Book book = BookBuilder.from(DUNE).isbn("2").buildWrapped();
    assertEquals("2", book.getIsbn());
    book.getTags().add("politics");
    assertEquals(List.of("desert", "spice", "politics"), read(book.toScala()).getTags());

    // `Circle` is an abstract class in Scala, with a case class `CircleImpl`
    Circle circle = CircleBuilder.create().id("ex:c").radius(1.5).buildWrapped();
    assertEquals(1.5, circle.getRadius());
    var noTitle = BookBuilder.create().isbn("1");
    assertThrows(IllegalStateException.class, noTitle::buildWrapped);
  }

  @Test
  void changesACopy() {
    Book sequel =
        BookBuilder.from(DUNE)
            .isbn("2")
            .title("Dune Messiah")
            .pages(java.util.Optional.empty())
            .sequelOf("1")
            .addTags("politics")
            .build();
    assertNull(read(sequel).getPages());
    assertEquals("1", read(sequel).getSequelOf());
    assertEquals(List.of("desert", "spice", "politics"), read(sequel).getTags());
    assertEquals(DUNE.genre(), sequel.genre());
    // The original stays the same
    assertEquals(List.of("desert", "spice"), read(DUNE).getTags());
    assertEquals(DUNE, BookBuilder.from(DUNE).build());
  }

  @Test
  void clearsOptionalFieldsWithNull() {
    String noReference = null;
    Genre noGenre = null;
    LocalDate noDate = null;
    Book book =
        BookBuilder.from(DUNE).sequelOf(noReference).genre(noGenre).published(noDate).build();
    assertTrue(book.sequelOf().isEmpty());
    assertTrue(book.genre().isEmpty());
    assertTrue(book.published().isEmpty());
  }

  @Test
  void clearsNumbersListsAndMapsWithNull() {
    Integer noPages = null;
    java.util.Optional<Integer> noOptional = null;
    // A wrapper returns null for an empty list
    List<String> noTags = read(BookBuilder.create().isbn("2").title("x").build()).getTags();
    assertNull(noTags);
    Book book = BookBuilder.from(DUNE).pages(noPages).tags(noTags).build();
    assertTrue(book.pages().isEmpty());
    assertTrue(book.tags().isEmpty());
    assertEquals(412, BookBuilder.from(book).pages(Integer.valueOf(412)).build().pages().get());
    assertTrue(BookBuilder.from(DUNE).pages(noOptional).build().pages().isEmpty());
    assertTrue(BookBuilder.from(DUNE).tags((String[]) null).build().tags().isEmpty());

    Map<String, Book> noMap = null;
    List<Book> noList = null;
    var library = LibraryBuilder.create().name("x").addBooks(DUNE);
    assertTrue(library.books(noMap).build().books().isEmpty());
    assertTrue(library.addBooks(DUNE).books(noList).build().books().isEmpty());

    Boolean noBoolean = null;
    var approved = DraftBuilder.create().approved(true).build();
    assertTrue(approved.approved());
    assertFalse(DraftBuilder.from(approved).approved(noBoolean).build().approved());

    List<Integer> noNeededList = null;
    var isNull =
        assertThrows(
            NullPointerException.class, () -> DefaultsBuilder.create().neededList(noNeededList));
    assertEquals("'neededList' can't be null", isNull.getMessage());
  }

  @Test
  void rejectsNullInListsAndMaps() {
    var book = BookBuilder.from(DUNE);
    String noTag = null;
    Book noBook = null;
    var withNull = Arrays.asList("a", null);
    var isNull = assertThrows(NullPointerException.class, () -> book.tags(withNull));
    assertEquals("'tags' can't contain null", isNull.getMessage());
    assertThrows(NullPointerException.class, () -> book.tags("a", null));
    assertThrows(NullPointerException.class, () -> book.addTags(noTag));
    var library = LibraryBuilder.create().name("x");
    var mapWithNull = new HashMap<String, Book>();
    mapWithNull.put("1", null);
    assertThrows(NullPointerException.class, () -> library.books(mapWithNull));
    assertThrows(NullPointerException.class, () -> library.books(Arrays.asList(DUNE, null)));
    assertThrows(NullPointerException.class, () -> library.addBooks(noBook));
    assertThrows(NullPointerException.class, () -> library.addContacts("loans", null));
    assertThrows(NullPointerException.class, () -> library.addContacts(null, "123"));
    // The builder still has the old values
    assertEquals(DUNE, book.build());
    assertTrue(library.build().books().isEmpty());
  }

  @Test
  void needsWhatASubclassRequires() {
    assertTrue(DraftBuilder.create().build().title().isEmpty());
    var paper = PaperBuilder.create();
    var missing = assertThrows(IllegalStateException.class, paper::build);
    assertTrue(missing.getMessage().startsWith("Paper needs a value for "), missing.getMessage());
    paper.approved(false).pages(List.of());
    missing = assertThrows(IllegalStateException.class, paper::build);
    assertEquals("Paper needs a value for 'title'", missing.getMessage());
    paper.title(java.util.Optional.empty());
    assertThrows(IllegalStateException.class, paper::build);
    assertEquals("x", paper.title("x").buildWrapped().getTitle());
  }

  @Test
  void rejectsMissingAndNullValues() {
    var noTitle = BookBuilder.create().isbn("1");
    var missing = assertThrows(IllegalStateException.class, noTitle::build);
    assertEquals("Book needs a value for 'title'", missing.getMessage());
    var noHours = RoomLoanBuilder.create().borrower("Ann");
    missing = assertThrows(IllegalStateException.class, noHours::build);
    assertEquals("RoomLoan needs a value for 'hours'", missing.getMessage());
    assertEquals(0, noHours.hours(0).build().hours());

    var isNull = assertThrows(NullPointerException.class, () -> noTitle.isbn(null));
    assertEquals("'isbn' can't be null", isNull.getMessage());
    String title = null;
    assertThrows(NullPointerException.class, () -> noTitle.title(title));
  }

  @Test
  void keysMapsByIdentifier() {
    Book second = BookBuilder.from(DUNE).isbn("2").build();
    Library library =
        LibraryBuilder.create()
            .name("City library")
            .books(List.of(second, DUNE))
            .addContacts("loans", "123")
            .addContacts(ContactBuilder.create().department("rooms").phone("456").build())
            .loans(
                BookLoanBuilder.create().borrower("Ann").book("1").build(),
                RoomLoanBuilder.create().borrower("Bob").hours(2).build())
            .build();
    assertEquals(List.of("2", "1"), List.copyOf(read(library).getBooks().keySet()));
    assertSame(DUNE, read(library).getBooks().get("1").toScala());
    assertEquals("123", read(library).getContacts().get("loans").getPhone());
    assertEquals("rooms", read(library).getContacts().get("rooms").getDepartment());
    assertEquals(
        List.of("Ann", "Bob"),
        read(library).getLoans().stream().map(l -> l.getBorrower()).toList());

    var byKey = LibraryBuilder.from(library).books(Map.of("x", DUNE)).build();
    assertEquals(Map.of("x", read(DUNE)), read(byKey).getBooks());
  }

  @Test
  void keepsBuiltValuesWhenTheBuilderChanges() {
    var tags = new ArrayList<>(List.of("a"));
    var builder = BookBuilder.from(DUNE).tags(tags);
    Book first = builder.build();
    tags.set(0, "changed");
    Book second = builder.addTags("b").build();
    Book third = builder.addTags("c").build();
    assertEquals(List.of("a"), read(first).getTags());
    assertEquals(List.of("a", "b"), read(second).getTags());
    assertEquals(List.of("a", "b", "c"), read(third).getTags());

    var library = LibraryBuilder.create().name("x").addBooks(DUNE);
    Library one = library.build();
    library.addBooks(BookBuilder.from(DUNE).isbn("2").build()).build();
    assertEquals(1, one.books().size());
  }

  @Test
  void mapsWorkAsScalaMaps() {
    Book second = BookBuilder.from(DUNE).isbn("2").build();
    var books = LibraryBuilder.create().name("x").books(List.of(second, DUNE)).build().books();
    var same =
        scala.collection.immutable.Map.from(
            CollectionConverters.asScala(Map.of("1", DUNE, "2", second)));
    assertEquals(same, books);
    assertEquals(books, same);
    assertEquals(same.hashCode(), books.hashCode());
    assertTrue(books.get("3").isEmpty());
    assertFalse(books.contains("3"));
    // Changes give a new map in the same order
    assertEquals("2,1,3", books.updated("3", DUNE).keys().mkString(","));
    assertEquals("1", books.removed("2").keys().mkString(","));
    assertEquals("2,1", books.keys().mkString(","));
  }

  @Test
  void takesJavaAndScalaTypes() {
    var decimal = new BigDecimal("1234567890123456789012345678901234567890.5");
    var m =
        MultivaluedBuilder.create()
            .integerValue(1, 2)
            .addIntegerValue(3)
            .doubleValue(List.of(1.0, 2.0))
            .decimalValue(decimal)
            .dateValue(LocalDate.of(2020, 1, 2))
            .uriorcurieValue("ex:a", "https://example.org/b")
            .langstringValue("a", "b")
            .addStringOrIntegerValue(1)
            .addStringOrIntegerValue("two")
            .colorValue(Color._1ST, Color.COLOR)
            .addColorValue(Color.LIGHT_BLUE.toScala())
            .build();
    var read = Multivalued.of(m);
    assertEquals(List.of(1L, 2L, 3L), read.getIntegerValue());
    assertEquals(List.of(decimal), read.getDecimalValue());
    assertEquals(new Curie("ex:a"), m.uriorcurieValue().apply(0));
    assertEquals(new Uri("https://example.org/b"), m.uriorcurieValue().apply(1));
    assertEquals(List.of(1L, "two"), read.getStringOrIntegerValue());
    assertEquals(List.of(Color._1ST, Color.COLOR, Color.LIGHT_BLUE), read.getColorValue());
  }

  @Test
  void unionsTakeWhatTheWrapperReturns() {
    var m =
        MultivaluedBuilder.create()
            .stringOrIntegerValue(List.of(1L, "two", 3))
            .addUriOrTextValue("https://example.org/a")
            .addUriOrTextValue("some text")
            .addUriOrTextValue(Map.of("en", "text"))
            .addUriOrTextValue(new Curie("ex:b"))
            .build();
    assertEquals(new Uri("https://example.org/a"), m.uriOrTextValue().apply(0));
    assertEquals(new PlainText("some text"), m.uriOrTextValue().apply(1));
    var read = Multivalued.of(m);
    assertEquals(List.of(1L, "two", 3L), read.getStringOrIntegerValue());
    assertEquals(
        List.of("https://example.org/a", "some text", Map.of("en", "text"), "ex:b"),
        read.getUriOrTextValue());
    var copy =
        MultivaluedBuilder.create()
            .stringOrIntegerValue(read.getStringOrIntegerValue())
            .uriOrTextValue(read.getUriOrTextValue());
    assertEquals(m, copy.build());

    var optional = OptionalBuilder.create().stringOrIntegerValue(java.util.Optional.of(1L));
    assertEquals(1L, optional.buildWrapped().getStringOrIntegerValue());
    Object nothing = null;
    assertNull(optional.stringOrIntegerValue(nothing).buildWrapped().getStringOrIntegerValue());
    var wrong =
        assertThrows(
            IllegalArgumentException.class, () -> optional.stringOrIntegerValue(3_000_000_000L));
    assertEquals(
        "expected a String or a Long in the range of an int, not Long 3000000000",
        wrong.getMessage());
  }

  @Test
  void unionsOfTheSameScalaType() {
    var u =
        UnionsBuilder.create()
            .contact("a@example.org")
            .contacts("123", "b@example.org")
            .link("ex:a")
            .links(List.of("ex:b", "https://example.org/c"))
            .build();
    assertEquals(new Curie("ex:a"), u.link());
    var read = Unions.of(u);
    assertEquals("a@example.org", read.getContact());
    assertEquals(List.of("123", "b@example.org"), read.getContacts());
    assertEquals(List.of("ex:b", "https://example.org/c"), read.getLinks());
  }

  @Test
  void namesThatAreTaken() {
    // `NamesBuilder` is a class of the schema
    var names =
        Names.of(
            NamesBuilder_.create()
                .abstract_("a")
                .type("t")
                .class_("c")
                .build_("b")
                .java("j")
                .item("i")
                .addItem_("k")
                .addItem("other field")
                .build());
    assertEquals("a", names.getAbstract_());
    assertEquals("t", names.getType());
    assertEquals("c", names.getClass_());
    assertEquals("b", names.getBuild());
    assertEquals(List.of("i", "k"), names.getItem());
    assertEquals("other field", names.getAddItem());
  }

  @Test
  void defaults() {
    var builder = DefaultsBuilder.create();
    assertThrows(IllegalStateException.class, builder::build);
    var d = Defaults.of(builder.addNeededList(1).addNeededList(2).build());
    assertEquals("hello", d.getText());
    assertEquals(20L, d.getNeededCount());
    assertEquals(List.of(1L, 2L), d.getNeededList());
  }

  @Test
  void inheritance() {
    var circle = CircleBuilder.create().id("ex:c").radius(1.5).build();
    var ring = RingBuilder.create().id("ex:r").build();
    var drawing =
        Drawing.of(
            DrawingBuilder.create()
                .addShapes(circle)
                .addShapes(ring)
                .circles(List.of(ring))
                .mainShape(ring)
                .build());
    assertSame(circle, drawing.getShapes().get("ex:c").toScala());
    assertInstanceOf(Ring.class, drawing.getMainShape());
    assertEquals("ex:r", drawing.getCircles().get("ex:r").getId());
  }
}
