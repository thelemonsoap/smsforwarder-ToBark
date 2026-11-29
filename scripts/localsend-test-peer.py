"""PTY driver for the optional official-CLI interoperability test. Test data only."""
import os
import pty
import select
import signal
import subprocess
import sys

binary, config, destination, output = sys.argv[1:]
os.makedirs(config, exist_ok=True)
os.makedirs(destination, exist_ok=True)
master, slave = pty.openpty()
env = dict(os.environ, XDG_CONFIG_HOME=config, TERM="xterm-256color")
process = subprocess.Popen([binary, "--alias", "Official-CLI-Interop", "--port", "54831", "--destination", destination],
                           stdin=slave, stdout=slave, stderr=slave, env=env, start_new_session=True)
os.close(slave)
def stop(*_):
    process.terminate()
signal.signal(signal.SIGTERM, stop)
buffer = b""
try:
    with open(output, "wb", buffering=0) as log:
        while process.poll() is None:
            if not select.select([master], [], [], 0.25)[0]:
                continue
            try:
                data = os.read(master, 65536)
            except OSError:
                break
            log.write(data)
            buffer = (buffer + data)[-32768:]
            if b"Accept? Y/N" in buffer:
                # Never pair or auto-accept requests from arbitrary network devices.
                os.write(master, b"y" if b"SMSForwarder-Interop" in buffer else b"n")
                buffer = b""
finally:
    process.terminate()
    try:
        process.wait(timeout=3)
    except subprocess.TimeoutExpired:
        process.kill()
    os.close(master)
