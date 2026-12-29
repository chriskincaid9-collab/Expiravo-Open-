"""Expiravo Open single-retailer server. Run behind a TLS reverse proxy."""
import argparse, datetime as dt, hashlib, hmac, json, os, re, secrets, sqlite3, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

DB = os.environ.get("EXPIRAVO_DB", "expiravo.sqlite3")
MAX_BODY=1_048_576
SESSION_SECONDS=12*3600
ITERATIONS=600_000
class ApiError(Exception):
    def __init__(self,status,message): self.status=status; super().__init__(message)
def connect():
    c=sqlite3.connect(DB,timeout=15)
    c.row_factory=sqlite3.Row
    c.execute("PRAGMA foreign_keys=ON")
    return c
def init():
    with connect() as c:
        c.executescript("""
        PRAGMA journal_mode=WAL;
        CREATE TABLE IF NOT EXISTS users(id TEXT PRIMARY KEY, username TEXT UNIQUE NOT NULL, name TEXT NOT NULL, role TEXT CHECK(role IN ('admin','staff')) NOT NULL, salt TEXT NOT NULL, hash TEXT NOT NULL, active INTEGER NOT NULL DEFAULT 1);
        CREATE TABLE IF NOT EXISTS sessions(hash TEXT PRIMARY KEY,user_id TEXT NOT NULL REFERENCES users(id),expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS batches(id TEXT PRIMARY KEY,data TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS products(barcode TEXT PRIMARY KEY,name TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS audit(id TEXT PRIMARY KEY,data TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS ops(id TEXT PRIMARY KEY,user_id TEXT NOT NULL,payload TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS login_attempts(username TEXT PRIMARY KEY, fail_count INTEGER NOT NULL, reset_at INTEGER NOT NULL);
        """)
def clean(value,maxlen,field,required=True):
    if not isinstance(value,str) or len(value)>maxlen or (required and not value.strip()):
        raise ApiError(400,"Invalid "+field)
    return value.strip()
def username_clean(value):
    v=clean(value,64,"username").lower()
    if not re.fullmatch(r"[a-z0-9_.-]{3,64}",v):raise ApiError(400,"Use 3–64 letters, digits, dots, underscores or hyphens for usernames.")
    return v
def derive(password,salt):
    return hashlib.pbkdf2_hmac("sha256",password.encode(),bytes.fromhex(salt),ITERATIONS).hex()
def staff_create(c,username,name,password,role="staff"):
    username=username_clean(username);name=clean(name,100,"name");password=clean_password(password)
    if len(password)<12:raise ApiError(400,"Use a password of at least 12 characters.")
    salt=secrets.token_hex(24);user_id=secrets.token_hex(16)
    try:c.execute("INSERT INTO users(id,username,name,role,salt,hash) VALUES(?,?,?,?,?,?)",(user_id,username,name,role,salt,derive(password,salt)))
    except sqlite3.IntegrityError:raise ApiError(409,"Username already exists.")
    return user_id
def clean_password(value):
    if not isinstance(value,str) or len(value)>256:raise ApiError(400,"Invalid password.")
    return value
def token_hash(token):return hashlib.sha256(token.encode()).hexdigest()
def login(c,payload):
    user=username_clean(payload.get("username"));password=clean_password(payload.get("password"))
    now=int(time.time())
    c.execute("BEGIN IMMEDIATE")
    row=c.execute("SELECT * FROM login_attempts WHERE username=?", (user,)).fetchone()
    count=row["fail_count"] if row and row["reset_at"]>now else 0
    if count>=8:
        c.commit();raise ApiError(429,"Too many attempts. Try again in 15 minutes.")
    record=c.execute("SELECT * FROM users WHERE username=? AND active=1",(user,)).fetchone()
    dummy="00"*24
    computed=derive(password,record["salt"] if record else dummy)
    if not record or not hmac.compare_digest(computed,record["hash"]):
        c.execute("INSERT OR REPLACE INTO login_attempts VALUES(?,?,?)",(user,count+1,now+900));c.commit()
        raise ApiError(401,"Invalid username or password.")
    c.execute("DELETE FROM login_attempts WHERE username=?",(user,))
    c.execute("DELETE FROM sessions WHERE expires<=?",(now,))
    token=secrets.token_urlsafe(32)
    c.execute("INSERT INTO sessions VALUES(?,?,?)",(token_hash(token),record["id"],now+SESSION_SECONDS))
    c.commit()
    return {"token":token,"name":record["name"],"role":record["role"],"userId":record["id"]}
