#!/usr/bin/env python3
# 假的 C4 adbd（安裝器 v0.1 測試用）。不是 C4，只用來在電腦上驗證 App 的協定與流程。
# 支援：CNXN（不需認證，和 Merlin 的 C4 一樣）、多條 stream 同時進行（多執行緒）、
#       shell:（用真的 bash 執行；/data/、/VERSION、devicetree model 換到暫存根目錄）、
#       sync:（STAT/SEND/RECV/QUIT）、reverse:forward / reverse:killforward-all（在本機開監聽埠，
#       有程式連進來就送 OPEN 給主機，雙向轉送，嚴格檢查流量控制）、第二次 CNXN 直接報錯（comma adbd 會卡死）。
# 用法：python3 fake_c4.py PORT ROOT
import os, socket, struct, subprocess, sys, threading, time

def cmd(s): return struct.unpack('<I', s.encode())[0]
CNXN, OPEN, OKAY, CLSE, WRTE = map(cmd, ['CNXN', 'OPEN', 'OKAY', 'CLSE', 'WRTE'])
NAMES = {CNXN: 'CNXN', OPEN: 'OPEN', OKAY: 'OKAY', CLSE: 'CLSE', WRTE: 'WRTE'}
PORT = int(sys.argv[1]); ROOT = sys.argv[2]
# v0.6：FAKE_MAXDATA=4096 FAKE_VERSION=0x01000000 模擬 AGNOS 18.4 的舊 adbd（一次只收 4096 bytes、會檢查 checksum）
MAXDATA = int(os.environ.get('FAKE_MAXDATA', str(256 * 1024)))
VERSION = int(os.environ.get('FAKE_VERSION', '0x01000001'), 0)
BANNER = b'device::ro.product.name=fake-c4;ro.product.model=comma mici;features=shell_v2,cmd\0'
VERBOSE = os.environ.get('FAKE_VERBOSE') == '1'

def rewrite(t):
    return (t.replace('/data/', ROOT + '/data/').replace('cat /VERSION', 'cat ' + ROOT + '/VERSION')
             .replace('/sys/firmware/devicetree/base/model', ROOT + '/model'))

ENV = dict(os.environ)
ENV.update({
    'PATH': ROOT + '/shim:' + os.environ['PATH'],
    'C4I_DATA': ROOT + '/data', 'C4I_VERSION_FILE': ROOT + '/VERSION', 'C4I_STOP_CMD': 'true',
    'SHIM_STATE': ROOT + '/shimstate',
    # v0.3 裝置檢查：boot 映像改讀本機檔、裝置型號與 boot 分割區用假的
    'C4I_TEST_URL_MAP': 'https://example.invalid/=' + ROOT + '/imgs/', 'C4I_MODEL_FILE': ROOT + '/model',
    'C4I_BOOTDEV_DIR': ROOT + '/dev/by-partlabel',
    # v0.4：記憶體上限（cgroup）、可用記憶體、GPT、/run 下的 drop-in 都用假的
    'C4I_PROC_CGROUP': ROOT + '/proc_cgroup', 'C4I_CGROUP_ROOT': ROOT + '/cg', 'C4I_MEMINFO': ROOT + '/meminfo',
    'C4I_GPT_DEVS': ROOT + '/gpt/sde',
    # v0.6：清除舊槽（cmdline、備用槽 system 分割區、boot_id）用假的
    'C4I_CMDLINE': ROOT + '/cmdline', 'C4I_SYSDEV_DIR': ROOT + '/dev/by-partlabel', 'C4I_BOOTID_FILE': ROOT + '/boot_id', 'C4I_RUNTIME_UNIT_DIR': ROOT + '/run/systemd/system', 'C4I_MEM_WAIT': '2',
    'GIT_CONFIG_COUNT': '1', 'GIT_CONFIG_KEY_0': 'protocol.file.allow', 'GIT_CONFIG_VALUE_0': 'always',
})
for k in ('https_proxy', 'HTTPS_PROXY', 'http_proxy', 'HTTP_PROXY'): ENV.pop(k, None)

def pack(c, a0, a1, data=b''):
    return struct.pack('<6I', c, a0, a1, len(data), sum(data) & 0xffffffff, c ^ 0xffffffff) + data

class Fail(Exception): pass
def check(cond, msg):
    if not cond: raise Fail(msg)

class Stream:
    def __init__(self, ours, host, kind):
        self.ours, self.host, self.kind = ours, host, kind
        self.outq = []; self.awaiting = False; self.close_when_drained = False
        self.buf = b''; self.send_path = None; self.send_data = None
        self.sock = None; self.ack = threading.Event(); self.opened = threading.Event(); self.dead = False

