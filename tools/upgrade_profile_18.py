#!/usr/bin/env python3
"""One-time, offline development upgrade of an app-produced format-18 backup.

Usage: python3 tools/upgrade_profile_18.py OLD.json NEW.json
       python3 tools/upgrade_profile_18.py OLD.zip NEW.zip
The original is never modified, and an existing destination is never replaced.
The app still performs its complete validation on import. The timestamp is the
creation time of the NEW backup, not an invented date for the old export.
"""
import argparse
import hashlib
import json
import os
import re
import tempfile
import zipfile
from pathlib import Path
from profile_metadata import new_metadata

MAX_JSON = 32 * 1024 * 1024
MAX_IMAGE = 64 * 1024 * 1024
MAX_ARCHIVE = 2 * 1024 * 1024 * 1024


def upgrade_json(data):
    if len(data) > MAX_JSON:
        raise ValueError('Profile JSON exceeds the supported size')
    profile = json.loads(data.decode('utf-8-sig'))
    if profile.get('format') != 'rating-list-profile' or profile.get('version') != 18:
        raise ValueError('Expected an app-produced Rating List format-18 backup')
    profile['version'] = 19
    profile['metadata'] = new_metadata(profile['collections'])
    result = (json.dumps(profile, ensure_ascii=False, indent=2, allow_nan=False) + '\n').encode('utf-8')
    if len(result) > MAX_JSON:
        raise ValueError('Converted profile JSON exceeds the supported size')
    images = set()
    for c in profile['collections']:
        image_fields = {f['id'] for f in c['fields'] if f['type'] == 'IMAGES'}
        for v in c['values']:
            if v['fieldId'] in image_fields:
                images.update(v['text'].split(','))
    if any(not re.fullmatch('[0-9a-f]{64}', h) for h in images):
        raise ValueError('Invalid image reference')
    return result, images


def convert(src, dst):
    if dst.exists() or src.resolve() == dst.resolve():
        raise FileExistsError('Choose a new destination; existing files are never replaced')
    if not dst.parent.is_dir():
        raise ValueError('Destination directory does not exist')
    is_zip = zipfile.is_zipfile(src)
    if dst.suffix.lower() != ('.zip' if is_zip else '.json'):
        raise ValueError('Destination extension must match the backup type')
    fd, temp_name = tempfile.mkstemp(prefix='.rating-list-upgrade-', dir=dst.parent)
    os.close(fd)
    temp = Path(temp_name)
    try:
        if is_zip:
            if src.stat().st_size > MAX_ARCHIVE:
                raise ValueError('Backup archive exceeds the supported size')
            with zipfile.ZipFile(src) as old:
                infos = old.infolist()
                names = [e.filename for e in infos]
                if len(names) != len(set(names)) or len(names) > 100002 or 'profile.json' not in names:
                    raise ValueError('Invalid ZIP entry list')
                if sum(e.file_size for e in infos) > MAX_ARCHIVE:
                    raise ValueError('Expanded backup exceeds the supported size')
                for e in infos:
                    if e.filename == 'profile.json':
                        limit = MAX_JSON
                    elif e.filename == 'images/' and e.is_dir():
                        limit = 0
                    elif re.fullmatch(r'images/[0-9a-f]{64}', e.filename) and not e.is_dir():
                        limit = MAX_IMAGE
                    else:
                        raise ValueError('Unexpected ZIP entry: ' + e.filename)
                    if e.file_size > limit:
                        raise ValueError('Oversized ZIP entry: ' + e.filename)
                data, images = upgrade_json(old.read('profile.json'))
                if not {'images/' + h for h in images}.issubset(names):
                    raise ValueError('Missing referenced image')
                if sum(e.file_size for e in infos if e.filename != 'profile.json') + len(data) > MAX_ARCHIVE:
                    raise ValueError('Converted backup exceeds the supported size')
                with zipfile.ZipFile(temp, 'w', compression=zipfile.ZIP_DEFLATED) as new:
                    new.writestr('profile.json', data)
                    for e in infos:
                        if e.filename in ('profile.json', 'images/'):
                            continue
                        digest = hashlib.sha256()
                        with old.open(e) as inp, new.open(e.filename, 'w') as out:
                            while True:
                                chunk = inp.read(65536)
                                if not chunk:
                                    break
                                digest.update(chunk)
                                out.write(chunk)
                        if digest.hexdigest() != e.filename.split('/')[1]:
                            raise ValueError('Image hash mismatch: ' + e.filename)
                if temp.stat().st_size > MAX_ARCHIVE:
                    raise ValueError('Converted backup archive exceeds the supported size')
        else:
            if src.stat().st_size > MAX_JSON:
                raise ValueError('Profile JSON exceeds the supported size')
            data, images = upgrade_json(src.read_bytes())
            if images:
                raise ValueError('Images require the original ZIP backup')
            temp.write_bytes(data)
        # Atomic publication without replacing an existing destination (Ubuntu).
        with temp.open('rb') as stream:
            os.fsync(stream.fileno())
        os.link(temp, dst)
    finally:
        temp.unlink(missing_ok=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path)
    args = parser.parse_args()
    convert(args.source, args.destination)
    print('Created:', args.destination, '(original unchanged; validate by importing in R21)')
