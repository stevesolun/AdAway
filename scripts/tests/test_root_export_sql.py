"""Unprivileged SQLite checks of SQL extracted from HostEntryDao, not Room execution."""

import json
import os
from pathlib import Path
import re
import sqlite3
import unittest


DAO = Path(__file__).resolve().parents[2] / (
    "app/src/main/kotlin/org/adaway/db/dao/HostEntryDao.kt"
)


class DaoSql:
    def __init__(self):
        self.source = Path(os.environ.get("ROOT_EXPORT_DAO", DAO)).read_text()
        self.constants = dict(re.findall(
            r"^        const val (\w+)\s*=\s*(.*?)(?=\n        \S|\n\n)",
            self.source, re.M | re.S
        ))
        self.queries = dict((name, expression) for expression, name in re.findall(
            r"@Query\((.*?)\)\s*\n    fun (\w+)\(", self.source, re.S
        ))

    def expand(self, expression, variables=None):
        variables = variables or {}
        result = []
        # Only quoted string literals, identifiers and concatenation are accepted.
        tokens = re.compile(r'\s*("(?:\\.|[^"\\])*"|[A-Za-z_]\w*|\+)')
        position = 0
        while position < len(expression.rstrip()):
            match = tokens.match(expression, position)
            if match is None:
                raise ValueError(expression[position:])
            token = match.group(1)
            position = match.end()
            if token.startswith('"'):
                result.append(json.loads(token))
            elif token in variables:
                result.append(str(variables[token]))
            elif token != "+":
                result.append(self.expand(self.constants[token], variables))
        return "".join(result)

    def query(self, name):
        return self.expand(self.queries[name])

    def method(self, name):
        return re.search(
            r"    private fun " + name + r"\(.*?\n    }", self.source, re.S
        ).group()

    def copy_redirects(self, db, user_rules):
        body = self.method("insertRootExportStagedRedirectedRows")
        branches = re.search(
            r"val sourceWhere = if \(userRules\)\s*(.*?)\s+else\s+(.*?)(?=\n        \S)",
            body, re.S
        )
        variables = {"activeGeneration": 2}
        variables["sourceWhere"] = self.expand(
            branches.group(1 if user_rules else 2), variables
        )
        expression = re.search(r"db\.execSQL\((.*?)\)\n", body, re.S).group(1)
        db.execute(self.expand(expression, variables))

    def dedupe(self, db):
        for expression in re.findall(
            r"db\.execSQL\((.*?)\)\n",
            self.method("dedupeRootExportRowsByPrecedence"), re.S
        ):
            db.execute(self.expand(expression))


