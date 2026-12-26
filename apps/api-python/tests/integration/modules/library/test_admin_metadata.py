"""Management metadata writes must agree with scoped reads and previews."""

import json
import sqlite3

import pytest
from sqlalchemy import func, insert, select
from sqlalchemy.orm.exc import StaleDataError

from app.models import (
    Library,
    LibraryBookFacet,
    LibraryBookFieldValue,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryOperation,
    LibraryReadableResourceFacet,
)
from app.models import LibraryReadableResourceMetadata as Details
from app.models.auth import UserLibraryAccess
from app.modules.library.application.management_commands import UndoLibraryOperation
from app.modules.library.domain.custom_fields import InvalidFieldValue, canonical_value
from app.modules.library.infrastructure.facet_management import (
    SqlAlchemyLibraryFacetManagement,
)
from app.modules.library.infrastructure.facets import sync_book_facets
from app.modules.library.infrastructure.operation_management import (
    SqlAlchemyLibraryOperationManagement,
)
from app.modules.library.infrastructure.operations import (
    restore_book_metadata,
    restore_resource_metadata,
)
from tests.integration.modules.library.test_admin_overview import (
    BASE,
    _book,
    _data,
    _login,
    _resource,
)
from tests.integration.modules.library.test_dashboard_query_scaling import (
    _seed_manual_library,
)
from tests.support.log_events import log_records, one_log
from tests.support.sqlalchemy import StatementRecorder

FIELDS = f"{BASE}/custom-fields"


def _field(client, name="Shelf", kind="TEXT"):
    response = client.post(FIELDS, json={"name": name, "kind": kind})
    assert response.status_code == 200, response.text
    return response.json()["data"]["id"]


def _values(client, field, value, *books, revision=1):
    return client.put(
        f"{FIELDS}/{field}/values",
        json={"revision": revision, "bookIds": books, "value": value},
    )


def _grant(db, user):
    db.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    db.add(
        Library(id="other", name="Other", root_path="/other", organization_mode="FLAT")
    )
    db.commit()


@pytest.mark.parametrize(
    "kind,good,stored,bad",
    [
        ("TEXT", "  A-05  ", "A-05", "   "),
        ("NUMBER", "-000.0300", "-0.03", "NaN"),
        ("NUMBER", "+000.00", "0", "1e1000"),
        ("DATE", "2024-02-29", "2024-02-29", "2023-02-29"),
        ("BOOLEAN", "false", "false", "no"),
    ],
)
def test_field_values_are_lossless(kind, good, stored, bad):
    assert canonical_value(kind, good) == stored
    assert canonical_value(kind, None) is None
    with pytest.raises(InvalidFieldValue):
        canonical_value(kind, bad)


def test_field_crud_revision_filters_and_clear(client, db_session):
    _login(client, db_session, admin=True)
    for n in range(1, 4):
        _book(db_session, n, author=f"Author {n}")
    db_session.commit()
    field = _field(client, "  Signed    copy ", "BOOLEAN")
    assert (
        client.post(FIELDS, json={"name": "Ｓigned copy", "kind": "DATE"}).status_code
        == 409
    )
    assert _data(client, "custom-fields")["items"] == [
        {
            "id": field,
            "name": "Signed copy",
            "kind": "BOOLEAN",
            "revision": 1,
            "filled": 0,
        }
    ]
    path = f"custom-fields/{field}/books"
    assert _values(client, field, "1", "b1").status_code == 400
    assert _values(client, field, "true", "b1", "b1").status_code == 400
    assert _values(client, field, "false", "b1", "b2").status_code == 200
    assert _values(client, field, "true", "b1").status_code == 409
    result = _data(client, path + "?status=filled&page=2&pageSize=1")
    assert (
        result["total"] == result["field"]["filled"] == result["field"]["revision"] == 2
    )
    assert result["items"] == [
        {
            "id": "b2",
            "title": "Book 2",
            "author": "Author 2",
            "libraryName": "Test Library",
            "value": "false",
        }
    ]
    for term in ("FaLsE", "否", "No"):
        assert _data(client, path + "?search=" + term)["total"] == 2
    assert _data(client, path + "?status=false")["total"] == 2
    assert _data(client, path + "?status=true")["total"] == 0
    assert _data(client, path + "?status=false&search=Author%202")["total"] == 1
    assert _data(client, path + "?status=empty")["items"][0]["id"] == "b3"
    assert _data(client, path + "?search=Author%202")["total"] == 1
    assert _values(client, field, None, "b1", revision=2).status_code == 200
    assert _data(client, path + "?status=empty")["total"] == 2
    field_url = f"{FIELDS}/{field}"
    _field(client, "Price", "NUMBER")
    assert (
        client.patch(field_url, json={"name": "price", "revision": 3}).status_code
        == 409
    )
    assert (
        client.patch(field_url, json={"name": "Signed", "revision": 3}).status_code
        == 200
    )
    assert _data(client, "custom-fields?search=Sign")["items"][0]["name"] == "Signed"
    assert client.delete(field_url + "?filled=1&revision=3").status_code == 409
    assert client.delete(field_url + "?filled=0&revision=4").status_code == 409
    assert client.delete(field_url + "?filled=1&revision=4").status_code == 200
    assert db_session.get(LibraryBookFieldValue, (field, "b2")) is None
    assert client.get(field_url + "/books").status_code == 404


