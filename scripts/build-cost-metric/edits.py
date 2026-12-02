#!/usr/bin/env python3
"""Apply or revert the scripted method-body edits of build-cost basket v1.

Usage:
  edits.py apply  <edit-id> <src-root> <backup-dir>
  edits.py revert <edit-id> <src-root> <backup-dir>
  edits.py classfile <edit-id>       # prints the class file (relative to src-root) whose bytecode the edit changes
  edits.py list
  edits.py check <src-root>          # exit 1 unless every target matches its pin and has exactly one anchor

Each edit extracts a local variable inside one method body. That is behavior-neutral and passes checkstyle, but it
changes the compiled bytecode (a new local-variable store and load), so up-to-date checks that ignore comment-only
changes still see it. The source file must match a pinned SHA-256, which is the same blob on every measured tree, so
the edited file is byte-identical across trees. revert writes the saved original back with a new mtime, so the next
build recompiles it.
"""
import hashlib
import os
import shutil
import sys

EDITS = {
    'sdk-core': {
        'file': 'core/sdk-core/src/main/java/software/amazon/awssdk/core/SdkBytes.java',
        'sha256': '672319d5e30e4b1466af1072134825d70970f4eaa91f61cd45508e208ab37e76',
        'old': '        return new SdkBytes(string.getBytes(charset));\n',
        'new': '        byte[] encoded = string.getBytes(charset);\n'
               '        return new SdkBytes(encoded);\n',
        'classfile': 'core/sdk-core/target/classes/software/amazon/awssdk/core/SdkBytes.class',
    },
    'utils': {
        'file': 'utils/src/main/java/software/amazon/awssdk/utils/BinaryUtils.java',
        'sha256': '63a5bdbc6e0f72aa6175c19c61aeb74516abca5b76f6703615cfc9b7b445c66f',
        'old': '        return Base16Lower.encodeAsString(data);\n',
        'new': '        String hex = Base16Lower.encodeAsString(data);\n'
               '        return hex;\n',
        'classfile': 'utils/target/classes/software/amazon/awssdk/utils/BinaryUtils.class',
    },
    's3': {
        'file': 'services/s3/src/main/java/software/amazon/awssdk/services/s3/internal/BucketUtils.java',
        'sha256': '59a5538322b6bef10cf797ae04f429559544420ab378d4612f3007dc1a6c9c57',
        'old': '        for (int i = 0; i < bucketName.length(); ++i) {\n',
        'new': '        int length = bucketName.length();\n'
               '        for (int i = 0; i < length; ++i) {\n',
        'classfile': 'services/s3/target/classes/software/amazon/awssdk/services/s3/internal/BucketUtils.class',
    },
    'codegen': {
        'file': 'codegen/src/main/java/software/amazon/awssdk/codegen/emitters/PoetGeneratorTask.java',
        'sha256': '2d77c9dcd185bfc9b8939681ff41ce304a65813893f4c4dfb217b329c0988756',
        'old': '            writer.write("\\n");\n',
        'new': '            String separator = "\\n";\n'
               '            writer.write(separator);\n',
        'classfile': 'codegen/target/classes/software/amazon/awssdk/codegen/emitters/PoetGeneratorTask.class',
    },
}


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def fail(msg):
    print('edits.py: ' + msg, file=sys.stderr)
    sys.exit(1)


def apply(edit, root, backup_dir):
    path = os.path.join(root, edit['file'])
    original = open(path, 'rb').read()
    if sha256(original) != edit['sha256']:
        fail('%s does not match the pinned original (sha256 %s); revert it first' % (path, sha256(original)))
    text = original.decode('utf-8')
    if text.count(edit['old']) != 1:
        fail('anchor occurs %d times in %s, expected 1' % (text.count(edit['old']), path))
    os.makedirs(backup_dir, exist_ok=True)
    shutil.copyfile(path, os.path.join(backup_dir, os.path.basename(path)))
    with open(path, 'wb') as f:
        f.write(text.replace(edit['old'], edit['new']).encode('utf-8'))
    print('applied %s: %s' % (edit['file'], sha256(open(path, 'rb').read())[:12]))


def revert(edit, root, backup_dir):
    path = os.path.join(root, edit['file'])
    saved = open(os.path.join(backup_dir, os.path.basename(path)), 'rb').read()
    if sha256(saved) != edit['sha256']:
        fail('backup of %s does not match the pinned original' % path)
    with open(path, 'wb') as f:
        f.write(saved)
    print('reverted %s: %s' % (edit['file'], sha256(open(path, 'rb').read())[:12]))


def main():
    if len(sys.argv) >= 2 and sys.argv[1] == 'list':
        for k, e in sorted(EDITS.items()):
            print('%-9s %s' % (k, e['file']))
        return
    if len(sys.argv) == 3 and sys.argv[1] == 'check':
        bad = 0
        for k, e in sorted(EDITS.items()):
            data = open(os.path.join(sys.argv[2], e['file']), 'rb').read()
            ok = sha256(data) == e['sha256'] and data.decode('utf-8').count(e['old']) == 1
            bad += 0 if ok else 1
            print('%-4s %-9s %s %s' % ('ok' if ok else 'BAD', k, sha256(data), e['file']))
        sys.exit(1 if bad else 0)
    if len(sys.argv) < 3 or sys.argv[2] not in EDITS:
        fail(__doc__)
    action, edit = sys.argv[1], EDITS[sys.argv[2]]
    if action == 'classfile':
        print(edit['classfile'])
    elif action == 'apply' and len(sys.argv) == 5:
        apply(edit, sys.argv[3], sys.argv[4])
    elif action == 'revert' and len(sys.argv) == 5:
        revert(edit, sys.argv[3], sys.argv[4])
    else:
        fail(__doc__)


if __name__ == '__main__':
    main()
