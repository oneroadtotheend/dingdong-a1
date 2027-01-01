"""Run the A1 artist-request parser and selection loop against in-memory catalogs."""
from pathlib import Path
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
SRC = HERE.parent / "implementation"


def section(text, start, stop):
    i = text.index(start)
    return text[i:text.index(stop, i)]


def fixture():
    brain = (SRC / "NativeBrain.java").read_text(encoding="utf-8")
    player = (SRC / "LocalMusicController.java").read_text(encoding="utf-8")
    blocks = {
        "ANSWER": section(brain, "public static final class Answer", "private final Context"),
        "PARSER": section(brain, "private static String normalize", "public Answer answer("),
        "SELECTION": section(player, "private static boolean matchesTitle", "private synchronized boolean stepVoice"),
        "CANCEL": section(player, "private boolean cancelled(int ticket)", "\n"),
    }
    text = (HERE / "voice_artist_289" / "VoiceArtist289.java.in").read_text(encoding="utf-8")
    for key, value in blocks.items():
        text = text.replace("/*" + key + "*/", value)
    return text


class VoiceArtist289(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temp.cleanup)
        cls.directory = Path(temp.name)
        java = cls.directory / "VoiceArtist289.java"
        java.write_text(fixture(), encoding="utf-8")
        subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "-classpath", ".", java.name],
                       cwd=cls.directory, check=True, timeout=30)

    def scenario(self, case, command="播放孙燕姿的歌。"):
        result = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-classpath", ".", "VoiceArtist289",
                                 case, command], cwd=self.directory, capture_output=True,
                                encoding="utf-8", timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_exact_spoken_request(self):
        self.scenario("first")

    def test_i_want_to_hear(self):
        self.scenario("first", "我想听孙燕姿的歌曲")

    def test_one_song(self):
        self.scenario("first", "放一首孙燕姿的歌")

    def test_some_music(self):
        self.scenario("first", "来点孙燕姿的音乐")

    def test_requested_song_ending_in_de(self):
        self.scenario("title", "播放孙燕姿的我怀念的")

    def test_joint_credit(self):
        self.scenario("joint")

    def test_no_matching_artist_one_prompt(self):
        self.scenario("no-match")

    def test_first_source_wrong_artist(self):
        self.scenario("next")

    def test_first_source_fails_to_start(self):
        self.scenario("failed")

    def test_nas_receives_artist_name(self):
        self.scenario("nas")

    def test_explicit_kugou(self):
        self.scenario("kugou", "用酷狗音乐播放孙燕姿的歌")

    def test_explicit_kugou_no_match(self):
        self.scenario("kugou-missing", "用酷狗音乐播放孙燕姿的歌")

    def test_cancel_during_search(self):
        self.scenario("cancel")


if __name__ == "__main__":
    unittest.main(verbosity=2)
