"""Generate and verify synthetic QA tones. Requires Python 3, FFmpeg + FFprobe and a Chinese font.

Run: python scripts/make-fixtures.py
Override defaults with FFMPEG, FFPROBE, QA_FONT. No device is touched by this script.
"""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'build' / 'fixtures'
TOOLS = ROOT.parent / 'AlgerMusicPlayer' / 'resources' / 'tools' / 'converter' / 'win32-x64'
FFMPEG = os.environ.get('FFMPEG') or shutil.which('ffmpeg') or TOOLS / 'ffmpeg.exe'
PROBE = os.environ.get('FFPROBE') or shutil.which('ffprobe') or TOOLS / 'ffprobe.exe'
FONT = Path(os.environ.get('QA_FONT', 'C:/Windows/Fonts/msyhbd.ttc')).resolve(strict=True)
ARTIST = '音栖测试组'
TRACKS = [
    ('A-晨光.flac', '晨光', '声场测试', 330, 36, 'flac'),
    ('B-纯音.mp3', '纯音', '声场测试', 550, 18, 'libmp3lame'),
    ('C-晨光.m4a', '晨光', '第二版录音', 770, 27, 'aac'),
]


def generate(name, title, album, hz, seconds, codec):
    # A short silence before the ending is a distinctive seek-to-end cue.
    cmd = [FFMPEG, '-loglevel', 'error', '-nostdin', '-y', '-f', 'lavfi', '-i',
           f'sine=frequency={hz}:sample_rate=44100:duration={seconds}']
    if codec == 'flac':
        font = FONT.as_posix().replace(':', r'\:')
        cover = ('color=c=0x174847:s=512x512:r=1:d=1,'
                 'drawbox=x=42:y=42:w=428:h=428:color=0x97F9CD:t=3,'
                 f"drawtext=fontfile='{font}':text='晨光':fontsize=98:fontcolor=white:x=(w-tw)/2:y=170,"
                 f"drawtext=fontfile='{font}':text='音栖   01':fontsize=28:fontcolor=0x97F9CD:x=(w-tw)/2:y=318")
        cmd += ['-f', 'lavfi', '-i', cover, '-map', '0:a', '-map', '1:v',
                '-c:v', 'png', '-disposition:v', 'attached_pic', '-metadata:s:v', 'comment=Cover (front)']
    cmd += ['-c:a', codec, '-af', f"afade=t=in:d=0.1,volume=0:enable='between(t,{seconds-3},{seconds-2})',afade=t=out:st={seconds-1}:d=1",
            '-metadata', f'title={title}', '-metadata', f'artist={ARTIST}', '-metadata', f'album={album}', OUT / name]
    subprocess.run(cmd, check=True)
    info = json.loads(subprocess.check_output([PROBE, '-v', 'error', '-show_streams', '-show_format', '-of', 'json', OUT / name]))
    tags = {k.lower(): v for k, v in info['format']['tags'].items()}
    assert (tags['title'], tags['album'], tags['artist']) == (title, album, ARTIST)
    assert abs(float(info['format']['duration']) - seconds) < 0.15
    assert bool(any(s['disposition']['attached_pic'] for s in info['streams'])) == (codec == 'flac')
    print(name, hz, 'Hz', seconds, 's')


if __name__ == '__main__':
    OUT.mkdir(parents=True, exist_ok=True)
    for track in TRACKS:
        generate(*track)
    lrc = OUT / 'A-晨光.lrc'
    lrc.write_text(''.join(f'[00:{pos:02d}.00]音栖 · 第 {pos//3+1} 个同步点\n' for pos in range(0, 36, 3)), encoding='utf-8')
    files = [OUT / row[0] for row in TRACKS] + [lrc]
    (ROOT / 'build' / 'fixtures.sha256').write_text(''.join(
        f'{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}\n' for file in files), encoding='utf-8')
