package eu.neverblink.linkml.proto

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import org.scalatestplus.scalacheck.ScalaCheckPropertyChecks
import org.virtuslab.yaml.{Node, StringNode}

import scala.collection.immutable.VectorMap

/** The wire format reader and writer, with bytes as protobuf's own implementations write them. */
class WireSpec extends AnyWordSpec, Matchers, ScalaCheckPropertyChecks {

  private def hex(s: String): Array[Byte] =
    s.split(' ').filter(_.nonEmpty).map(Integer.parseInt(_, 16).toByte)

  private def show(b: Array[Byte]): String = b.map(x => f"${x & 0xff}%02x").mkString(" ")

  private def written(f: ProtoWriter => Unit): String = {
    val w = new ProtoWriter(16)
    f(w)
    show(w.toByteArray)
  }

  /** Returns a reader of what `f` writes. */
  private def readerOf(f: ProtoWriter => Unit): ProtoReader = {
    val w = new ProtoWriter(16)
    f(w)
    new ProtoReader(w.toByteArray)
  }

  /** Returns `s` with each lone surrogate replaced by `?`, as the writer writes it. */
  private def withoutLoneSurrogates(s: String): String = {
    val sb = new StringBuilder
    var i = 0
    while (i < s.length) {
      val c = s.charAt(i)
      val pair = i + 1 < s.length && Character.isLowSurrogate(s.charAt(i + 1))
      if (Character.isHighSurrogate(c) && pair) {
        sb.append(c).append(s.charAt(i + 1))
        i += 2
      } else {
        sb.append(if (Character.isSurrogate(c)) '?' else c)
        i += 1
      }
    }
    sb.toString
  }

  /** Returns the bytes of `depth` messages, each nested as field 1 of the one around it. */
  private def nestedMessages(depth: Int): Array[Byte] = {
    val w = new ProtoWriter()
    val starts = (1 to depth).map { _ =>
      w.writeTag(1, WireType.Len)
      w.beginLen()
    }
    starts.reverse.foreach(w.endLen)
    w.toByteArray
  }

  "ProtoWriter" should {
    "write varints" in {
      written(_.writeVarint32(1)) shouldBe "01"
      written(_.writeVarint32(150)) shouldBe "96 01"
      written(_.writeVarint32(-1)) shouldBe "ff ff ff ff 0f"
      written(_.writeVarint64(Long.MaxValue)) shouldBe "ff ff ff ff ff ff ff ff 7f"
    }
    "write a negative int32 as ten bytes" in {
      written(_.writeInt32(-1)) shouldBe "ff ff ff ff ff ff ff ff ff 01"
      written(_.writeInt32(Int.MinValue)) shouldBe "80 80 80 80 f8 ff ff ff ff 01"
    }
    "write fixed-width values little-endian" in {
      written(_.writeFixed32(1)) shouldBe "01 00 00 00"
      written(_.writeDouble(1.0)) shouldBe "00 00 00 00 00 00 f0 3f"
      written(_.writeFloat(1.0f)) shouldBe "00 00 80 3f"
    }
    "write strings as UTF-8" in {
      written(_.writeString("hi")) shouldBe "02 68 69"
      written(_.writeString("é")) shouldBe "02 c3 a9"
      written(_.writeString("€")) shouldBe "03 e2 82 ac"
      written(_.writeString("\ud83d\ude00")) shouldBe "04 f0 9f 98 80"
      // A lone surrogate has no UTF-8 form
      written(_.writeString("\ud83d")) shouldBe "01 3f"
    }
    "write the length of a nested message before it, whatever its size" in {
      for size <- Seq(0, 1, 127, 128, 300, 20000, 3000000) do {
        val w = new ProtoWriter(16)
        w.writeTag(1, WireType.Len)
        val start = w.beginLen()
        (0 until size).foreach(_ => w.writeBool(true))
        w.endLen(start)
        w.writeTag(2, WireType.Varint)
        w.writeVarint32(7)
        val r = new ProtoReader(w.toByteArray)
        r.readTag() shouldBe ((1 << 3) | WireType.Len)
        val old = r.pushLimit()
        var n = 0
        while (!r.atEnd) {
          r.readBool() shouldBe true
          n += 1
        }
        r.popLimit(old)
        n shouldBe size
        r.readTag() shouldBe ((2 << 3) | WireType.Varint)
        r.readVarint32() shouldBe 7
        r.atEnd shouldBe true
      }
    }
  }