def test_field_access_and_atomic_rollback(client, db_session):
    assert client.get(FIELDS).status_code == 401
    user = _login(client, db_session, admin=True)
    _grant(db_session, user)
    _book(db_session, 1)
    _book(db_session, 2, library="other")
    _book(db_session, 3, hidden=True)
    db_session.commit()
    field = _field(client)
    assert _values(client, field, "A-01", "b2").status_code == 200
    user.role = "member"
    db_session.commit()
    assert client.get(FIELDS).status_code == 403
    assert _values(client, field, "B", "b1", revision=2).status_code == 403
    user.can_manage_system = True
    db_session.commit()
    assert (
        client.post(FIELDS, json={"name": "VAT", "kind": "NUMBER"}).status_code == 403
    )
    assert (
        client.patch(
            f"{FIELDS}/{field}", json={"revision": 2, "name": "other"}
        ).status_code
        == 403
    )
    assert client.delete(f"{FIELDS}/{field}?filled=1&revision=2").status_code == 403
    assert _data(client, "custom-fields")["items"][0]["filled"] == 0
    for missing in ("b2", "b3", "unknown"):
        res = _values(client, field, "A-99", "b1", missing, revision=2)
        assert res.status_code == 409
        assert res.json()["error"]["code"] == "METADATA_CHANGED"
    books = _data(client, f"custom-fields/{field}/books")
    assert books["total"] == 1
    assert books["items"][0]["value"] is None
    assert books["field"]["revision"] == 2
    assert _values(client, field, "A-03", "b1", revision=2).status_code == 200
    assert _values(client, field, "A-04", "b1", revision=3).status_code == 200
    assert _data(client, f"custom-fields/{field}/books")["items"][0]["value"] == "A-04"
    assert db_session.get_one(LibraryBookFieldValue, (field, "b2")).value == "A-01"


PUBLISHER_CHANGE = f"{BASE}/publishers/change"


def _publisher(db, number, name, *, owner=None, enabled=True, **kwargs):
    book = _book(db, number, **kwargs)
    _resource(db, owner or book, number, book.source_node_id, enabled=enabled)
    db.add(
        Details(
            resource_id=f"r{number}",
            title=f"Volume {number}",
            isbn=str(number),
            publisher=name,
            resource_index=number,
            generated_fields='["title","publisher"]',
            protected_fields='["isbn"]',
        )
    )
    db.flush()
    return book


def _selection(row):
    return {key: row[key] for key in ("name", "resources", "updatedAt")}


