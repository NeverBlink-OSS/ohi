"""Tests of the Python bridge on the `types` example schema: every type of linkml:types, a type
derived from one and a union of types, as required, optional and multivalued fields."""

import datetime
import json
from decimal import Decimal

import pytest

import types_bridge as tb
from linkml_bridge import BridgeError

# A value of each field, as it is sent and as it reads back
VALUES = {
    "string_value": "text",
    "integer_value": 42,
    "boolean_value": True,
    "float_value": 1.5,
    "double_value": 1.2,
    "decimal_value": Decimal("12.345"),
    "time_value": "12:30:00",
    "date_value": "2026-12-23",
    "datetime_value": "2026-12-23T12:30:00",
    "date_or_datetime_value": "2026-12-23",
    "uriorcurie_value": "ex:thing",
    "curie_value": "ex:thing",
    "uri_value": "https://example.org/thing",
    "ncname_value": "name",
    "jsonpointer_value": "/a/b",
    "jsonpath_value": "$.a",
    "sparqlpath_value": "ex:p/ex:q",
    "langstring_value": {"en": "Book", "de": "Buch"},
    "short_code_value": "ABC",
    "percent_value": 50,
    "string_or_integer_value": 7,
}

# A second value of each field, for the lists
OTHER_VALUES = {
    "string_value": "more text",
    "integer_value": -1,
    "boolean_value": False,
    "float_value": -0.25,
    "double_value": 1e300,
    "decimal_value": Decimal("-0.001"),
    "time_value": "23:59:59",
    "date_value": "2000-02-29",
    "datetime_value": "2000-02-29T00:00:00Z",
    "date_or_datetime_value": "2000-02-29T00:00:00",
    "uriorcurie_value": "https://example.org/other",
    "curie_value": "ex:other",
    "uri_value": "urn:isbn:0451450523",
    "ncname_value": "other_name",
    "jsonpointer_value": "",
    "jsonpath_value": "$..b[0]",
    "sparqlpath_value": "^ex:p",
    "langstring_value": "plain text",
    "short_code_value": "XYZ",
    "percent_value": 100,
    "string_or_integer_value": "seven",
}


def test_every_type_round_trips_when_required():
    obj = tb.Required(**VALUES)
    for name, value in VALUES.items():
        assert getattr(obj, name) == value, name
    assert obj.model_dump() == VALUES
    again = tb.Required.model_validate(obj.model_dump())
    assert again == obj
    assert hash(again) == hash(obj)
    assert tb.Required.model_validate_json(obj.model_dump_json()) == obj
    assert obj.model_copy() == obj


def test_every_type_round_trips_when_optional():
    obj = tb.Optional(**VALUES)
    assert obj.model_dump() == VALUES
    assert tb.Optional.model_validate(obj.model_dump()) == obj


def test_optional_fields_left_out_or_none():
    empty = tb.Optional()
    # ScalaGenerator makes an optional boolean a Boolean that defaults to false
    assert empty.boolean_value is False
    assert all(value is None for name, value in empty.model_dump().items() if name != "boolean_value")
    assert tb.Optional(**{name: None for name in VALUES}) == empty
    # What model_dump() gives goes back in
    assert tb.Optional.model_validate(empty.model_dump()) == empty
    assert empty.model_copy(update={"date_value": "2026-01-01"}).date_value == "2026-01-01"


def test_every_type_round_trips_in_a_list():
    lists = {name: [VALUES[name], OTHER_VALUES[name]] for name in VALUES}
    obj = tb.Multivalued(**lists)
    for name, values in lists.items():
        assert list(getattr(obj, name)) == values, name
        assert getattr(obj, name)[1] == values[1], name
    assert obj.model_dump() == lists
    assert tb.Multivalued.model_validate(obj.model_dump()) == obj
    # Lists that came from Scala go back as they are
    assert obj.model_copy() == obj
    assert tb.Multivalued() == tb.Multivalued(**{name: [] for name in VALUES})