class Session:
    def __init__(self, s):
        self.s = s; self.buf = b''; self.lock = threading.RLock(); self.wlock = threading.Lock()
        self.streams = {}; self.next_id = 100; self.online = False; self.listeners = {}

    def send(self, c, a0, a1, data=b''):
        if VERBOSE or c not in (WRTE, OKAY): print('  fake>>', NAMES[c], a0, a1, len(data), flush=True)
        with self.wlock: self.s.sendall(pack(c, a0, a1, data))

    def recv(self):
        while True:
            if len(self.buf) >= 24:
                c, a0, a1, n, chk, magic = struct.unpack('<6I', self.buf[:24])
                check(magic == c ^ 0xffffffff, 'bad magic')
                if len(self.buf) >= 24 + n:
                    d = self.buf[24:24 + n]; self.buf = self.buf[24 + n:]
                    check(n <= MAXDATA, '%s 的 payload %d bytes 超過 maxdata %d（真的舊 adbd 會斷線）' % (NAMES.get(c, hex(c)), n, MAXDATA))
                    if VERSION < 0x01000001: check(sum(d) & 0xffffffff == chk, 'checksum 不符（舊 adbd 會丟掉）')
                    if VERBOSE or c not in (WRTE, OKAY): print('  fake<<', NAMES.get(c, hex(c)), a0, a1, n, flush=True)
                    return c, a0, a1, d
            d = self.s.recv(1 << 20)
            if not d: raise EOFError
            self.buf += d

    def new_id(self):
        with self.lock:
            i = self.next_id; self.next_id += 1; return i

    # ---- 送資料給主機（WRTE，一次一個，等 OKAY）
    def queue(self, st, data, chunk=None):
        with self.lock:
            i = 0
            while i < len(data):
                n = min(chunk or MAXDATA, len(data) - i)
                st.outq.append(data[i:i + n]); i += n
        self.pump(st)

    def pump(self, st):
        with self.lock:
            if st.awaiting or st.dead: return
            if st.outq:
                st.awaiting = True; self.send(WRTE, st.ours, st.host, st.outq.pop(0))
            elif st.close_when_drained:
                st.dead = True; self.streams.pop(st.ours, None); self.send(CLSE, st.ours, st.host)

    # ---- 服務
    def open(self, host, svc):
        check(self.online, 'OPEN before CNXN')
        ours = self.new_id()
        if svc.startswith('shell:'):
            st = Stream(ours, host, 'shell'); self.streams[ours] = st
            self.send(OKAY, ours, host)
            threading.Thread(target=self.run_shell, args=(st, svc[6:]), daemon=True).start()
        elif svc == 'sync:':
            st = Stream(ours, host, 'sync'); self.streams[ours] = st
            self.send(OKAY, ours, host)
        elif svc.startswith('reverse:'):
            st = Stream(ours, host, 'svc'); self.streams[ours] = st
            self.send(OKAY, ours, host)
            reply = self.reverse(svc[8:])
            self.queue(st, reply); st.close_when_drained = True; self.pump(st)
        else:
            self.send(CLSE, 0, host)

    def run_shell(self, st, cmdline):
        try:
            p = subprocess.run(['/bin/sh', '-c', rewrite(cmdline)], capture_output=True, timeout=120, env=ENV)
            out = p.stdout + p.stderr
        except subprocess.TimeoutExpired:
            out = b'(fake timeout)\n'
        self.queue(st, out, chunk=4000)
        with self.lock: st.close_when_drained = True
        self.pump(st)

    def reverse(self, req):
        if req.startswith('forward:'):
            spec = req[8:]
            if spec.startswith('norebind:'): spec = spec[9:]
            remote, local = spec.split(';')
            port = int(remote.split(':')[1])
            if port < 1024: m = b'cannot bind listener: Permission denied'; return b'FAIL' + b'%04x' % len(m) + m
            if port in self.listeners: self.listeners[port].close()
            ls = socket.socket(); ls.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            ls.bind(('127.0.0.1', port)); ls.listen(16); self.listeners[port] = ls
            threading.Thread(target=self.accept_loop, args=(ls, local), daemon=True).start()
            print('  fake: reverse 監聽 127.0.0.1:%d → 主機 %s' % (port, local), flush=True)
            return b'OKAY'
        if req == 'killforward-all':
            for ls in self.listeners.values():
                try: ls.shutdown(socket.SHUT_RDWR)
                except OSError: pass
                ls.close()
            self.listeners.clear(); print('  fake: reverse 全部關閉', flush=True)
            return b'OKAY'
        m = b'unknown'; return b'FAIL' + b'%04x' % len(m) + m

    def accept_loop(self, ls, local):
        while True:
            try: cs, _ = ls.accept()
            except OSError: return
            threading.Thread(target=self.forward_conn, args=(cs, local), daemon=True).start()

    def forward_conn(self, cs, local):
        ours = self.new_id()
        st = Stream(ours, 0, 'fwd'); st.sock = cs
        with self.lock: self.streams[ours] = st
        self.send(OPEN, ours, 0, local.encode() + b'\0')
        if not st.opened.wait(10) or st.dead:
            cs.close(); return
        try:
            while True:
                d = cs.recv(MAXDATA)
                if not d: break
                with self.lock:
                    if st.dead: break
                    st.ack.clear(); st.awaiting = True
                self.send(WRTE, ours, st.host, d)
                if not st.ack.wait(30): raise Fail('主機 30 秒沒有回 OKAY')
                if st.dead: break
        except OSError: pass
        with self.lock:
            if not st.dead:
                st.dead = True; self.streams.pop(ours, None); self.send(CLSE, ours, st.host)
        try: cs.close()
        except OSError: pass

    def sync_feed(self, st, data):
        st.buf += data
        while len(st.buf) >= 8:
            sid = st.buf[:4].decode('latin1'); n, = struct.unpack('<I', st.buf[4:8])
            if sid in ('STAT', 'RECV', 'SEND', 'DATA'):
                if len(st.buf) < 8 + n: return
                body = st.buf[8:8 + n]; st.buf = st.buf[8 + n:]
            else:
                body = b''; st.buf = st.buf[8:]
            if sid == 'STAT':
                try:
                    o = os.stat(rewrite(body.decode())); self.queue(st, b'STAT' + struct.pack('<III', o.st_mode, o.st_size, int(o.st_mtime)))
                except FileNotFoundError: self.queue(st, b'STAT' + struct.pack('<III', 0, 0, 0))
            elif sid == 'SEND':
                path, mode = body.decode().rsplit(',', 1)
                st.send_path = rewrite(path); st.send_mode = int(mode) & 0o777; st.send_data = bytearray()
            elif sid == 'DATA': st.send_data += body
            elif sid == 'DONE':
                try:
                    data = bytes(st.send_data)
                    # v0.6：長指令會先推成 /tmp/c4i-cmd-*.sh 再執行，內容也要和指令一樣換路徑
                    if st.send_path.startswith('/tmp/c4i-cmd-'): data = rewrite(data.decode()).encode()
                    with open(st.send_path, 'wb') as f: f.write(data)
                    os.chmod(st.send_path, st.send_mode)
                    self.queue(st, b'OKAY' + struct.pack('<I', 0))
                except OSError as e:
                    m = str(e).encode(); self.queue(st, b'FAIL' + struct.pack('<I', len(m)) + m)
            elif sid == 'RECV':
                try:
                    d = open(rewrite(body.decode()), 'rb').read(); out = b''
                    for i in range(0, len(d), 65536): out += b'DATA' + struct.pack('<I', len(d[i:i + 65536])) + d[i:i + 65536]
                    self.queue(st, out + b'DONE' + struct.pack('<I', 0))
                except OSError as e:
                    m = str(e).encode(); self.queue(st, b'FAIL' + struct.pack('<I', len(m)) + m)
            elif sid == 'QUIT':
                with self.lock: st.close_when_drained = True
                self.pump(st)
            else: raise Fail('unknown sync id ' + sid)

    def run(self):
        while True:
            c, a0, a1, d = self.recv()
            if c == CNXN:
                check(not self.online, '同一條連線收到第二個 CNXN（真的 comma adbd 會卡死）')
                check(d == b'host::\0', 'banner 應該是 host::')
                self.online = True; self.send(CNXN, VERSION, MAXDATA, BANNER)
            elif c == OPEN:
                check(a1 == 0 and d.endswith(b'\0'), 'OPEN 格式')
                self.open(a0, d.rstrip(b'\0').decode())
            elif c == OKAY:
                with self.lock: st = self.streams.get(a1)
                if st is None: continue
                if st.kind == 'fwd' and not st.opened.is_set():
                    st.host = a0; st.opened.set(); continue
                check(st.host == a0, 'OKAY ids')
                check(st.awaiting, '主機回了多餘的 OKAY（stream %d）' % a1)
                with self.lock: st.awaiting = False
                if st.kind == 'fwd': st.ack.set()
                else: self.pump(st)
            elif c == WRTE:
                check(len(d) <= MAXDATA, 'WRTE 超過 maxdata')
                with self.lock: st = self.streams.get(a1)
                if st is None: continue
                check(st.host == a0, 'WRTE ids')
                if st.kind == 'fwd':
                    try: st.sock.sendall(d)
                    except OSError: pass
                    self.send(OKAY, st.ours, st.host)
                else:
                    self.send(OKAY, st.ours, st.host)
                    if st.kind == 'sync': self.sync_feed(st, d)
            elif c == CLSE:
                with self.lock:
                    st = self.streams.pop(a1, None)
                    if st is None and a1 == 0:   # 主機拒絕我們的 OPEN
                        for s2 in list(self.streams.values()):
                            if s2.kind == 'fwd' and s2.host == 0 and s2.ours == a0: st = self.streams.pop(s2.ours)
                if st:
                    st.dead = True
                    if st.kind == 'fwd':
                        st.opened.set(); st.ack.set()
                        try: st.sock.shutdown(socket.SHUT_RDWR)
                        except OSError: pass
            else: raise Fail('unexpected %x' % c)

srv = socket.socket(); srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
srv.bind(('127.0.0.1', PORT)); srv.listen(4)
print('fake C4 adbd on', PORT, flush=True)
while True:
    s, _ = srv.accept()
    def serve(s=s):
        sess = Session(s)
        try: sess.run()
        except EOFError: print('  fake: 主機關閉連線', flush=True)
        except Fail as e: print('  fake: !!! 協定檢查失敗：', e, flush=True); os._exit(3)
        finally:
            for ls in sess.listeners.values(): ls.close()
            s.close()
    threading.Thread(target=serve, daemon=True).start()