def test_publishers_scope_counts_and_single_resource_change(client, db_session):
    user = _login(client, db_session, manager=True)
    _grant(db_session, user)
    book = _publisher(db_session, 1, "Press")
    _publisher(db_session, 2, "Press", owner=book)
    _publisher(db_session, 3, " New Press ")
    _publisher(db_session, 4, "Press", library="other")
    _publisher(db_session, 5, "Hidden", hidden=True)
    _publisher(db_session, 6, None)
    _publisher(db_session, 7, "  ")
    _publisher(db_session, 8, "Press", enabled=False)
    db_session.commit()
    assert _data(client, "publishers?libraryId=other")["total"] == 0
    assert _data(client, "publishers?search=%25")["total"] == 0
    page = _data(client, "publishers?order=name&search=press")
    assert page["total"] == 2
    empty = _data(client, "publishers?order=books&search=press&page=3&pageSize=1")
    assert empty["total"] == 2 and empty["items"] == []
    new, old = page["items"]
    assert (old["books"], old["resources"]) == (1, 2)
    assert new["name"] == "New Press"
    resources = _data(client, "publishers/resources?name=Press&page=2&pageSize=1")
    assert resources["total"] == 2
    volume = resources["items"][0]
    assert (volume["id"], volume["isbn"], volume["bookTitle"]) == ("r2", "2", "Book 1")
    change = {
        "selection": [
            {"name": "Press", "resources": 1, "updatedAt": volume["updatedAt"]}
        ],
        "resourceId": "r2",
        "name": "New Press",
    }
    for forbidden in ("r4", "r5", "r8", "missing"):
        assert (
            client.post(
                PUBLISHER_CHANGE, json={**change, "resourceId": forbidden}
            ).status_code
            == 409
        )
    assert client.post(PUBLISHER_CHANGE, json=change).json()["data"]["updated"] == 1
    assert client.post(PUBLISHER_CHANGE, json=change).status_code == 409
    assert (
        client.post(
            PUBLISHER_CHANGE, json={"selection": [_selection(old)], "name": None}
        ).status_code
        == 409
    )
    db_session.expire_all()
    for index in (1, 4, 8):
        assert db_session.get_one(Details, f"r{index}").publisher == "Press"
    volume2 = db_session.get_one(Details, "r2")
    assert volume2.publisher == "New Press"
    assert set(json.loads(volume2.protected_fields)) == {"publisher", "isbn"}
    assert json.loads(volume2.generated_fields) == ["title"]


def test_bulk_publisher_rename_merge_clear_and_stale_preview(client, db_session):
    user = _login(client, db_session, admin=True)
    _grant(db_session, user)
    for index, name in enumerate(["A", "B", "C", "A"], 1):
        _publisher(
            db_session, index, name, library="other" if index == 4 else "test-library"
        )
    db_session.commit()
    path = "publishers?libraryId=test-library&order=name"
    first, second, _ = map(_selection, _data(client, path)["items"])
    change = {"selection": [first, second], "name": "C", "libraryId": "test-library"}
    assert (
        client.post(PUBLISHER_CHANGE, json={**change, "name": "  "}).status_code == 400
    )
    assert (
        client.post(
            PUBLISHER_CHANGE, json={**change, "selection": [first, first]}
        ).status_code
        == 400
    )
    stale = {**second, "updatedAt": "2020-10-10T00:00:00Z"}
    assert (
        client.post(
            PUBLISHER_CHANGE, json={**change, "selection": [first, stale]}
        ).status_code
        == 409
    )
    assert _data(client, path)["total"] == 3
    assert client.post(PUBLISHER_CHANGE, json=change).json()["data"]["updated"] == 2
    merged = _data(client, path)["items"][0]
    assert (merged["name"], merged["books"], merged["resources"]) == ("C", 3, 3)
    assert (
        client.post(
            PUBLISHER_CHANGE, json={"selection": [_selection(merged)], "name": None}
        ).json()["data"]["updated"]
        == 3
    )
    assert _data(client, path)["total"] == 0
    assert _data(client, "publishers")["items"][0]["name"] == "A"
    db_session.expire_all()
    assert db_session.get_one(Details, "r4").publisher == "A"
    assert db_session.get_one(Details, "r1").publisher is None


FACETS = "/api/library/facets"


def _authors(client, **params):
    res = client.get(FACETS, params={"kind": "AUTHOR", "management": True, **params})
    assert res.status_code == 200, res.text
    return res.json()["data"]["facets"]


