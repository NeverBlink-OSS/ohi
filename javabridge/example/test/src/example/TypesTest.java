package example;

import static org.junit.jupiter.api.Assertions.*;

import example.types.javaapi.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;

class TypesTest {
  private static final LocalDate DATE = LocalDate.of(2020, 1, 2);
  private static final OffsetDateTime DATE_TIME =
      OffsetDateTime.of(2020, 1, 2, 3, 0, 0, 0, ZoneOffset.UTC);
  private static final OffsetTime TIME = OffsetTime.of(3, 0, 0, 0, ZoneOffset.UTC);
  private static final BigDecimal DECIMAL =
      new BigDecimal("1234567890123456789012345678901234567890.5");

  private static Required required() {
    var r = new Required();
    r.setStringValue("a");
    r.setIntegerValue(1L);
    r.setBooleanValue(false);
    r.setFloatValue(1.1);
    r.setDoubleValue(2.5);
    r.setDecimalValue(DECIMAL);
    r.setTimeValue(TIME);
    r.setDateValue(DATE);
    r.setDatetimeValue(DATE_TIME);
    r.setDateOrDatetimeValue("2020-01-02");
    r.setUriorcurieValue("ex:a");
    r.setCurieValue("ex:b");
    r.setUriValue("https://example.org/c");
    r.setNcnameValue("n");
    r.setLangstringValue("text");
    r.setPercentValue(50L);
    r.setStringOrIntegerValue(7L);
    r.setUriOrTextValue("https://example.org/d");
    r.setColorValue(Color.LIGHT_BLUE);
    return r;
  }

  @Test
  void requiredFields() {
    var scala = required().toScala();
    assertEquals(1.1f, scala.floatValue());
    assertEquals("2020-01-02T03:00:00Z", scala.datetimeValue().value());
    assertEquals("03:00:00Z", scala.timeValue().value());
    assertEquals(7, scala.stringOrIntegerValue());
    assertEquals(
        new eu.neverblink.linkml.runtime.Uri("https://example.org/d"), scala.uriOrTextValue());

    Required r = Required.of(scala);
    assertEquals(required(), r);
    assertEquals(1.1, r.getFloatValue());
    assertEquals(DECIMAL, r.getDecimalValue());
    assertEquals(DATE_TIME, r.getDatetimeValue());
    assertEquals("ex:a", r.getUriorcurieValue());
    assertEquals(7L, r.getStringOrIntegerValue());
  }

  @Test
  void unionsTakeTheFirstTypeThatFits() {
    var r = required();
    r.setUriOrTextValue("ex:a");
    assertEquals(new eu.neverblink.linkml.runtime.Curie("ex:a"), r.toScala().uriOrTextValue());
    r.setUriOrTextValue("some text");
    assertEquals(
        new eu.neverblink.linkml.runtime.PlainText("some text"), r.toScala().uriOrTextValue());
    r.setUriOrTextValue(Map.of("en", "text"));
    assertEquals(Map.of("en", "text"), Required.of(r.toScala()).getUriOrTextValue());
    r.setUriOrTextValue(1L);
    assertThrows(IllegalArgumentException.class, r::toScala);
  }

  @Test
  void keepsTextThatWasOnlyRead() {
    var scala = required().toScala();
    var odd = new eu.neverblink.linkml.runtime.LinkmlDateTime("2020-01-02T03:00:00.000+00:00");
    var bad = new eu.neverblink.linkml.runtime.LinkmlDate("2020");
    var r =
        Required.of(
            new example.types.Required(
                scala.booleanValue(), scala.colorValue(), scala.curieValue(),
                scala.dateOrDatetimeValue(), bad, odd, scala.decimalValue(), scala.doubleValue(),
                scala.floatValue(), scala.integerValue(), scala.langstringValue(),
                scala.ncnameValue(), scala.percentValue(), scala.stringOrIntegerValue(),
                scala.stringValue(), scala.timeValue(), scala.uriOrTextValue(), scala.uriValue(),
                scala.uriorcurieValue()));
    assertEquals(DATE_TIME, r.getDatetimeValue().withOffsetSameInstant(ZoneOffset.UTC));
    assertThrows(DateTimeParseException.class, r::getDateValue);
    r.setStringValue("b");
    assertEquals(odd, r.toScala().datetimeValue());
    assertEquals(bad, r.toScala().dateValue());
  }

