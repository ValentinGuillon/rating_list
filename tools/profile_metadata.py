"""Portable profile metadata helpers; mirrors ProfileContent.kt byte for byte.

This digest is for identifying content changes, not for authenticating a backup.
Inputs are canonical Rating List portable values (as produced by the app).
"""
import hashlib
import struct
import uuid
from datetime import datetime, timezone


def content_fingerprint(collections):
    digest = hashlib.sha256()

    def parts(*values):
        for value in values:
            if value is None:
                digest.update(struct.pack('>i', -1))
            else:
                text = ('true' if value else 'false') if isinstance(value, bool) else str(value)
                data = text.encode('utf-8')
                digest.update(struct.pack('>i', len(data)))
                digest.update(data)

    parts('rating-list-content-v1', len(collections))
    for c in sorted(collections, key=lambda x: x['id']):
        parts(c['id'], c['name'], c['archived'], c['creationOrder'], c['secondaryFieldId'], len(c['fields']))
        for f in sorted(c['fields'], key=lambda x: x['id']):
            parts(f['id'], f['name'], f['type'], f['position'], f['sortable'], f['primary'], f['archived'])
        parts(len(c['cards']))
        for k in sorted(c['cards'], key=lambda x: x['id']):
            parts(k['id'], k['addedAt'])
        parts(len(c['choiceOptions']))
        for o in sorted(c['choiceOptions'], key=lambda x: x['id']):
            parts(o['id'], o['fieldId'], o['label'], o['position'])
        parts(len(c['values']))
        for v in sorted(c['values'], key=lambda x: (x['cardId'], x['fieldId'])):
            parts(v['cardId'], v['fieldId'], v['text'], v['number'], v['firstYear'], v['latestYear'], v['choiceOptionId'])
            entries = v['dateEntries']
            parts(None if entries is None else len(entries))
            for e in entries or []:
                r = e['reminder']
                parts(e['id'], r is not None)
                if r is not None:
                    parts(r['pattern'], r['repeat'], r['offsetSeconds'], r['enabled'], r['onceAt'])
    return digest.hexdigest()


def new_metadata(collections, identifier=None, exported_at=None):
    """New independent lineage for a synthetic fixture or an old-format conversion."""
    identifier = identifier or (lambda _: str(uuid.uuid4()))
    exported_at = exported_at or datetime.now(timezone.utc).isoformat(timespec='milliseconds').replace('+00:00', 'Z')
    nonempty = bool(collections)
    return dict(profileId=identifier('profile'), revision=1 if nonempty else 0,
                stateId=identifier('state'), parentStateId=identifier('parent') if nonempty else None,
                backupId=identifier('backup'), previousBackupId=None, exportedAt=exported_at,
                contentHash=content_fingerprint(collections))