def authenticated(c,header):
    if not header.startswith("Bearer ") or len(header)>200:raise ApiError(401,"Sign in to access the shared diary.")
    token=header[7:]
    record=c.execute("SELECT u.id,u.name,u.role FROM sessions s JOIN users u ON s.user_id=u.id WHERE s.hash=? AND s.expires>? AND u.active=1",(token_hash(token),int(time.time()))).fetchone()
    if record is None:raise ApiError(401,"Session expired. Sign in again.")
    return record
def canonical(value):return json.dumps(value,sort_keys=True,separators=(",",":"),ensure_ascii=False)
def valid_date(s):
    try:
        if not isinstance(s,str) or len(s)!=10 or dt.date.fromisoformat(s).isoformat()!=s:raise ValueError()
        return s
    except (ValueError,TypeError):raise ApiError(400,"Invalid date; use YYYY-MM-DD.")
def new_batch(b):
    if not isinstance(b,dict):raise ApiError(400,"Invalid batch.")
    out={k:clean(b.get(k),limit,k,required) for k,limit,required in [("id",64,True),("name",200,True),("barcode",64,False),("location",120,False),("dateType",30,True)]}
    out["expiry"]=valid_date(b.get("expiry"));out["checkDate"]=valid_date(b.get("checkDate"))
    if out["checkDate"]>out["expiry"]:raise ApiError(400,"Check date cannot follow expiry date.")
    if out["dateType"] not in ("Use by","Best before","Other check"):raise ApiError(400,"Invalid date type.")
    qty=b.get("quantity")
    if type(qty) is not int or not 1<=qty<=100000:raise ApiError(400,"Invalid quantity.")
    out.update(quantity=qty,status="Pending",revision=0)
    return out
def apply(c,user,op):
    if not isinstance(op,dict):raise ApiError(400,"Invalid operation.")
    oid=clean(op.get("id"),64,"operation ID");encoded=canonical(op)
    existing=c.execute("SELECT * FROM ops WHERE id=?",(oid,)).fetchone()
    if existing:
        if existing["user_id"]!=user["id"] or existing["payload"]!=encoded:raise ApiError(409,"Operation ID already used.")
        return
    kind=op.get("kind")
    if kind=="add":
        b=new_batch(op.get("batch"));action="Recorded";note=""
        try:c.execute("INSERT INTO batches VALUES(?,?)",(b["id"],canonical(b)))
        except sqlite3.IntegrityError:raise ApiError(409,"Batch ID already exists.")
        if b["barcode"]:c.execute("INSERT INTO products VALUES(?,?) ON CONFLICT(barcode) DO UPDATE SET name=excluded.name",(b["barcode"],b["name"]))
    elif kind=="action":
        bid=clean(op.get("batchId"),64,"batch ID")
        row=c.execute("SELECT data FROM batches WHERE id=?",(bid,)).fetchone()
        if not row:raise ApiError(409,"Batch no longer exists.")
        b=json.loads(row["data"])
        if type(op.get("revision")) is not int or b["revision"]!=op["revision"] or b["status"]!="Pending":raise ApiError(409,"Another staff member changed this batch. Pending changes retained; ask your manager to resolve the conflict.")
        action=op.get("action")
        if action not in ("Checked","Removed","Other action"):raise ApiError(400,"Invalid action.")
        note=clean(op.get("note",""),1000,"note",False)
        if action=="Checked" and b["checkDate"]<b["expiry"]:b["checkDate"]=b["expiry"]
        else:b["status"]=action
        b["revision"]+=1;c.execute("UPDATE batches SET data=? WHERE id=?",(canonical(b),bid))
    else:raise ApiError(400,"Unknown operation.")
    at=dt.datetime.now(dt.timezone.utc).isoformat().replace("+00:00","Z")
    audit={"id":oid,"batchId":b["id"],"name":b["name"],"action":action,"actor":user["name"],"at":at,"note":note}
    c.execute("INSERT INTO audit VALUES(?,?)",(oid,canonical(audit)))
    c.execute("INSERT INTO ops VALUES(?,?,?)",(oid,user["id"],encoded))