class RootExportSqlTest(unittest.TestCase):
    def setUp(self):
        self.sql = DaoSql()
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE hosts_sources(id INTEGER PRIMARY KEY, enabled INTEGER);
            INSERT INTO hosts_sources VALUES (1, 1), (2, 1), (3, 1), (4, 1);
            CREATE TABLE root_host_entries_stage(id INTEGER PRIMARY KEY, host TEXT,
                reverse_host TEXT, type INTEGER, redirection TEXT,
                source_id INTEGER, generation INTEGER);
            CREATE TABLE root_host_entries(id INTEGER PRIMARY KEY, host TEXT,
                reverse_host TEXT, kind INTEGER, type INTEGER, redirection TEXT);
            CREATE TABLE root_export_skip_stage_ids(id INTEGER PRIMARY KEY);
        """)
        # getActiveWinner reads the published generation and requires the Room kind/host index.
        schema = DAO.parents[7] / "schemas/org.adaway.db.AppDatabase/33.json"
        for entity in json.loads(schema.read_text())["database"]["entities"]:
            table = entity["tableName"]
            if table in ("hosts_lists", "hosts_meta"):
                for ddl in [entity, *entity["indices"]]:
                    self.db.execute(ddl["createSql"].replace("${TABLE_NAME}", table))
        self.db.execute("INSERT INTO hosts_meta(id, active_generation) VALUES (0, 2)")

    def stage(self, row_id, host, source=2, generation=2, address=None):
        entry_type = 0 if address is None else 2
        self.db.execute("INSERT INTO root_host_entries_stage VALUES (?, ?, ?, ?, ?, ?, ?)",
                        (row_id, host, host, entry_type, address, source, generation))
        self.db.execute("INSERT INTO hosts_lists(id, host, reverse_host, kind, type, redirection, "
                        "source_id, generation, enabled) VALUES (?, ?, ?, 0, ?, ?, ?, ?, 1)",
                        (row_id, host, host, entry_type, address, source, generation))

    def runtime_redirect(self, host):
        # resolveRootEntry passes exactly one candidate, the normalized host without parents.
        host = host.lower()
        cursor = self.db.cursor()
        cursor.row_factory = sqlite3.Row
        winner = cursor.execute(self.sql.query("getActiveWinner"),
                                {"host": host, "candidates": host}).fetchone()
        self.assertIsNotNone(winner, host)
        self.assertEqual((host, 0, 2), (winner["host"], winner["kind"], winner["type"]))
        return winner["redirection"]

    def assert_stage_readers(self, expected):
        for method in ("getAllForRootHostsFileStageMaterialized",
                       "getRootHostsFileCursorStageMaterialized"):
            cursor = self.db.execute(self.sql.query(method), {"activeGeneration": 2})
            columns = [column[0] for column in cursor.description]
            rows = [dict(zip(columns, row)) for row in cursor]
            self.assertEqual(len(expected), len(rows), method)
            self.assertEqual(expected, {row["host"]: row["redirection"] for row in rows})
        count = self.db.execute(self.sql.query("getRootExportStageBackedEntryCountNow"),
                                {"activeGeneration": 2}).fetchone()[0]
        self.assertEqual(len(expected), count)
        for ipv6 in (False, True):
            method = "getRootHostsFileChunkCursorStageMaterialized" + ("Ipv6" if ipv6 else "")
            self.assert_chunks(method, expected, ipv6)

    def assert_chunks(self, method, expected, ipv6):
        after_id = 0
        lines = []
        total = 0
        # One-row pages expose holes in stage IDs and export-ID allocation mistakes.
        for _ in range(len(expected) + 2):
            chunk, last_id, count = self.db.execute(self.sql.query(method), {
                "activeGeneration": 2, "afterId": after_id, "limit": 1,
                "redirectionIpv4": "0.0.0.0", "redirectionIpv6": "::",
                "lineSeparator": "\n",
            }).fetchone()
            if count == 0:
                self.assertIsNone(chunk)
                break
            self.assertGreater(last_id, after_id)
            after_id = last_id
            total += count
            lines.extend(chunk.splitlines())
        else:
            self.fail("chunk traversal did not terminate")
        expected_lines = []
        for host, address in expected.items():
            expected_lines.append((address or "0.0.0.0") + " " + host)
            if ipv6 and address is None:
                expected_lines.append(":: " + host)
        self.assertEqual(len(expected), total)
        self.assertCountEqual(expected_lines, lines)

    def test_stage_readers_follow_disable_reenable_delete_and_generation(self):
        self.stage(1, "toggle.block.example", source=3)
        self.stage(2, "toggle.redirect.example", source=3, address="9.9.9.9")
        self.stage(3, "deleted.example", source=4)
        self.stage(4, "stale.example", generation=1)
        self.stage(5, "future.example", generation=3)
        self.stage(6, "skipped.example")
        self.stage(100, "active.example")
        self.stage(200, "user.example", source=1, generation=0)
        self.db.execute("INSERT INTO root_export_skip_stage_ids VALUES (6)")
        self.db.execute("DELETE FROM hosts_sources WHERE id = 4")
        self.db.execute("UPDATE hosts_sources SET enabled = 0 WHERE id = 3")
        expected = {"active.example": None, "user.example": None}
        self.assert_stage_readers(expected)
        self.db.execute("UPDATE hosts_sources SET enabled = 1 WHERE id = 3")
        self.assert_stage_readers({**expected, "toggle.block.example": None,
                                   "toggle.redirect.example": "9.9.9.9"})
        self.db.execute("DELETE FROM hosts_sources WHERE id = 3")
        self.assert_stage_readers(expected)

    def test_copied_redirects_match_runtime_in_both_import_orders(self):
        for reverse_order in (False, True):
            with self.subTest(reverse_order=reverse_order):
                self.db.executescript("DELETE FROM root_host_entries_stage;"
                                     "DELETE FROM hosts_lists; DELETE FROM root_host_entries;")
                candidates = [
                    ("priority.example", 3, 2, "1.1.1.1"),
                    ("priority.example", 2, 2, "9.9.9.9"),
                    ("same-source.example", 2, 2, "9.9.9.9"),
                    ("same-source.example", 2, 2, "1.1.1.1"),
                    ("same-source.example", 2, 2, "1.1.1.1"),
                    ("user.example", 2, 2, "1.1.1.1"),
                    ("user.example", 1, 0, "8.8.8.8"),
                    ("priority.example", 2, 1, "0.0.0.1"),
                    ("disabled.example", 4, 2, "2.2.2.2"),
                ]
                if reverse_order:
                    candidates.reverse()
                for index, (host, source, generation, address) in enumerate(candidates):
                    self.stage(index + 10, host, source, generation, address)
                self.db.execute("UPDATE hosts_sources SET enabled = 0 WHERE id = 4")
                self.db.execute("UPDATE hosts_lists SET enabled = 0 WHERE source_id = 4")
                self.db.execute("INSERT INTO root_host_entries VALUES "
                                "(500, 'priority.example', '', 0, 0, NULL), "
                                "(600, 'blocked.example', '', 0, 0, NULL)")
                self.sql.copy_redirects(self.db, False)
                self.sql.copy_redirects(self.db, True)
                self.sql.dedupe(self.db)
                expected = {"blocked.example": None}
                for host, address in (("priority.example", "9.9.9.9"),
                                      ("same-source.example", "1.1.1.1"),
                                      ("user.example", "8.8.8.8")):
                    expected[host] = self.runtime_redirect(host)
                    self.assertEqual(address, expected[host], host)
                actual = self.db.execute("SELECT host, redirection FROM root_host_entries").fetchall()
                self.assertEqual(len(expected), len(actual))
                self.assertEqual(expected, dict(actual))
                for ipv6 in (False, True):
                    method = "getRootHostsFileChunkCursorMaterialized" + ("Ipv6" if ipv6 else "")
                    self.assert_chunks(method, expected, ipv6)

    def test_stage_chunk_plans_keep_keyset_and_source_primary_key_lookups(self):
        for suffix in ("", "Ipv6"):
            query = self.sql.query("getRootHostsFileChunkCursorStageMaterialized" + suffix)
            plan = "\n".join(row[3] for row in self.db.execute("EXPLAIN QUERY PLAN " + query, {
                "activeGeneration": 2, "afterId": 10, "limit": 1000,
                "redirectionIpv4": "0.0.0.0", "redirectionIpv6": "::", "lineSeparator": "\n",
            }))
            self.assertRegex(plan, r"SEARCH entry USING INTEGER PRIMARY KEY \(rowid>\?\)")
            self.assertRegex(plan, r"SEARCH source USING INTEGER PRIMARY KEY \(rowid=\?\)")
            self.assertNotIn("USE TEMP B-TREE", plan)

    def test_uncached_redirect_cursor_first_row_matches_runtime(self):
        for source, method in ((1, "getRootRedirectedUserCursorActive"),
                               (2, "getRootRedirectedSourceCursorActive")):
            for addresses in (("9.9.9.9", "1.1.1.1"), ("1.1.1.1", "9.9.9.9")):
                with self.subTest(source=source, addresses=addresses):
                    self.db.execute("DELETE FROM hosts_lists")
                    self.db.execute("DELETE FROM root_host_entries_stage")
                    for i, address in enumerate(addresses):
                        self.stage(i + 1, "tie.example", source=source, address=address)
                    self.stage(3, "tie.example", source=3, address="1.0.0.1")
                    runtime = self.runtime_redirect("tie.example")
                    self.assertEqual("1.1.1.1", runtime)
                    # ActiveRootHostsCursor keeps the first redirect for a host.
                    first = self.db.execute(self.sql.query(method), {"activeGeneration": 2}).fetchone()
                    self.assertEqual(("tie.example", 2, runtime), first)

    def test_allow_underscore_is_literal_in_runtime_and_root_export(self):
        self.db.executescript("""
            INSERT INTO hosts_lists(host, type, kind, enabled, source_id, generation) VALUES
                ('ad_slot.example', 1, 0, 1, 1, 0),
                ('wild_?.example', 1, 0, 1, 2, 2),
                ('suffix_key.example', 1, 1, 1, 2, 2),
                ('legacy%.example', 1, 0, 1, 2, 2);
        """)
        cases = {"ad_slot.example": True, "adxslot.example": False,
                 "wild_x.example": True, "wildxx.example": False,
                 "child.suffix_key.example": True, "child.suffixxkey.example": False,
                 "legacy123.example": True}
        for i, (host, allowed) in enumerate(cases.items()):
            self.stage(i + 10, host)
            with self.subTest(host=host):
                actual, = self.db.execute(self.sql.query("isAllowedByActiveRule"),
                                          {"host": host}).fetchone()
                self.assertEqual(allowed, actual)
        exported = {r[0] for r in self.db.execute(self.sql.query("getAllForRootHostsFileActive"))}
        self.assertEqual({h for h, allowed in cases.items() if not allowed}, exported)


if __name__ == "__main__":
    unittest.main()
