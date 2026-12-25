package example;

import static org.junit.jupiter.api.Assertions.*;

import example.library.javaapi.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LibraryTest {
  private static Book dune() {
    var book = new Book();
    book.setIsbn("1");
    book.setTitle("Dune");
    book.setPages(412L);
    book.setGenre(Genre.FICTION);
    book.setPublished(LocalDate.of(1965, 8, 1));
    book.setTags(new ArrayList<>(List.of("desert", "spice")));
    return book;
  }

  private static Library library() {
    var phone = new Contact();
    phone.setPhone("123");
    var bookLoan = new BookLoan();
    bookLoan.setBorrower("Ann");
    bookLoan.setBook("1");
    var roomLoan = new RoomLoan();
    roomLoan.setBorrower("Bob");
    roomLoan.setHours(2L);

    var library = new Library();
    library.setName("City library");
    library.setBooks(new LinkedHashMap<>(Map.of("1", dune())));
    library.setContacts(new HashMap<>(Map.of("loans", phone)));
    library.setLoans(new ArrayList<>(List.of(bookLoan, roomLoan)));
    return library;
  }

  @Test
  void convertsToScalaAndBack() {
    example.library.Book scala = dune().toScala();
    assertEquals("1", scala.isbn());
    assertEquals("Dune", scala.title().plain());
    assertEquals(412, scala.pages().get());
    assertEquals("1965-08-01", scala.published().get().value());

    Book book = Book.of(scala);
    assertEquals("1", book.getIsbn());
    assertEquals("Dune", book.getTitle());
    assertEquals(412L, book.getPages());
    assertEquals(Genre.FICTION, book.getGenre());
    assertEquals(LocalDate.of(1965, 8, 1), book.getPublished());
    assertEquals(List.of("desert", "spice"), book.getTags());
    assertNull(book.getSequelOf());
    assertEquals(dune(), book);
    assertEquals(dune().hashCode(), book.hashCode());
    assertEquals(scala, book.toScala());
  }

  @Test
  void startsEmpty() {
    var book = new Book();
    assertNull(book.getTitle());
    assertNull(book.getPages());
    assertNull(book.getTags());
    assertEquals(
        "Book{genre=null, isbn=null, pages=null, published=null, sequelOf=null, tags=null,"
            + " title=null}",
        book.toString());
    var library = Library.of(emptyLibrary().toScala());
    assertNull(library.getBooks());
    assertNull(library.getLoans());
  }

  private static Library emptyLibrary() {
    var library = new Library();
    library.setName("x");
    return library;
  }

  @Test
  void changesDontReachTheScalaValue() {
    example.library.Book scala = dune().toScala();
    Book book = Book.of(scala);
    assertEquals(412L, book.getPages());
    assertSame(scala, book.toScala());
    book.getTags().add("politics");
    book.setPages(null);
    book.setSequelOf("0");
    var changed = book.toScala();
    assertEquals(List.of("desert", "spice", "politics"), Book.of(changed).getTags());
    assertTrue(changed.pages().isEmpty());
    assertEquals("0", changed.sequelOf().get().value());
    // The first value, and the one that `toScala` returned, stay the same
    assertEquals(dune().toScala(), scala);
    book.getTags().clear();
    assertEquals(3, changed.tags().size());
    assertTrue(book.toScala().tags().isEmpty());
  }

  @Test
  void changesNestedObjects() {
    example.library.Library scala = library().toScala();
    Library library = Library.of(scala);
    library.getBooks().get("1").setTitle("Dune, again");
    library.getLoans().get(0).setBorrower("Cid");
    library.getLoans().remove(1);
    var changed = library.toScala();
    assertEquals("Dune, again", changed.books().apply("1").title().plain());
    assertEquals("Cid", changed.loans().head().borrower());
    assertEquals(1, changed.loans().size());
    // What didn't change is not copied
    assertSame(scala.contacts(), changed.contacts());
    assertEquals(library().toScala(), scala);
  }

  @Test
  void keepsSubclasses() {
    Library library = Library.of(library().toScala());
    var hours = new ArrayList<Long>();
    for (Loan loan : library.getLoans()) {
      if (loan instanceof RoomLoan) hours.add(((RoomLoan) loan).getHours());
    }
    assertEquals(List.of(2L), hours);
    assertEquals("BookLoan{borrower=Ann, book=1}", library.getLoans().get(0).toString());
  }

  @Test
  void takesTheKeyFromTheMap() {
    Library library = Library.of(library().toScala());
    assertEquals("loans", library.getContacts().get("loans").getDepartment());
    // An object that has a key keeps it
    library.setBooks(Map.of("x", dune()));
    var book = library.toScala().books().apply("x");
    assertEquals("1", book.isbn());
  }

  @Test
  void rejectsWhatScalaCantHold() {
    var noTitle = dune();
    noTitle.setTitle(null);
    var missing = assertThrows(IllegalStateException.class, noTitle::toScala);
    assertEquals("Book needs a value for 'title'", missing.getMessage());

    var library = emptyLibrary();
    library.setBooks(Map.of("1", noTitle));
    missing = assertThrows(IllegalStateException.class, library::toScala);
    assertEquals("Library.books: Book needs a value for 'title'", missing.getMessage());

    var tooLong = dune();
    tooLong.setPages(3_000_000_000L);
    library.setBooks(Map.of("1", tooLong));
    var wrong = assertThrows(IllegalArgumentException.class, library::toScala);
    assertEquals(
        "Library.books: Book.pages: expected a Long in the range of an int, not Long 3000000000",
        wrong.getMessage());

    var nullTag = dune();
    nullTag.setTags(Arrays.asList("a", null));
    wrong = assertThrows(IllegalArgumentException.class, nullTag::toScala);
    assertEquals("Book.tags: contains null", wrong.getMessage());

    var numberTitle = dune();
    numberTitle.setTitle(1L);
    assertThrows(IllegalArgumentException.class, numberTitle::toScala);
    assertThrows(NullPointerException.class, () -> Book.of(null));
    assertThrows(NullPointerException.class, () -> Loan.of(null));
  }

  @Test
  void holdsTextsByLanguage() {
    var book = dune();
    book.setTitle(new LinkedHashMap<>(Map.of("en", "Dune", "pl", "Diuna")));
    Book read = Book.of(book.toScala());
    assertEquals(Map.of("en", "Dune", "pl", "Diuna"), read.getTitle());
    book.setTitle(Map.of());
    assertThrows(IllegalArgumentException.class, book::toScala);
    book.setTitle(Map.of("en", 1));
    assertThrows(IllegalArgumentException.class, book::toScala);
  }

  @Test
  void enumsWorkLikeJavaEnums() {
    String kind =
        switch (dune().getGenre()) {
          case FICTION -> "made up";
          case NON_FICTION, HISTORY -> "real";
        };
    assertEquals("made up", kind);
    var counts = new EnumMap<Genre, Integer>(Genre.class);
    counts.put(Genre.HISTORY, 1);
    assertEquals(Map.of(Genre.HISTORY, 1), counts);
    for (Genre value : Genre.values()) {
      assertSame(value, Genre.of(value.toScala()));
      assertSame(value, Genre.fromValue(value.getValue()));
      assertSame(value, Genre.valueOf(value.name()));
    }
    assertEquals("non-fiction", Genre.NON_FICTION.toString());
    var wrong = assertThrows(IllegalArgumentException.class, () -> Genre.fromValue("NON_FICTION"));
    assertEquals("not a value of Genre: NON_FICTION", wrong.getMessage());
  }
}
