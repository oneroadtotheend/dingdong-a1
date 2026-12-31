"""Offline regression for voice title fallback. Run with python3 tests/test_voice_title_287.py."""
from pathlib import Path
import subprocess
import tempfile
import unittest


HERE = Path(__file__).resolve().parent
SRC = HERE.parent / "implementation"


def section(code, start, end):
    pos = code.index(start)
    return code[pos:code.index(end, pos)]


def fixture():
    """Compile the production parser and selection loop, with provider and audio fakes."""
    brain = (SRC / "NativeBrain.java").read_text(encoding="utf-8")
    player = (SRC / "LocalMusicController.java").read_text(encoding="utf-8")
    blocks = {
        "ANSWER": section(brain, "public static final class Answer", "private final Context"),
        "PARSER": section(brain, "private static String normalize", "public Answer answer("),
        "SELECT": section(player, "private static boolean matchesTitle", "private synchronized boolean stepVoice"),
        "CANCEL": section(player, "private boolean cancelled(int ticket)", "\n"),
    }
    code = (HERE / "voice_title_287" / "VoiceTitle287.java.in").read_text(encoding="utf-8")
    for name, body in blocks.items():
        code = code.replace("/*" + name + "*/", body)
    return code


class VoiceTitle287(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        work = tempfile.TemporaryDirectory()
        cls.addClassCleanup(work.cleanup)
        cls.directory = Path(work.name)
        source = cls.directory / "VoiceTitle287.java"
        source.write_text(fixture(), encoding="utf-8")
        subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "-classpath", ".", source.name],
                       cwd=cls.directory, check=True, timeout=30)

    def scenario(self, case):
        run = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-classpath", ".", "VoiceTitle287", case],
                             cwd=self.directory, capture_output=True, encoding="utf-8", timeout=10)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)

    def test_provider_failure_then_nas_title_and_artist(self):
        self.scenario("fallback")

    def test_preserve_de_inside_title(self):
        self.scenario("inner-de")

    def test_nas_only_without_previous_candidate(self):
        self.scenario("nas-only")

    def test_use_previous_metadata_when_speech_omits_separator(self):
        self.scenario("no-de")

    def test_different_artist_only(self):
        self.scenario("cover")

    def test_explicit_kugou_never_searches_nas(self):
        self.scenario("explicit")

    def test_exact_hit_avoids_redundant_lookup(self):
        self.scenario("exact")

    def test_cancel_while_searching(self):
        self.scenario("cancel")


if __name__ == "__main__":
    unittest.main(verbosity=2)