  @Test
  void keepsTextInListsThatWereOnlyRead() {
    var time = new eu.neverblink.linkml.runtime.LinkmlTime("03:00:00.000Z");
    var scala = MultivaluedBuilder.create().addTimeValue(time).build();
    var m = Multivalued.of(scala);
    assertEquals(List.of(TIME), m.getTimeValue());
    m.setStringValue(List.of("changed"));
    assertEquals(scala.timeValue(), m.toScala().timeValue());
    // After a change, all elements are written in the same way
    m.getTimeValue().add(TIME.plusHours(1));
    assertEquals("03:00:00Z", m.toScala().timeValue().apply(0).value());
    assertEquals("04:00:00Z", m.toScala().timeValue().apply(1).value());

    // A new list can replace one with text that isn't a time
    var bad = new eu.neverblink.linkml.runtime.LinkmlTime("later");
    m = Multivalued.of(MultivaluedBuilder.create().addTimeValue(bad).build());
    assertThrows(DateTimeParseException.class, m::getTimeValue);
    m.setTimeValue(List.of(TIME));
    assertEquals("03:00:00Z", m.toScala().timeValue().apply(0).value());
  }

  @Test
  void comparesAndPrintsTimesThatJavaCantRead() {
    var bad = new eu.neverblink.linkml.runtime.LinkmlTime("10:00:00");
    var scala = MultivaluedBuilder.create().addTimeValue(bad).stringValue("a").build();
    var m = Multivalued.of(scala);
    assertThrows(DateTimeParseException.class, m::getTimeValue);
    assertTrue(m.toString().contains("10:00:00"), m.toString());
    assertEquals(m, Multivalued.of(scala));
    assertEquals(m.hashCode(), Multivalued.of(scala).hashCode());
    m.setTimeValue(List.of(TIME));
    assertNotEquals(m, Multivalued.of(scala));
  }

  @Test
  void needsWhatASubclassRequires() {
    assertEquals(false, new Draft().getApproved());
    assertNull(Draft.of(new Draft().toScala()).getPages());
    var paper = new Paper();
    assertNull(paper.getApproved());
    paper.setApproved(false);
    paper.setPages(List.of());
    var missing = assertThrows(IllegalStateException.class, paper::toScala);
    assertEquals("Paper needs a value for 'title'", missing.getMessage());
    paper.setTitle("x");
    assertEquals(paper, Paper.of(paper.toScala()));
    paper.setPages(null);
    assertThrows(IllegalStateException.class, paper::toScala);
  }

  @Test
  void takesIntegerKeysFromTheMap() {
    var index = new Index();
    var missing = assertThrows(IllegalStateException.class, index::toScala);
    assertEquals("Index needs a value for 'items'", missing.getMessage());
    index.setItems(Map.of());
    assertEquals(Map.of(), Index.of(index.toScala()).getItems());

    var item = new Item();
    item.setOwner("Ann");
    index.setItems(Map.of("5", item, "6", item));
    var read = Index.of(index.toScala());
    assertEquals(5L, read.getItems().get("5").getNumber());
    assertEquals(6L, read.getItems().get("6").getNumber());
    // The object itself doesn't change
    assertNull(item.getNumber());
    index.setItems(Map.of("five", item));
    assertThrows(IllegalArgumentException.class, index::toScala);
    assertNull(item.getNumber());
  }

  @Test
  void optionalFields() {
    var empty = Optional.of(new Optional().toScala());
    assertNull(empty.getIntegerValue());
    assertNull(empty.getColorValue());
    // The Scala class can't tell false from a missing value
    assertEquals(false, empty.getBooleanValue());
    empty.setBooleanValue(null);
    assertFalse(empty.toScala().booleanValue());

    var o = new Optional();
    o.setIntegerValue(1L);
    o.setBooleanValue(true);
    o.setDoubleValue(2.0);
    o.setDecimalValue(DECIMAL);
    o.setStringOrIntegerValue("s");
    o.setColorValue(Color.COLOR);
    assertEquals(o, Optional.of(o.toScala()));
    o.setDecimalValue(null);
    assertTrue(o.toScala().decimalValue().isEmpty());
  }

  @Test
  void multivaluedFields() {
    var m = new Multivalued();
    m.setIntegerValue(List.of(1L, 2L, 3L));
    m.setDoubleValue(List.of(1.0, 2.0));
    m.setDecimalValue(List.of(DECIMAL));
    m.setDateValue(List.of(DATE));
    m.setUriorcurieValue(List.of("ex:a", "https://example.org/b"));
    m.setLangstringValue(List.of("a", Map.of("en", "b")));
    m.setStringOrIntegerValue(List.of(1L, "two"));
    m.setColorValue(List.of(Color._1ST, Color.COLOR));
    Multivalued read = Multivalued.of(m.toScala());
    assertEquals(m, read);
    assertEquals(6, read.getIntegerValue().stream().mapToLong(i -> i).sum());
    // Reading a list doesn't change it
    assertEquals(m.toScala(), read.toScala());
    assertEquals("a \"quoted\" \\ value", Color.A_QUOTED_VALUE.getValue());
  }

