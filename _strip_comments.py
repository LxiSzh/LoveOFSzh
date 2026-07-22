import os
import sys

def strip_comments_slash(text):
    state = 'CODE'
    out = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        nxt = text[i+1] if i+1 < n else ''
        if state == 'CODE':
            if c == '/' and nxt == '/':
                state = 'LINE_COMMENT'
                i += 2
                continue
            if c == '/' and nxt == '*':
                state = 'BLOCK_COMMENT'
                i += 2
                continue
            if c == '"':
                state = 'STRING'
                out.append(c)
                i += 1
                continue
            if c == "'":
                state = 'CHAR'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 'STRING':
            if c == '\\' and nxt:
                out.append(c)
                out.append(nxt)
                i += 2
                continue
            if c == '"':
                state = 'CODE'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 'CHAR':
            if c == '\\' and nxt:
                out.append(c)
                out.append(nxt)
                i += 2
                continue
            if c == "'":
                state = 'CODE'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 'LINE_COMMENT':
            if c == '\n':
                state = 'CODE'
                out.append('\n')
                i += 1
                continue
            i += 1
            continue
        if state == 'BLOCK_COMMENT':
            if c == '*' and nxt == '/':
                state = 'CODE'
                i += 2
                continue
            if c == '\n':
                out.append('\n')
            i += 1
            continue
    return ''.join(out)

def strip_comments_hash(text):
    state = 'CODE'
    out = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        nxt = text[i+1] if i+1 < n else ''
        if state == 'CODE':
            if c == '#':
                state = 'LINE_COMMENT'
                i += 1
                continue
            if c == '"':
                state = 'STRING'
                out.append(c)
                i += 1
                continue
            if c == "'":
                state = 'CHAR'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 'STRING':
            if c == '\\' and nxt:
                out.append(c)
                out.append(nxt)
                i += 2
                continue
            if c == '"':
                state = 'CODE'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 'CHAR':
            if c == '\\' and nxt:
                out.append(c)
                out.append(nxt)
                i += 2
                continue
            if c == "'":
                state = 'CODE'
                out.append(c)
                i += 1
                continue
            out.append(c)
            i += 1
            continue
        if state == 'LINE_COMMENT':
            if c == '\n':
                state = 'CODE'
                out.append('\n')
                i += 1
                continue
            i += 1
            continue
    return ''.join(out)

def remove_blank_lines(text):
    lines = text.split('\n')
    result = []
    for line in lines:
        if line.strip() == '':
            continue
        result.append(line)
    if text.endswith('\n') and result:
        result.append('')
    return '\n'.join(result)

def process_file(path, mode):
    try:
        with open(path, 'r', encoding='utf-8') as f:
            original = f.read()
    except Exception as e:
        print(f"SKIP (read fail): {path} - {e}")
        return
    if mode == 'slash':
        stripped = strip_comments_slash(original)
    elif mode == 'hash':
        stripped = strip_comments_hash(original)
    else:
        return
    final = remove_blank_lines(stripped)
    if final != original:
        try:
            with open(path, 'w', encoding='utf-8', newline='') as f:
                f.write(final)
            print(f"OK: {path}")
        except Exception as e:
            print(f"FAIL (write): {path} - {e}")
    else:
        print(f"UNCHANGED: {path}")

def main():
    root = r'd:\LX\Ms\Workspace\LoveOFSzh'
    java_dirs = [
        os.path.join(root, 'src', 'main', 'java', 'com', 'lx', 'loveofszh'),
    ]
    native_dir = os.path.join(root, 'src', 'main', 'native')
    config_files = [
        os.path.join(root, 'build.gradle'),
        os.path.join(root, 'src', 'main', 'resources', 'META-INF', 'mods.toml'),
    ]
    count = 0
    for jd in java_dirs:
        for dirpath, dirs, files in os.walk(jd):
            for f in files:
                if f.endswith('.java'):
                    p = os.path.join(dirpath, f)
                    process_file(p, 'slash')
                    count += 1
    for f in os.listdir(native_dir):
        if f.endswith('.cpp') or f.endswith('.h') or f.endswith('.java'):
            p = os.path.join(native_dir, f)
            process_file(p, 'slash')
            count += 1
    for cf in config_files:
        if os.path.exists(cf):
            mode = 'hash' if cf.endswith('.toml') else 'slash'
            process_file(cf, mode)
            count += 1
    print(f"\nTotal files processed: {count}")

if __name__ == '__main__':
    main()
