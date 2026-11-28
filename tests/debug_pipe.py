# SPDX-License-Identifier: AGPL-3.0-only
import os,subprocess,threading,sys,time
from pathlib import Path
p=Path("build/staged-alpha/NPU-Coder/payload").resolve()
args=[str(p/"python/python.exe"),"-I","-B","-u","-c",
      "import sys,runpy,faulthandler;faulthandler.enable();faulthandler.dump_traceback_later(7,repeat=True);sys.argv=sys.argv[1:];runpy.run_path(sys.argv[0],run_name='__main__')",
      str(p/"backend/worker.py"),str(p/"model"),str(p.parent/"debug-cache")]
env={k:v for k,v in os.environ.items() if k.upper() in {"SYSTEMROOT","WINDIR","TEMP","TMP","LOCALAPPDATA"}}
env["PATH"]=str(Path(env["SYSTEMROOT"])/"System32")
env["OPENVINO_LOG_LEVEL"]="3"
child=subprocess.Popen(args,cwd=p,env=env,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
def read():
    for line in child.stdout:
        print(line.decode("utf-8","replace").strip(),flush=True)
threading.Thread(target=read,daemon=True).start()
try:
    time.sleep(18)
finally:
    child.stdin.close()
    child.wait(timeout=10)
