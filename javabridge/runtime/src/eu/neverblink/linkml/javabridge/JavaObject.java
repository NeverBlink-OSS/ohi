package eu.neverblink.linkml.javabridge;

import java.time.DateTimeException;
import java.util.Arrays;

/**
 * The base of the generated Java classes. An object holds the Scala value that it was made from, if
 * there is one, and the fields that differ from it. It converts a field when it is first needed.
 *
 * <p>Like the Scala {@link Fields}, it numbers the fields of a class. A subclass starts with the
 * fields of its superclass.
 */
public abstract class JavaObject {
  /** Marks a field that still has the value of {@link #source}. */
  private static final Object UNREAD = new Object();

  private final Fields fields;
  private final Object source;
  private final Object[] values;

  /**
   * @param source the Scala value, or null for an object whose fields are all null
   */
  protected JavaObject(Fields fields, Object source) {
    this.fields = fields;
    this.source = source;
    this.values = new Object[fields.size()];
    if (source != null) Arrays.fill(values, UNREAD);
  }

  /**
   * Returns this object as a value of the Scala class. This is the value it was made from, if no
   * field was set and no field that can change, such as a list, was read.
   *
   * @throws IllegalStateException if a field that the Scala class needs is null
   * @throws IllegalArgumentException if the Scala class can't hold the value of a field
   */
  public abstract Object toScala();

  @SuppressWarnings("unchecked")
  protected final <T> T get(int field) {
    Object value = values[field];
    if (value == UNREAD) {
      value = fields.toJava(field, fields.read(field, source));
      // The caller may change it, so keep it to see the changes
      if (value != null && fields.isMutable(field)) values[field] = value;
    }
    return (T) value;
  }

  protected final void set(int field, Object value) {
    values[field] = value;
  }

  /** Sets a field to a Scala value. */
  protected final void init(int field, Object value) {
    values[field] = fields.toJava(field, value);
  }

  /** Returns the Scala value that this object was made from, or null if it may have changed. */
  @SuppressWarnings("unchecked")
  protected final <T> T unchanged() {
    for (Object value : values) {
      if (value != UNREAD) return null;
    }
    return (T) source;
  }

  /** Returns the Scala value of a field. */
  @SuppressWarnings("unchecked")
  protected final <T> T value(int field) {
    Object value = values[field];
    if (source == null) return (T) fields.toScala(field, value);
    Object original = fields.read(field, source);
    boolean same = value == UNREAD || fields.isUnchanged(field, original, value);
    return (T) (same ? original : fields.toScala(field, value));
  }

  /** Returns the Scala value of a field, or {@code whenNull} if the field is null. */
  protected final <T> T valueOr(int field, T whenNull) {
    return values[field] == null ? whenNull : value(field);
  }

  /**
   * Returns the value of a field to compare or print. This is the Scala value if there is no Java
   * one, such as for a time without an offset.
   */
  private Object readable(int field) {
    try {
      return get(field);
    } catch (DateTimeException | NumberFormatException e) {
      return fields.read(field, source);
    }
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || getClass() != o.getClass()) return false;
    JavaObject other = (JavaObject) o;
    return Arrays.equals(all(), other.all());
  }

  @Override
  public int hashCode() {
    return Arrays.hashCode(all());
  }

  @Override
  public String toString() {
    StringBuilder out = new StringBuilder(fields.className()).append('{');
    for (int i = 0; i < values.length; i++) {
      if (i > 0) out.append(", ");
      out.append(fields.name(i)).append('=').append(readable(i));
    }
    return out.append('}').toString();
  }

  private Object[] all() {
    Object[] result = new Object[values.length];
    for (int i = 0; i < result.length; i++) result[i] = readable(i);
    return result;
  }
}