  "ProtoReader" should {
    "read what the writer writes" in {
      val w = new ProtoWriter()
      w.writeInt32(-5)
      w.writeInt32(Int.MaxValue)
      w.writeDouble(-0.25)
      w.writeFloat(3.5f)
      w.writeString("naïve ✓ \ud83d\ude00")
      w.writeBool(false)
      val r = new ProtoReader(w.toByteArray)
      r.readInt32() shouldBe -5
      r.readInt32() shouldBe Int.MaxValue
      r.readDouble() shouldBe -0.25
      r.readFloat() shouldBe 3.5f
      r.readString() shouldBe "naïve ✓ \ud83d\ude00"
      r.readBool() shouldBe false
      r.atEnd shouldBe true
    }
    "read the values that the writer writes, for all inputs" in {
      forAll((i: Int) => readerOf(_.writeVarint32(i)).readVarint32() shouldBe i)
      forAll((l: Long) => readerOf(_.writeVarint64(l)).readVarint64() shouldBe l)
      forAll((i: Int) => readerOf(_.writeInt32(i)).readInt32() shouldBe i)
      forAll { (f: Float) =>
        val read = readerOf(_.writeFloat(f)).readFloat()
        java.lang.Float.floatToIntBits(read) shouldBe java.lang.Float.floatToIntBits(f)
      }
      forAll { (d: Double) =>
        val read = readerOf(_.writeDouble(d)).readDouble()
        java.lang.Double.doubleToLongBits(read) shouldBe java.lang.Double.doubleToLongBits(d)
      }
      forAll { (s: String) =>
        val r = readerOf(_.writeString(s))
        r.readString() shouldBe withoutLoneSurrogates(s)
        r.atEnd shouldBe true
      }
    }
    "read an int32 as the low 32 bits of the varint" in {
      readerOf(_.writeVarint64((1L << 40) + 5)).readInt32() shouldBe 5
      readerOf(_.writeVarint64(0xffffffffL)).readInt32() shouldBe -1
    }
    "read every boolean other than 0 as true" in {
      new ProtoReader(hex("00")).readBool() shouldBe false
      new ProtoReader(hex("01")).readBool() shouldBe true
      new ProtoReader(hex("02")).readBool() shouldBe true
      new ProtoReader(hex("ff ff ff ff ff ff ff ff ff 01")).readBool() shouldBe true
    }
    "reject invalid UTF-8" in {
      for bad <- Seq("01 80", "02 c0 80", "03 ed a0 80", "04 f4 90 80 80", "02 c3") do
        an[ProtoDecodeError] should be thrownBy new ProtoReader(hex(bad)).readString()
    }
    "reject values cut short" in {
      an[ProtoDecodeError] should be thrownBy new ProtoReader(hex("96")).readVarint64()
      an[ProtoDecodeError] should be thrownBy new ProtoReader(hex("01 00")).readFixed32()
      an[ProtoDecodeError] should be thrownBy new ProtoReader(hex("05 61 62")).readString()
    }
    "reject a varint longer than ten bytes" in {
      an[ProtoDecodeError] should be thrownBy
        new ProtoReader(hex("ff ff ff ff ff ff ff ff ff ff 01")).readVarint64()
    }
    "skip fields of every wire type, and groups" in {
      // varint, 64-bit, length-delimited, 32-bit, then a group with a varint in it, then field 9
      val bytes =
        hex("08 96 01 11 01 02 03 04 05 06 07 08 1a 02 61 62 25 01 02 03 04 2b 08 01 2c 48 07")
      val r = new ProtoReader(bytes)
      for _ <- 1 to 5 do r.skip(r.readTag())
      r.readTag() shouldBe ((9 << 3) | WireType.Varint)
      r.readVarint32() shouldBe 7
      r.atEnd shouldBe true
    }
    "not read past the end of a nested message" in {
      // A message of length 2 whose content claims a string of length 5
      val r = new ProtoReader(hex("0a 02 0a 05 61 62 63 64 65"))
      r.readTag()
      val old = r.pushLimit()
      r.readTag()
      an[ProtoDecodeError] should be thrownBy r.readString()
      old shouldBe 9
    }
    "reject a packed field that is cut short or runs past the message" in {
      // A packed float field of 6 bytes: one float, then 2 bytes left over
      val r = new ProtoReader(hex("06 00 00 80 3f 00 00"))
      r.pushLimit(): Unit
      r.readFloat() shouldBe 1.0f
      an[ProtoDecodeError] should be thrownBy r.readFloat()
      // A length of 8 with only 4 bytes after it
      an[ProtoDecodeError] should be thrownBy new ProtoReader(hex("08 00 00 80 3f")).pushLimit()
    }
    "reject wire types 6 and 7" in {
      for wireType <- Seq(6, 7) do
        an[ProtoDecodeError] should be thrownBy new ProtoReader(hex("01")).skip((1 << 3) | wireType)
    }
    "reject a group that ends with another field number" in {
      // A group start for field 1, then a group end for field 2
      val r = new ProtoReader(hex("0b 14"))
      the[ProtoDecodeError] thrownBy r.skip(r.readTag()) should have message
        "A group ends with another field number"
    }
    "stop at deeply nested messages" in {
      val r = new ProtoReader(nestedMessages(ProtoReader.MaxDepth + 1))
      def read(): Unit = {
        r.readTag()
        val old = r.pushLimit()
        if (!r.atEnd) read()
        r.popLimit(old)
      }
      the[ProtoDecodeError] thrownBy read() should have message
        s"Messages are nested more than ${ProtoReader.MaxDepth} deep"
    }
    "reject field number 0" in {
      an[ProtoDecodeError] should be thrownBy new ProtoReader(hex("00 01")).readTag()
    }
  }