def sync(c,user,payload):
    ops=payload.get("operations")
    if not isinstance(ops,list) or len(ops)>500:raise ApiError(400,"Send at most 500 operations per sync.")
    c.execute("BEGIN IMMEDIATE")
    try:
        for op in ops:apply(c,user,op)
        result={"batches":[json.loads(r[0]) for r in c.execute("SELECT data FROM batches")],
                "products":[dict(r) for r in c.execute("SELECT barcode,name FROM products")],
                "audits":[json.loads(r[0]) for r in c.execute("SELECT data FROM audit")]}
        c.commit();return result
    except BaseException:
        c.rollback();raise
class Handler(BaseHTTPRequestHandler):
    def respond(self,status,payload):
        raw=canonical(payload).encode()
        self.send_response(status);self.send_header("Content-Type","application/json; charset=utf-8")
        self.send_header("Cache-Control","no-store");self.send_header("X-Content-Type-Options","nosniff")
        self.send_header("Content-Length",str(len(raw)));self.end_headers();self.wfile.write(raw)
    def do_GET(self):
        if self.path=="/health":self.respond(200,{"status":"ok"})
        else:self.respond(404,{"error":"Not found"})
    def do_POST(self):
        try:
            length=int(self.headers.get("Content-Length","0"))
            if not 0<length<=MAX_BODY:raise ApiError(413,"Invalid request size.")
            payload=json.loads(self.rfile.read(length))
            if not isinstance(payload,dict):raise ApiError(400,"Expected JSON object.")
            with connect() as c:
                if self.path=="/login":result=login(c,payload)
                else:
                    user=authenticated(c,self.headers.get("Authorization",""))
                    if self.path=="/sync":result=sync(c,user,payload)
                    elif self.path=="/staff":
                        if user["role"]!="admin":raise ApiError(403,"Manager access required.")
                        staff_create(c,payload.get("username"),payload.get("name"),payload.get("password"));result={"ok":True}
                    elif self.path=="/logout":
                        c.execute("DELETE FROM sessions WHERE hash=?",(token_hash(self.headers.get("Authorization","")[7:]),));result={"ok":True}
                    else:raise ApiError(404,"Not found.")
            self.respond(200,result)
        except ApiError as e:self.respond(e.status,{"error":str(e)})
        except (ValueError,UnicodeError):self.respond(400,{"error":"Malformed request."})
        except Exception as e:
            print("Server error:",type(e).__name__,flush=True);self.respond(500,{"error":"Server error. Try again."})
    def log_message(self,fmt,*args):
        # No headers, request body, credentials or tokens in logs.
        print("%s %s"%(self.command,self.path.split("?")[0]),flush=True)
def main():
    import getpass
    p=argparse.ArgumentParser();sub=p.add_subparsers(dest="command",required=True)
    serve=sub.add_parser("serve");serve.add_argument("--port",type=int,default=8765);serve.add_argument("--host",default="127.0.0.1")
    create=sub.add_parser("create-admin");create.add_argument("username");create.add_argument("name")
    disable=sub.add_parser("disable-staff");disable.add_argument("username")
    args=p.parse_args();init()
    if args.command=="serve":ThreadingHTTPServer((args.host,args.port),Handler).serve_forever()
    elif args.command=="create-admin":
        pw=getpass.getpass("Password (12+ characters): ");confirm=getpass.getpass("Repeat password: ")
        if pw!=confirm:raise SystemExit("Passwords do not match")
        with connect() as c:staff_create(c,args.username,args.name,pw,"admin")
        print("Administrator created.")
    else:
        with connect() as c:
            user=c.execute("SELECT id FROM users WHERE username=?",(username_clean(args.username),)).fetchone()
            if not user:raise SystemExit("User not found.")
            c.execute("UPDATE users SET active=0 WHERE id=?",(user["id"],));c.execute("DELETE FROM sessions WHERE user_id=?",(user["id"],))
        print("Account disabled and active sessions revoked.")
if __name__=="__main__":main()
