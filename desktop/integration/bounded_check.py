"""Run a GUI check with a real external deadline and publish its diagnostic output."""
import subprocess
import sys
import tempfile
from pathlib import Path

script = Path(__file__).with_name(sys.argv[1] if len(sys.argv) > 1 else 'windows_shell_check.py')
with tempfile.TemporaryDirectory(prefix='phormi-gui-log-') as folder:
    output = Path(folder) / 'output.log'
    with output.open('w', encoding='utf-8') as log:
        process = subprocess.Popen([sys.executable, '-u', str(script)], stdout=log, stderr=log)
        try:
            code = process.wait(timeout=100)
        except subprocess.TimeoutExpired:
            subprocess.run(['taskkill', '/F', '/T', '/PID', str(process.pid)],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
            process.wait(timeout=30)
            code = 1
    text = output.read_text(encoding='utf-8', errors='replace')
    print(text, flush=True)
    for line in text.splitlines():
        if line.startswith('DIAGNOSTIC ') or line.startswith('  File ') or line.startswith('Thread ') or line.startswith('Timeout '):
            safe = line.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
            print('::notice::' + safe, flush=True)
    if code:
        tail = text[-18000:].replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
        print('::notice::GUI diagnostic output: ' + tail, flush=True)
        print('::error::Windows shell GUI check failed or timed out', flush=True)
    sys.exit(code)
