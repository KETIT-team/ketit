"""check_docs.py의 자체 테스트. 임시 폴더에 작은 저장소를 만들어 검사마다 걸려야 할 것이 걸리는지 본다."""
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import check_docs


class CheckDocsTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.root = pathlib.Path(self._tmp.name)

    def write(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")
        return path

    def test_accepts_short_guide_with_existing_paths(self):
        self.write("docs/README.md", "지도")
        guide = self.write("CLAUDE.md", "지침은 `docs/README.md`부터 읽는다. [지도](docs/README.md)")
        self.assertEqual(check_docs.check_guides(self.root, [guide]), [])

    def test_rejects_long_guide(self):
        guide = self.write("CLAUDE.md", "가" * (check_docs.GUIDE_LIMIT + 1))
        self.assertIn("글자", check_docs.check_guides(self.root, [guide])[0])

    def test_rejects_history(self):
        for text in ("2026-09-19 결정이다", "2026-09-19에 바꿨다", "S15P21B105-152에서 바꿨다", "홈은 #91에서 구현한다"):
            guide = self.write("CLAUDE.md", text)
            self.assertEqual(len(check_docs.check_guides(self.root, [guide])), 1, text)

    def test_allows_date_in_file_name_and_color(self):
        self.write("docs/2026-12-05-design.md", "")
        guide = self.write("CLAUDE.md", "`docs/2026-12-05-design.md`를 본다. 색은 `#151816`이다")
        self.assertEqual(check_docs.check_guides(self.root, [guide]), [])

    def test_rejects_counts_that_go_stale(self):
        guide = self.write("CLAUDE.md", "테스트 1,435개가 통과한다")
        self.assertIn("세면 바뀌는", check_docs.check_guides(self.root, [guide])[0])

    def test_rejects_time_pressure_as_reason(self):
        guide = self.write("CLAUDE.md", "시간이 없어서 캐시를 두지 않는다")
        self.assertIn("이유", check_docs.check_guides(self.root, [guide])[0])

    def test_rejects_missing_path_and_link(self):
        guide = self.write("CLAUDE.md", "`docs/none.md`와 [없는 문서](none.md)")
        self.assertEqual(len(check_docs.check_guides(self.root, [guide])), 2)

    def test_resolves_path_from_guide_folder_and_its_src(self):
        self.write("frontend/src/api/client.ts", "")
        guide = self.write("frontend/CLAUDE.md", "`src/api/client.ts`와 `api/client.ts`")
        self.assertEqual(check_docs.check_guides(self.root, [guide]), [])

    def test_rejects_requirement_without_acceptance_row(self):
        self.write("docs/requirements/a.md", "| AP-REG-001 | rule |\n| AC-AP-REG-001 | x |\n| AP-REG-002 | rule |\n")
        self.assertIn("AP-REG-002", check_docs.check_requirements(self.root)[0])

    def test_rejects_duplicate_requirement_and_endpoint(self):
        self.write("docs/requirements/a.md", "| AP-REG-001 | a |\n| AP-REG-001 | b |\n| AC-AP-REG-001 | x |\n")
        self.write("docs/api/a.md", "### GET /api/x\n### GET /api/x\n")
        self.assertEqual(len(check_docs.check_requirements(self.root)), 1)
        self.assertEqual(len(check_docs.check_endpoints(self.root)), 1)

    def test_rejects_undecided_words_only_in_normative_docs(self):
        self.write("docs/api/a.md", "응답은 " + "미" + "정이다")
        self.write("docs/superpowers/plans/a.md", "미" + "정")
        self.assertEqual(len(check_docs.check_undecided(self.root)), 1)


if __name__ == "__main__":
    unittest.main()
