import http.server,os,sys,threading,os,subprocess
class H(http.server.SimpleHTTPRequestHandler):
    def log_message(self,*a): pass
    def do_POST(self):
        print(self.rfile.read(int(self.headers['Content-Length'])).decode(),flush=True)
        self.send_response(200); self.end_headers(); threading.Thread(target=self.server.shutdown).start()
os.chdir(sys.argv[1]); s=http.server.ThreadingHTTPServer(('localhost',0),H)
p=subprocess.Popen(sys.argv[2:]+[f'http://localhost:{s.server_port}/{os.environ.get("PAGE", "speed.html?auto")}'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
t=threading.Timer(120,lambda:(print('timed out'),s.shutdown())); t.start(); s.serve_forever(); t.cancel(); p.terminate()
