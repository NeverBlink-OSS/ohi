package eu.neverblink.linkml.proto

/** Reads and writes values of `A` as protobuf messages, in the binary wire format.
  *
  * The protobuf schema of the messages is the one that the protobuf generator writes for the same
  * LinkML schema. Decoding checks what that schema can't say: required slots, the values of enums,
  * and the type designator of a polymorphic value.
  */
trait ProtoCodec[A] {

  /** Reads the fields of a message up to the reader's limit. */
  def readMessage(r: ProtoReader): A

  /** Writes the fields of the message of `x`, without a tag or length. */
  def writeMessage(x: A, w: ProtoWriter): Unit

  /** The value of a whole message. */
  def decode(bytes: Array[Byte]): A = readMessage(new ProtoReader(bytes))

  def encode(x: A): Array[Byte] = {
    val w = new ProtoWriter()
    writeMessage(x, w)
    w.toByteArray
  }
}

object ProtoCodec {
  def apply[A](using c: ProtoCodec[A]): ProtoCodec[A] = c
}