  "google.protobuf.Value" should {
    def roundTrip(node: Node): Node = {
      val w = new ProtoWriter()
      GeneratedProto.writeValue(w, node)
      GeneratedProto.readValue(new ProtoReader(w.toByteArray))
    }
    "hold JSON values as YAML reads them" in {
      val node = Node.MappingNode(
        VectorMap[Node, Node](
          StringNode("s") -> StringNode("5"),
          StringNode("i") -> Node.ScalarNode("5"),
          StringNode("f") -> Node.ScalarNode("1.5"),
          StringNode("b") -> Node.ScalarNode("true"),
          StringNode("n") -> Node.ScalarNode(null),
          StringNode("l") -> Node.SequenceNode(Node.ScalarNode("1"), StringNode("x")),
        ),
      )
      roundTrip(node) shouldBe node
    }
    "read the bytes that protobuf writes for a struct" in {
      // {"a": 1} as protobuf-java writes it
      val bytes = hex("2a 10 0a 0e 0a 01 61 12 09 11 00 00 00 00 00 00 f0 3f")
      GeneratedProto.readValue(new ProtoReader(bytes)) shouldBe
        Node.MappingNode(VectorMap[Node, Node](StringNode("a") -> Node.ScalarNode("1")))
    }
    "read a struct entry with no value as null" in {
      // A struct with one entry that has the key "a" and no value
      val bytes = hex("2a 05 0a 03 0a 01 61")
      GeneratedProto.readValue(new ProtoReader(bytes)) shouldBe
        Node.MappingNode(VectorMap[Node, Node](StringNode("a") -> Node.ScalarNode(null)))
    }
    "stop at deeply nested values" in {
      // Each list adds two levels: the ListValue and the Value in it
      val node = (1 to ProtoReader.MaxDepth).foldLeft(Node.ScalarNode("1"): Node)((n, _) =>
        Node.SequenceNode(n),
      )
      val w = new ProtoWriter()
      GeneratedProto.writeValue(w, node)
      val r = new ProtoReader(w.toByteArray)
      the[ProtoDecodeError] thrownBy GeneratedProto.readValue(r) should have message
        s"Messages are nested more than ${ProtoReader.MaxDepth} deep"
    }
  }

  "Later" should {
    "merge a message that comes twice, as protobuf does" in {
      // Field 1 twice: a message with field 2 = 1, then one with field 3 = 2
      val bytes = hex("0a 02 10 01 0a 02 18 02")
      val r = new ProtoReader(bytes)
      val later = new GeneratedProto.Later
      while (!r.atEnd) {
        r.readTag()
        later.add(r)
      }
      val fields = later.read(r) { r =>
        val b = Vector.newBuilder[(Int, Int)]
        while (!r.atEnd) b += ((r.readTag() >>> 3, r.readVarint32()))
        b.result()
      }
      fields shouldBe Vector(2 -> 1, 3 -> 2)
    }
    "merge a message that comes many times" in {
      // Field 1 100000 times, each a message with field 2 = 1
      val repeats = 100000
      val w = new ProtoWriter()
      for _ <- 1 to repeats do {
        w.writeTag(1, WireType.Len)
        w.writeVarint32(2)
        w.writeTag(2, WireType.Varint)
        w.writeVarint32(1)
      }
      val r = new ProtoReader(w.toByteArray)
      val later = new GeneratedProto.Later
      while (!r.atEnd) {
        r.readTag()
        later.add(r)
      }
      val count = later.read(r) { r =>
        var n = 0
        while (!r.atEnd) {
          r.readTag()
          r.readVarint32()
          n += 1
        }
        n
      }
      count shouldBe repeats
    }
    "stop at deeply nested messages" in {
      def read(r: ProtoReader): Int = {
        val later = new GeneratedProto.Later
        while (!r.atEnd) {
          r.readTag()
          later.add(r)
        }
        if (later.isEmpty) 0 else 1 + later.read(r)(read)
      }
      val r = new ProtoReader(nestedMessages(ProtoReader.MaxDepth + 1))
      the[ProtoDecodeError] thrownBy read(r) should have message
        s"Messages are nested more than ${ProtoReader.MaxDepth} deep"
    }
  }
}
