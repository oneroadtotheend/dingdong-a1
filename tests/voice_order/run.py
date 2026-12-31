#!/usr/bin/env python3
"""Run the current local voice selection logic against in-memory providers."""
from pathlib import Path
import re
from subprocess import run
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
SRC = HERE.parents[1] / 'implementation'
controller = (SRC / 'LocalMusicController.java').read_text(encoding='utf-8')
brain = (SRC / 'NativeBrain.java').read_text(encoding='utf-8')


def extract(code, start, stop):
    i = code.index(start)
    return code[i:code.index(stop, i)]


play = extract(controller, 'private boolean runTrack(', 'public synchronized boolean interrupt(')
verdict = re.search(r'(return\s+[^;{}]+;)\s*}\s*$', play)
if not verdict:
    raise ValueError('runTrack lacks its final playback verdict')
blocks = {
    'ANSWER': extract(brain, 'public static final class Answer', 'private final Context'),
    'PARSER': extract(brain, 'private static String normalize', 'public Answer answer('),
    'SELECTION': extract(controller, 'private static boolean matchesTitle', 'private synchronized boolean stepVoice'),
    'CANCEL': extract(controller, 'private boolean cancelled(int ticket)', '\n'),
    'VERDICT': verdict.group(1),
}
if 'void chooseVoice(' not in blocks['SELECTION'] or 'Answer musicAnswer(' not in blocks['PARSER']:
    raise ValueError('voice methods moved')
code = (HERE / 'Voice286.java.in').read_text(encoding='utf-8')
for key, block in blocks.items():
    code = code.replace('/*' + key + '*/', block)
with TemporaryDirectory(dir=HERE) as temp:
    output = Path(temp) / 'Voice286.java'
    output.write_text(code, encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-proc:none', '-classpath', '.', output.name],
        cwd=temp, check=True, timeout=30)
    result = run(['java', '-Dfile.encoding=UTF-8', '-classpath', '.', 'Voice286'],
                 cwd=temp, timeout=20)
    raise SystemExit(result.returncode)
