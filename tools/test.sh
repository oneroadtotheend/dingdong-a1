#!/usr/bin/env bash
# Generated silence and in-memory catalogs only. No speaker or cloud account needed.
set -euo pipefail
cd "$(dirname "$0")/.."
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
python3 tests/voice_order/run.py
python3 tests/test_voice_title_287.py
python3 tests/test_voice_artist_289.py
python3 tests/test_voice_volume_288.py
python3 - "$out" <<'PY'
import sys,struct
from pathlib import Path
dest=Path(sys.argv[1])
def chunk(tag, data):
    return tag+struct.pack('<I',len(data))+data+b'\x00'*(len(data)%2)
def wave(rate=16000,extra=b'',data=struct.pack('<3h',123,-456,789)):
    fmt=struct.pack('<HHIIHH',1,1,rate,rate*2,2,16)
    return chunk(b'RIFF',b'WAVE'+chunk(b'fmt ',fmt)+extra+chunk(b'data',data))
for name,data in [('plain',wave()),('metadata',wave(extra=chunk(b'JUNK',b'xyz'))),
                  ('wrong-rate',wave(8000)),('truncated',wave()[:-1]),('odd-data',wave(data=b'123'))]:
    (dest/(name+'.wav')).write_bytes(data)
PY
javac -encoding UTF-8 -d "$out" implementation/{Pcm48Writer,PcmWav,RecordingEndpoint}.java tests/{Pcm48Writer,PcmWav,RecordingEndpoint}Test.java
for name in Pcm48Writer PcmWav RecordingEndpoint; do
 java -ea -cp "$out" "com.dingdong.wake.${name}Test" "$out"
done