def test_dates_and_times_from_datetime_values():
    obj = tb.Optional(
        date_value=datetime.date(2026, 12, 23),
        time_value=datetime.time(12, 30),
        datetime_value=datetime.datetime(2026, 12, 23, 12, 30),
    )
    assert obj.date_value == "2026-12-23"
    assert obj.time_value == "12:30:00"
    assert obj.datetime_value == "2026-12-23T12:30:00"


@pytest.mark.parametrize(
    "value, expected",
    [(Decimal("1.10"), Decimal("1.10")), (3, Decimal(3)), (0.01, Decimal("0.01")), ("2.5", Decimal("2.5"))],
)
def test_decimals_from_numbers_and_text(value, expected):
    assert tb.Optional(decimal_value=value).decimal_value == expected


def test_decimals_in_json_are_numbers():
    obj = tb.Optional(decimal_value=Decimal("0.01"), string_or_integer_value="x")
    data = json.loads(obj.model_dump_json(exclude_none=True))
    assert data == {"boolean_value": False, "decimal_value": 0.01, "string_or_integer_value": "x"}


def test_union_takes_either_type():
    assert tb.Optional(string_or_integer_value="7").string_or_integer_value == "7"
    assert tb.Optional(string_or_integer_value=7).string_or_integer_value == 7


def test_language_strings_plain_or_by_language():
    assert tb.Optional(langstring_value="Book").langstring_value == "Book"
    by_language = {"en": "Book", "de": "Buch", "pl": "Książka"}
    assert tb.Optional(langstring_value=by_language).langstring_value == by_language


def test_uri_or_curie_keeps_its_text():
    for text in ["ex:thing", "https://example.org/x", "urn:isbn:1", "mailto:a@example.org"]:
        assert tb.Optional(uriorcurie_value=text).uriorcurie_value == text


@pytest.mark.parametrize(
    "field, value, error",
    [
        ("decimal_value", "not a number", ValueError),
        ("decimal_value", True, TypeError),
        ("date_value", 20261223, TypeError),
        ("uri_value", 5, TypeError),
        ("string_or_integer_value", 1.5, BridgeError),
        ("string_or_integer_value", True, BridgeError),
        ("string_or_integer_value", [1], BridgeError),
        ("langstring_value", 5, BridgeError),
        ("langstring_value", {"en": 5}, BridgeError),
    ],
)
def test_wrong_values_are_rejected(field, value, error):
    with pytest.raises(error):
        tb.Optional(**{field: value})


def test_float_is_32_bit():
    # LinkML's float is a Scala Float. It reads back as its shortest decimal, so 1.2 stays 1.2, but
    # digits that a float32 cannot hold are lost.
    assert tb.Optional(float_value=1.2).float_value == 1.2
    assert tb.Optional(float_value=1.23456789).float_value == 1.2345679
    assert list(tb.Multivalued(float_value=[1.2, 0.1]).float_value) == [1.2, 0.1]
    assert tb.Optional(double_value=1.23456789).double_value == 1.23456789


def test_class_with_a_mixin_and_its_parent():
    # Tagged lists Named and then Labeled, which inherits Named. Python can't order the bases
    # (Named, Labeled), so the module gets only Labeled.
    t = tb.Tagged(name="n", label="l", code="c")
    assert isinstance(t, tb.Labeled) and isinstance(t, tb.Named)
    assert (t.name, t.label, t.code) == ("n", "l", "c")


def test_descriptions_keep_their_text():
    assert tb.Tagged.__doc__.endswith('quotes (""") and a table:\n| a | b |\n| 1 | 2 |')
    assert "NUL (\0)" in tb.Tagged.__doc__
    assert "backslash (\\)" in tb.Tagged.__doc__
    description = tb.Tagged.model_fields["code"].description
    assert description == "A NUL (\0) and a line that starts with a bar:\n| x |"
