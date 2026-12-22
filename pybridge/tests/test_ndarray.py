"""Tests of the numeric paths of the bridge, on the `ndarray` example schema."""

import array

import numpy as np
import pytest

import ndarray_bridge as nd
from linkml_bridge import BridgeError


def test_arange_and_sum():
    a = nd.arange(n=5)
    assert list(a.values) == [0.0, 1.0, 2.0, 3.0, 4.0]
    assert nd.sum(a=a) == 10.0


def test_results_stay_in_scala():
    a = nd.arange(n=1000)
    b = nd.scale(a=a, factor=2.0)
    c = nd.add(a=a, b=b)
    assert nd.sum(a=c) == 3 * sum(range(1000))


def test_dot_and_length_check():
    a = nd.NdArray(values=[1.0, 2.0, 3.0])
    b = nd.NdArray(values=[4.0, 5.0, 6.0])
    assert nd.dot(a=a, b=b) == 32.0
    with pytest.raises(BridgeError, match="lengths differ"):
        nd.dot(a=a, b=nd.NdArray(values=[1.0]))


def test_from_buffers_in_one_copy():
    from_numpy = nd.NdArray(values=np.arange(10, dtype=np.float64))
    from_array = nd.NdArray(values=array.array("d", range(10)))
    from_list = nd.NdArray(values=[float(i) for i in range(10)])
    assert from_numpy == from_array == from_list


def test_bulk_reads():
    a = nd.arange(n=10_000)
    values = a.values
    assert values.to_numpy().sum() == sum(range(10_000))
    assert list(values.to_array())[:3] == [0.0, 1.0, 2.0]
    # Iteration goes in chunks
    assert sum(values) == sum(range(10_000))
    assert values[9_999] == 9_999.0


def test_empty():
    a = nd.NdArray()
    assert len(a.values) == 0
    assert nd.sum(a=a) == 0.0
    assert a.values.to_numpy().shape == (0,)
