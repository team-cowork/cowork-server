import unittest

from deploy.production.announce_release import description, section_items


class ReleaseSummaryTest(unittest.TestCase):
    repo = "https://github.com/team-cowork/cowork-server"

    def test_each_change_links_its_supporting_prs(self):
        body = ("## 배포 요약\n- #1180 MCP 도구 연결 요청 승인·거부 구현.\n"
                "- #1180, #1182 연결된 도구 권한 조회 및 연결 해제 구현.\n"
                "## 본문\n- #9 다른 항목")
        lines = description(section_items(body, "배포 요약"), self.repo).splitlines()
        pr = f"[PR#1180]({self.repo}/pull/1180)"
        self.assertEqual(lines, [
            f"• MCP 도구 연결 요청 승인·거부 구현, 연결된 도구 권한 조회 및 연결 해제 구현. {pr}",
            f"• 연결된 도구 권한 조회 및 연결 해제 구현. [PR#1182]({self.repo}/pull/1182)",
        ])

    def test_limit_counts_distinct_prs(self):
        items = ["#1 기능 추가"] * 6 + [f"#{n} 기능 수정" for n in range(2, 7)]
        lines = description(items, self.repo).splitlines()
        self.assertEqual(len(lines), 6)
        self.assertIn("[PR#5]", lines[4])
        self.assertTrue(lines[-1].startswith("외 1건"))

    def test_legacy_notes_and_unattributed_changes(self):
        lines = description(["#123 에서 로그인 오류를 수정하였습니다.", "캐시 설정 변경"], self.repo)
        self.assertEqual(lines, f"• 로그인 오류 수정. [PR#123]({self.repo}/pull/123)\n• 캐시 설정 변경.")

    def test_direct_commit_links_to_commit(self):
        sha = "a" * 40
        self.assertEqual(description([f"{sha} 에서 설정 변경"], self.repo),
                         f"• 설정 변경. [{sha[:7]}]({self.repo}/commit/{sha})")