def test_facet_rename_keeps_id_searches_alias_and_allows_reimport(client, db_session):
    _login(client, db_session, admin=True)
    book = _book(db_session, 1, author="Old")
    sync_book_facets(db_session, book.id)
    db_session.commit()
    author = _authors(client)[0]
    url = f"{FACETS}/{author['id']}"
    version = {"version": author["editVersion"]}
    assert version["version"]
    assert (
        client.patch(url, json={"name": "Alice, Bob"}, params=version).status_code
        == 422
    )
    renamed = client.patch(url, json={"name": "New"}, params=version)
    assert renamed.status_code == 200, renamed.text
    assert client.delete(url, params=version).status_code == 422
    for literal in ("[", "]", '"', "%", "_"):
        assert _authors(client, search=literal) == []
    item = _authors(client, search="old")[0]
    assert (
        item["id"] == author["id"]
        and item["name"] == "New"
        and item["aliases"] == ["Old"]
    )
    second = _book(db_session, 2, author="Old")
    sync_book_facets(db_session, second.id)
    db_session.commit()
    assert [row["name"] for row in _authors(client)] == ["New", "Old"]
    assert "author" in json.loads(
        db_session.get_one(LibraryBookMetadata, "b1").protected_fields
    )


def test_facet_return_to_old_name_keeps_only_alternatives_and_undo(client, db_session):
    _login(client, db_session, admin=True)
    book = _book(db_session, 1, author="甲")
    sync_book_facets(db_session, book.id)
    db_session.commit()
    original = _authors(client)[0]
    url = f"{FACETS}/{original['id']}"

    def rename(item, name):
        response = client.patch(
            url, json={"name": name}, params={"version": item["editVersion"]}
        )
        assert response.status_code == 200, response.text
        return response.json()["data"]["operation"]["id"]

    rename(original, "乙")
    renamed = _authors(client)[0]
    operation = rename(renamed, "甲")
    restored = _authors(client)[0]
    assert restored["name"] == "甲" and restored["aliases"] == ["乙"]
    undo = client.post(f"/api/library/operations/{operation}/undo")
    assert undo.status_code == 200, undo.text
    current = _authors(client)[0]
    assert current["name"] == "乙" and current["aliases"] == ["甲"]
    db_session.expire_all()
    assert db_session.get_one(LibraryBookMetadata, "b1").author == "乙"


def test_shared_facet_read_only_when_links_outside_scope(client, db_session):
    user = _login(client, db_session, admin=True)
    _grant(db_session, user)
    for n, author, library in [
        (1, "Shared", "test-library"),
        (2, "Shared", "other"),
        (3, "Safe", "test-library"),
        (4, "Private", "other"),
    ]:
        book = _book(db_session, n, author=author, library=library)
        sync_book_facets(db_session, book.id)
    db_session.commit()
    all_authors = _authors(client, order="books")
    shared = all_authors[0]
    assert shared["bookCount"] == 2 and shared["editVersion"]
    subset = _authors(client, libraryId="test-library")
    assert subset[1]["bookCount"] == 1 and subset[1]["editVersion"] is None
    url = f"{FACETS}/{shared['id']}"
    assert client.delete(url, params={"libraryId": "test-library"}).status_code == 422
    user.role = "member"
    user.can_manage_system = True
    db_session.commit()
    assert _authors(client) == subset
    assert client.patch(url, json={"name": "Changed"}).status_code == 422
    assert client.delete(url).status_code == 422
    assert (
        client.post(
            FACETS + "/merge",
            json={
                "kind": "AUTHOR",
                "targetId": subset[0]["id"],
                "sourceIds": [shared["id"]],
            },
        ).status_code
        == 422
    )
    assert _authors(client, libraryId="other") == []
    assert _authors(client) == subset
    assert (
        client.delete(
            f"{FACETS}/{subset[0]['id']}", params={"version": subset[0]["editVersion"]}
        ).status_code
        == 200
    )
    assert len(_authors(client)) == 1


def _linked_author(db, count):
    _seed_manual_library(db, book_count=count)
    db.add_all(
        [
            LibraryFacet(
                id="source",
                name="Scale author",
                normalized_name="scaleauthor",
                kind="AUTHOR",
            ),
            LibraryFacet(
                id="target", name="Another", normalized_name="another", kind="AUTHOR"
            ),
        ]
    )
    db.flush()
    db.execute(
        insert(LibraryBookFacet),
        [
            {"facet_id": "source", "book_id": f"scale-book-{i:06d}", "sort_order": i}
            for i in range(count)
        ],
    )
    db.execute(
        insert(LibraryReadableResourceFacet),
        [
            {"facet_id": "source", "resource_id": f"scale-resource-{i:06d}"}
            for i in range(count)
        ],
    )
    db.commit()


