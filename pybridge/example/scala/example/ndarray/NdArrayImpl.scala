package example.ndarray

import scala.collection.immutable.ArraySeq

/** The functions of the `ndarray` example, on unboxed `Array[Double]`s. */
object NdArrayImpl extends NdarrayFunctions {

  /** The doubles of an array, without copying when they are already unboxed. */
  private def doubles(a: NdArray): Array[Double] = a.values match {
    case d: ArraySeq.ofDouble => d.unsafeArray
    case other => other.toArray
  }

  private def array(values: Array[Double]): NdArray =
    NdArray(values = ArraySeq.unsafeWrapArray(values))

  private def sameLength(a: Array[Double], b: Array[Double]): Unit =
    if a.length != b.length then
      throw new IllegalArgumentException(s"lengths differ: ${a.length} and ${b.length}")

  def arange(n: Int): NdArray = array(Array.tabulate(n)(_.toDouble))

  def sum(a: NdArray): Double = {
    val x = doubles(a)
    var total = 0.0
    var i = 0
    while i < x.length do {
      total += x(i)
      i += 1
    }
    total
  }

  def dot(a: NdArray, b: NdArray): Double = {
    val x = doubles(a)
    val y = doubles(b)
    sameLength(x, y)
    var total = 0.0
    var i = 0
    while i < x.length do {
      total += x(i) * y(i)
      i += 1
    }
    total
  }

  def add(a: NdArray, b: NdArray): NdArray = {
    val x = doubles(a)
    val y = doubles(b)
    sameLength(x, y)
    val out = new Array[Double](x.length)
    var i = 0
    while i < x.length do {
      out(i) = x(i) + y(i)
      i += 1
    }
    array(out)
  }

  def scale(a: NdArray, factor: Double): NdArray = {
    val x = doubles(a)
    val out = new Array[Double](x.length)
    var i = 0
    while i < x.length do {
      out(i) = x(i) * factor
      i += 1
    }
    array(out)
  }
}
