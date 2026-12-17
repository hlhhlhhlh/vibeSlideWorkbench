"""Cloud API test using synthetic sessions. No real SMTP or user data."""
import base64
import hashlib
import json
import os
import secrets
import socket
import subprocess
import time
import urllib.request as u
import urllib.error
from mysql_fixture import Fixture, settings, test_directory
from smoke_coursework import single_pixel_png, OPENER, JAVA, JAR

with test_directory("review-", JAR.parent) as folder:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1",0))
        port=sock.getsockname()[1]
    env=dict(os.environ, **settings(folder))
    env.update(SLIDEBRANCH_CLOUD_ADMIN_EMAIL="admin@example.org", SLIDEBRANCH_CLOUD_ALLOWED_EMAILS="user@example.org",
               SLIDEBRANCH_SMTP_USERNAME="admin@example.org", SLIDEBRANCH_SMTP_PASSWORD="test",
               SLIDEBRANCH_CLOUD_DATA=str(folder), SLIDEBRANCH_CLOUD_PORT=str(port))
    db=Fixture(folder)
    a,b=secrets.token_urlsafe(32),secrets.token_urlsafe(32)
    for name,t in [('admin',a),('user',b)]:
        digest=base64.urlsafe_b64encode(hashlib.sha256(t.encode()).digest()).decode().rstrip('=')
        user=db.execute("INSERT INTO principals(name,state,linked,registered_at) VALUES(?,'approved',FALSE,NOW())",(name+'@example.org',)).lastrowid
        db.execute("INSERT INTO cloud_sessions VALUES(?,?,UNIX_TIMESTAMP()+120)",(digest,user))
    db.execute("INSERT INTO principals(name,state,linked,registered_at) VALUES "+",".join(f"('item{i}@example.org','pending',FALSE,NOW())" for i in range(14)))
    uid="3"

    def req(path='admin',data=None,token=a,code=200):
        headers={'Authorization':'Bearer '+token}
        if isinstance(data,dict):data=json.dumps(data).encode();headers['Content-Type']='application/json'
        try:
            with OPENER.open(u.Request(f'http://127.0.0.1:{port}/api/'+path,data,headers),timeout=6) as r:
                assert r.status==code
                return json.load(r) if 'json' in r.headers['Content-Type'] else r.read()
        except urllib.error.HTTPError as e:
            assert e.code==code,(path,e.code,e.read())
    p=subprocess.Popen([str(JAVA),'-jar',str(JAR.with_name('slidebranch-cloud.jar'))],env=env)
    try:
        for _ in range(50):
            try:
                req("gallery",token="")
                break
            except u.URLError:
                time.sleep(.2)
        user=dict(tab='user',page='1')
        req(data=user,token=b,code=403)
        req(data=user,token='',code=401)
        assert req(data=user)['users']>0
        action=dict(user,id=uid,decision='approved')
        req(data=action)
        req(data=action,code=409)
        i=str(req('gallery/upload?name=test&tag=ok&tag=blue&tag=ok',single_pixel_png(),b,201)['id'])
        req('gallery/'+i+'/image',token='',code=404)
        req('gallery/'+i+'/thumbnail',token=b,code=404)
        assert req('gallery/'+i+'/thumbnail')
        req(data=dict(tab='image',page='1',decision='approved',id=i))
        assert req('gallery/'+i+'/image',token='')
        assert req('gallery?q=blue',token='')['items'][0]['tags']==['ok','blue']
        assert db.execute("SELECT COUNT(*) FROM library_items").fetchone()==(0,)
        assert db.execute("SELECT COUNT(*) FROM project_activity").fetchone()==(0,)
        assert str(req('gallery?q=ok',token='')['items'][0]['id'])==i
        req(data=dict(tab='user',page='1',decision='rejected',id='4'))
        logs=req(data=dict(tab='log',page='2'))
        assert logs['items'] and float(logs['rate'])==66.67
        assert req(data=dict(tab='log',search='image_approved',page='1'))['count']==1
        print("Admin permissions, approval, rejection, conflict, media visibility, audit search and pagination passed.")
    finally:
        p.terminate();p.wait()
