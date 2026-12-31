import os
import unittest
from unittest.mock import patch
import aria_chart_checkpoint as cp


class MigrationTest(unittest.TestCase):
    @patch.dict(os.environ, GITHUB_REPOSITORY="jssantogit/Aria", GITHUB_REF_NAME="main")
    @patch.object(cp, "bootstrap", return_value={"seed": True})
    @patch.object(cp, "get")
    def test_only_before_first_success(self, get, bootstrap):
        get.side_effect = [{"artifacts": []}, {"artifacts": []}, {"workflow_runs": []}]
        self.assertEqual(cp.restore(None), {"seed": True})
        get.side_effect = [{"artifacts": []}, {"artifacts": []}, {"workflow_runs": [{}]}]
        with self.assertRaisesRegex(ValueError, "without a restorable"):
            cp.restore(None)
        bootstrap.assert_called_once()

    @patch.object(cp, "get")
    def test_wrong_digest_rejected_before_download(self, get):
        repo = "jssantogit/Aria"
        sha = "09d8bb8f17e59ddef46079e79c9a1c21ad7bf4a3"
        run = dict(id=cp.SEED_RUN, head_sha=sha, conclusion="success", event="push",
                   path=".github/workflows/aria-reverse-audit.yml",
                   head_branch="feat/aria-genre-collections-20261229",
                   repository=dict(id=1, full_name=repo), head_repository=dict(id=1))
        artifact = dict(workflow_run=run, id=cp.SEED_ARTIFACT, name=cp.STATE,
                        expired=False, digest="changed")
        get.side_effect = [run, artifact]
        with self.assertRaisesRegex(ValueError, "Untrusted"):
            cp.bootstrap("api", repo, None)


if __name__ == "__main__":
    unittest.main()