  @Test
  void namesThatAreTaken() {
    var names = new Names();
    names.setAbstract_("a");
    names.setClass_("c");
    names.setType("t");
    names.setJava("j");
    names.setItem(List.of("i"));
    names.setAddItem("k");
    var read = Names.of(names.toScala());
    assertEquals("a", read.getAbstract_());
    assertEquals("c", read.getClass_());
    assertEquals("k", read.getAddItem());
    assertEquals(names, read);
  }

  @Test
  void defaults() {
    var d = new Defaults();
    assertEquals("hello", d.getText());
    assertEquals(10L, d.getCount());
    assertEquals(20L, d.getNeededCount());
    assertThrows(IllegalStateException.class, d::toScala);
    d.setNeededList(List.of());
    assertEquals(List.of(), Defaults.of(d.toScala()).getNeededList());
    // A null is no value, unless the Scala class needs one
    d.setCount(null);
    d.setNeededCount(null);
    var scala = d.toScala();
    assertTrue(scala.count().isEmpty());
    assertEquals(20, scala.neededCount());
  }

  @Test
  void inheritance() {
    var circle = new Circle();
    circle.setRadius(1.5);
    var ring = new Ring();
    ring.setId("ex:r");
    assertEquals("Circle", circle.getKind());
    assertEquals("Ring", ring.getKind());
    var drawing = new Drawing();
    drawing.setShapes(Map.of("ex:c", circle, "ex:r", ring));
    drawing.setCircles(Map.of("ex:r", ring));
    drawing.setMainShape(ring);

    var read = Drawing.of(drawing.toScala());
    assertNull(circle.getId());
    circle.setId("ex:c");
    assertEquals(drawing, read);
    Shape first = read.getShapes().get("ex:c");
    assertEquals("ex:c", first.getId());
    assertEquals(Circle.class, first.getClass());
    assertEquals(1.5, ((Circle) first).getRadius());
    assertEquals(Ring.class, read.getMainShape().getClass());
  }

  @Test
  void mixins() {
    var item = new Item();
    item.setNumber(5L);
    item.setOwner("Ann");
    item.setLabel("a");
    var other = new Item();
    other.setNumber(6L);
    other.setOwner("Bob");
    other.setLabel("b");
    var shelf = new Shelf();
    shelf.setLabelled(List.of(item, other));
    shelf.setOwned(item);
    // A reference has the type of the identifier
    shelf.setFirst(5L);
    var read = Shelf.of(shelf.toScala());
    assertEquals(shelf, read);
    assertEquals(
        List.of("a", "b"), read.getLabelled().stream().map(HasLabel::getLabel).toList());
    assertInstanceOf(Item.class, HasOwner.of(item.toScala()));
    assertEquals(5L, read.getFirst());
  }

  @Test
  void rejectsASubclassThatTheFieldCantHold() {
    var shelf = new Shelf();
    shelf.setBox(new Crate());
    var wrong = assertThrows(IllegalArgumentException.class, shelf::toScala);
    assertEquals("Shelf.box: takes a BoxImpl, not a Crate", wrong.getMessage());
    shelf.setBox(new Box());
    assertEquals(new Box(), Shelf.of(shelf.toScala()).getBox());
  }

  @Test
  void anyValues() {
    var value =
        Map.of(
            "text", "true",
            "list", Arrays.asList(1L, 2.5, false, null, "", "a\nb"),
            "large", new java.math.BigInteger("123456789012345678901234567890"));
    var shelf = new Shelf();
    BiConsumer<Object, Object> check =
        (set, expected) -> {
          shelf.setAnything(set);
          assertEquals(expected, Shelf.of(shelf.toScala()).getAnything());
        };
    check.accept(value, value);
    check.accept("text", "text");
    check.accept("null", "null");
    check.accept(1, 1L);
    check.accept(List.of(), List.of());
    shelf.setAnything(new Object());
    assertThrows(IllegalArgumentException.class, shelf::toScala);
    shelf.setAnything(null);
    shelf.setAnythings(List.of("a", 1L));
    assertEquals(List.of("a", 1L), Shelf.of(shelf.toScala()).getAnythings());
  }
}
