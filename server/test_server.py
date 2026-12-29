import json, tempfile, unittest
from pathlib import Path
import server
class SharedTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();server.DB=str(Path(self.tmp.name)/"test.sqlite");server.init()
        with server.connect() as c:
            self.a=server.staff_create(c,"manager","Manager","example-test-password","admin")
            self.b=server.staff_create(c,"staff","Staff","example-test-password")
    def tearDown(self):self.tmp.cleanup()
    def get_user(self,c,username="staff"):
        token=server.login(c,{"username":username,"password":"example-test-password"})["token"]
        return server.authenticated(c,"Bearer "+token)
    def add(self):return {"id":"op1","kind":"add","batch":{"id":"batch1","name":"Milk","barcode":"12345678","location":"Chiller","dateType":"Use by","expiry":"2027-01-07","checkDate":"2027-01-05","quantity":2}}
    def test_sync_idempotent_and_actor(self):
        with server.connect() as c:
            user=self.get_user(c)
            r=server.sync(c,user,{"operations":[self.add(),self.add()]})
            self.assertEqual(len(r["batches"]),1);self.assertEqual(len(r["audits"]),1);self.assertEqual(r["audits"][0]["actor"],"Staff")
            action={"id":"op2","kind":"action","batchId":"batch1","revision":0,"action":"Checked","note":""}
            r=server.sync(c,user,{"operations":[action]})
            self.assertEqual(r["batches"][0]["status"],"Pending");self.assertEqual(r["batches"][0]["checkDate"],"2027-01-07")
            with self.assertRaises(server.ApiError) as e:server.sync(c,user,{"operations":[dict(action,id="op3")]})
            self.assertEqual(e.exception.status,409)
    def test_transaction_rollback(self):
        with server.connect() as c:
            user=self.get_user(c)
            with self.assertRaises(server.ApiError):server.sync(c,user,{"operations":[self.add(),{"id":"bad","kind":"unknown"}]})
            self.assertEqual(server.sync(c,user,{"operations":[]})["batches"],[])
    def test_auth(self):
        with server.connect() as c:
            with self.assertRaises(server.ApiError):server.authenticated(c,"Bearer nope")
            with self.assertRaises(server.ApiError):server.login(c,{"username":"staff","password":"wrong"})
            self.assertEqual(self.get_user(c)["role"],"staff")
    def test_validation(self):
        with self.assertRaises(server.ApiError):server.new_batch(dict(self.add()["batch"],quantity=True))
        with self.assertRaises(server.ApiError):server.new_batch(dict(self.add()["batch"],checkDate="2028-01-01"))
if __name__=="__main__":unittest.main()