def test_large_author_merge_and_undo_use_bounded_statements(db_session):
    db = db_session
    count = 1001
    _linked_author(db, count)
    connection = db.connection().connection.driver_connection
    previous_limit = connection.setlimit(sqlite3.SQLITE_LIMIT_VARIABLE_NUMBER, 800)
    try:
        with StatementRecorder(db.get_bind()) as queries:
            operation = SqlAlchemyLibraryFacetManagement(db).merge_facets(
                "AUTHOR", ["source"], "target", None
            )["operation"]
            db.commit()
            assert queries.statement_count < 35
            assert (
                db.scalar(
                    select(func.count()).where(LibraryBookMetadata.author == "Another")
                )
                == count
            )
            assert (
                db.scalar(
                    select(func.count()).where(
                        LibraryReadableResourceFacet.facet_id == "target"
                    )
                )
                == count
            )
            queries.reset_after_warmup()
            UndoLibraryOperation(SqlAlchemyLibraryOperationManagement(db), db).execute(
                operation["id"], "admin", can_manage_system=True
            )
            assert queries.statement_count < 35
            assert (
                db.scalar(
                    select(func.count()).where(
                        LibraryBookMetadata.author == "Scale author"
                    )
                )
                == count
            )
            assert (
                db.scalar(
                    select(func.count()).where(LibraryBookFacet.facet_id == "source")
                )
                == count
            )
            assert (
                db.scalar(
                    select(func.count()).where(
                        LibraryReadableResourceFacet.facet_id == "source"
                    )
                )
                == count
            )
            assert (
                db.scalar(
                    select(func.count()).where(LibraryBookFacet.facet_id == "target")
                )
                == 0
            )
            assert (
                db.scalar(
                    select(func.count()).where(
                        LibraryReadableResourceFacet.facet_id == "target"
                    )
                )
                == 0
            )
            assert (
                db.get_one(LibraryBookFacet, ("source", "scale-book-001000")).sort_order
                == 1000
            )
    finally:
        connection.setlimit(sqlite3.SQLITE_LIMIT_VARIABLE_NUMBER, previous_limit)


def test_missing_target_on_later_undo_batch_rolls_back_whole_operation(db_session):
    db = db_session
    _linked_author(db, 502)
    operation = SqlAlchemyLibraryFacetManagement(db).rename_facet(
        "source", "Renamed", None
    )["operation"]
    db.commit()
    record = db.get_one(LibraryOperation, operation["id"])
    last_id = json.loads(record.inverse_json)["books"][-1]["id"]
    db.delete(db.get_one(LibraryBookMetadata, last_id))
    db.commit()
    with pytest.raises(ValueError, match="snapshot target does not exist"):
        UndoLibraryOperation(SqlAlchemyLibraryOperationManagement(db), db).execute(
            operation["id"], "admin", can_manage_system=True
        )
    assert (
        db.scalar(select(func.count()).where(LibraryBookMetadata.author == "Renamed"))
        == 501
    )
    assert db.get_one(LibraryFacet, "source").name == "Renamed"
    assert record.status == "COMPLETED"


@pytest.mark.parametrize(
    ("restore", "kind"),
    [(restore_book_metadata, "Book"), (restore_resource_metadata, "Resource")],
)
def test_stale_snapshot_records_original_database_error(db_session, restore, kind):
    rows = [{"id": "missing-a", "title": "A"}, {"id": "missing-b", "title": "B"}]
    with pytest.raises(
        ValueError, match=f"{kind} metadata snapshot target does not exist"
    ) as failure:
        restore(db_session, rows)
    cause = failure.value.__cause__
    assert isinstance(cause, StaleDataError)
    db_session.rollback()
    event = one_log(log_records())
    diagnostics = json.dumps(event.metadata_json["diagnostics"], ensure_ascii=False)
    assert str(cause) in diagnostics
    assert "StaleDataError" in diagnostics
    assert "operations.py" in diagnostics
