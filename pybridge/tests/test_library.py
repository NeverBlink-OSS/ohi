"""Tests of the Python bridge, on the `library` example schema and its Scala functions."""

import gc

import pytest

import library_bridge as lb
from linkml_bridge import BridgeError, LazySeq


@pytest.fixture
def library():
    return lb.Library(
        name="City library",
        books=[
            lb.Book(
                isbn="1",
                title="Dune",
                pages=412,
                genre=lb.Genre.fiction,
                authors=[lb.Author(name="Frank Herbert", born=1920)],
                tags=["sand", "spice"],
            ),
            # A plain dict is built into a Scala object too
            {"isbn": "2", "title": "A Brief History of Time", "pages": 256, "genre": "science"},
            lb.Book(isbn="3", title="The Histories", genre=lb.Genre.history),
        ],
    )


def test_fields_are_read_from_scala(library):
    assert library.name == "City library"
    assert len(library.books) == 3
    dune = library.books[0]
    assert isinstance(dune, lb.Book)
    assert dune.title == "Dune"
    assert dune.pages == 412
    assert dune.genre is lb.Genre.fiction
    assert list(dune.tags) == ["sand", "spice"]
    assert dune.authors[0].name == "Frank Herbert"
    assert dune.authors[0].born == 1920


def test_optional_fields(library):
    histories = library.books[2]
    assert histories.pages is None
    assert list(histories.authors) == []
    assert lb.Author(name="Anonymous").born is None


def test_lists_are_lazy_views(library):
    books = library.books
    assert isinstance(books, LazySeq)
    assert books[-1].isbn == "3"
    assert [b.isbn for b in books[1:]] == ["2", "3"]
    with pytest.raises(IndexError):
        books[3]


def test_unicode_and_nul_survive():
    text = "Zażółć gęślą jaźń \u0000 🐍"
    assert lb.Author(name=text).name == text


def test_model_dump_and_validate(library):
    dumped = library.books[0].model_dump()
    assert dumped == {
        "authors": [{"born": 1920, "name": "Frank Herbert"}],
        "genre": "fiction",
        "isbn": "1",
        "pages": 412,
        "tags": ["sand", "spice"],
        "title": "Dune",
    }
    again = lb.Book.model_validate(dumped)
    assert again == library.books[0]
    assert lb.Book.model_validate_json(library.books[0].model_dump_json()) == again


def test_equality_and_hash_are_scalas():
    a = lb.Author(name="X", born=1)
    b = lb.Author(name="X", born=1)
    assert a == b
    assert hash(a) == hash(b)
    assert a != lb.Author(name="X", born=2)


def test_frozen_and_model_copy(library):
    dune = library.books[0]
    with pytest.raises(TypeError):
        dune.title = "Dune Messiah"
    messiah = dune.model_copy(update={"title": "Dune Messiah", "isbn": "4"})
    assert messiah.title == "Dune Messiah"
    assert messiah.authors[0].name == "Frank Herbert"
    assert dune.title == "Dune"


def test_wrong_types_are_rejected():
    with pytest.raises(TypeError):
        lb.Author(name=3)
    with pytest.raises(TypeError):
        lb.Author()  # name is required
    with pytest.raises(ValueError):
        lb.Book(isbn="1", title="T", genre="poetry")
    with pytest.raises(BridgeError, match="32-bit"):
        lb.Author(name="X", born=2**40)


def test_function_with_object_result(library):
    result = lb.search(library=library, query="histor")
    assert result.total == 2
    assert [b.isbn for b in result.matches] == ["2", "3"]


def test_function_uses_scala_default(library):
    # `limit` has `ifabsent: int(10)`; leaving it out lets Scala use it, None means no limit
    assert lb.SearchRequest(library=library, query="x").limit == 10
    assert lb.SearchRequest(library=library, query="x", limit=None).limit is None
    assert lb.search(library=library, query="", limit=1).total == 3
    assert len(lb.search(library=library, query="", limit=1).matches) == 1


def test_function_with_primitive_result_and_enum_argument(library):
    assert lb.count_pages(library=library) == 412 + 256
    assert lb.count_pages(library=library, genre="science") == 256
    assert lb.count_pages(library=library, genre=lb.Genre.history) == 0


def test_declared_error_is_raised_as_its_class(library):
    assert lb.find_book(library=library, isbn="2").title == "A Brief History of Time"
    with pytest.raises(lb.NotFoundError) as caught:
        lb.find_book(library=library, isbn="nope")
    assert isinstance(caught.value.error, lb.NotFound)
    assert caught.value.error.isbn == "nope"


def test_values_from_scala_go_back_as_handles(library):
    # The matches are a Scala list; building a new library from them copies no book to Python
    matches = lb.search(library=library, query="histor").matches
    smaller = lb.Library(name="Smaller", books=matches)
    assert lb.count_pages(library=smaller) == 256


def test_function_accepts_plain_data():
    result = lb.search(library={"name": "L", "books": [{"isbn": "1", "title": "Alpha"}]}, query="alp")
    assert result.total == 1


def test_handles_are_released():
    gc.collect()
    before = lb._lib.live_handles()
    for _ in range(100):
        lib = lb.Library(name="L", books=[{"isbn": "1", "title": "T", "tags": ["a"]}])
        _ = lib.books[0].tags[0]
        del lib
    gc.collect()
    assert lb._lib.live_handles() == before


def test_repr(library):
    assert repr(lb.Author(name="A", born=1)) == "Author(born=1, name='A')"


def test_abstract_ranges_wrap_the_concrete_class(library):
    dune = library.books[0]
    with_loans = library.model_copy(
        update={
            "loans": [
                lb.BookLoan(borrower="Ann", book=dune),
                lb.RoomLoan(borrower="Bob", room="Reading room", hours=1.5),
            ]
        }
    )
    with pytest.raises(TypeError):
        lb.Loan(borrower="X")
    loans = with_loans.loans
    assert isinstance(loans[0], lb.BookLoan) and isinstance(loans[0], lb.Loan)
    assert loans[0].book == dune
    assert loans[0].borrower == "Ann"
    assert isinstance(loans[1], lb.RoomLoan)
    assert loans[1].hours == 1.5
    # A plain dict cannot say which class of an abstract range it is
    with pytest.raises(TypeError):
        lb.Library(name="L", loans=[{"borrower": "Bob", "room": "R"}])
