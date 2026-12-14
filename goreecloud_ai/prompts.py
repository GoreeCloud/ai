"""Explicit owner-local reusable prompts; not authenticated sharing."""
import json
import uuid
from .history import HistoryStore, HistoryError
from .gateway import MAX_PROMPT_BYTES

MAX_PROMPTS = 100
MAX_COPY_BYTES = 256 * 1024

class PromptLibrary:
    def __init__(self, accounts):
        self.history = HistoryStore(accounts)

    @staticmethod
    def _table(db):
        db.execute("CREATE TABLE IF NOT EXISTS saved_prompts (account TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(account,id))")
        db.execute("CREATE TABLE IF NOT EXISTS prompt_organization (account TEXT NOT NULL, id TEXT NOT NULL, collection TEXT NOT NULL, tags TEXT NOT NULL, favorite INTEGER NOT NULL CHECK(favorite IN (0,1)), PRIMARY KEY(account,id), FOREIGN KEY(account,id) REFERENCES saved_prompts(account,id) ON DELETE CASCADE)")


    @staticmethod
    def _validate(title, body):
        try:
            if (not isinstance(title,str) or not 1<=len(title)<=128 or not title.isprintable() or title!=title.strip()
                    or not isinstance(body,str) or not body.strip() or len(body.encode("utf-8"))>MAX_PROMPT_BYTES):
                raise HistoryError("Invalid prompt title or body")
            title.encode("utf-8")
        except UnicodeError:
            raise HistoryError("Invalid prompt encoding") from None

    @staticmethod
    def _revision(revision):
        if type(revision) is not int or not 0<=revision<2**63-1:
            raise HistoryError("Invalid prompt revision")

    def add(self, account, title, body):
        account=self.history._account(account)
        self._validate(title,body)
        identifier=uuid.uuid4().hex
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("SELECT COUNT(*) FROM saved_prompts WHERE account=?",(account,)).fetchone()[0]>=MAX_PROMPTS:
                raise HistoryError("Prompt library capacity reached")
            db.execute("INSERT INTO saved_prompts VALUES(?,?,?,?,0)",(account,identifier,title,body))
        return identifier

    def list(self, account):
        account=self.history._account(account)
        with self.history._db() as db:
            self._table(db)
            rows=db.execute("SELECT id,title,revision FROM saved_prompts WHERE account=? ORDER BY title,id",(account,)).fetchall()
        return [{"id":i,"title":t,"revision":r} for i,t,r in rows]

    def get(self, account, identifier):
        account,identifier=self.history._account(account),self.history._id(identifier)
        with self.history._db() as db:
            self._table(db)
            row=db.execute("SELECT title,body,revision FROM saved_prompts WHERE account=? AND id=?",(account,identifier)).fetchone()
        if row is None:
            raise HistoryError("Prompt unavailable for selected profile")
        title,body,revision=row
        self._validate(title,body)
        return {"id":identifier,"title":title,"body":body,"revision":revision}

    def edit(self, account, identifier, revision, title, body):
        account,identifier=self.history._account(account),self.history._id(identifier)
        self._revision(revision)
        self._validate(title,body)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("UPDATE saved_prompts SET title=?,body=?,revision=revision+1 WHERE account=? AND id=? AND revision=?",(title,body,account,identifier,revision)).rowcount!=1:
                raise HistoryError("Prompt unavailable or changed; no edit saved")

    def remove(self, account, identifier, revision):
        account,identifier=self.history._account(account),self.history._id(identifier)
        self._revision(revision)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("DELETE FROM saved_prompts WHERE account=? AND id=? AND revision=?",(account,identifier,revision)).rowcount!=1:
                raise HistoryError("Prompt unavailable or changed; no removal")

    def export(self, account, identifier, revision):
        self._revision(revision)
        row=self.get(account,identifier)
        if row["revision"]!=revision:
            raise HistoryError("Prompt changed; review current revision")
        # Deliberately omit source profile, IDs, credentials, model settings and memory.
        return json.dumps({"format":"goreecloud-ai-prompt-copy","version":1,"title":row["title"],"body":row["body"]},ensure_ascii=True,separators=(",",":"))

    def import_copy(self, account, raw):
        if type(raw) is not bytes or len(raw)>MAX_COPY_BYTES:
            raise HistoryError("Invalid prompt copy size")
        def unique(pairs):
            result={}
            for k,v in pairs:
                if k in result:
                    raise ValueError("duplicate field")
                result[k]=v
            return result
        try:
            data=json.loads(raw.decode("utf-8"),object_pairs_hook=unique)
            if (not isinstance(data,dict) or set(data)!={"format","version","title","body"} or
                    data["format"]!="goreecloud-ai-prompt-copy" or type(data["version"]) is not int or data["version"]!=1):
                raise ValueError("format")
        except (ValueError,TypeError,RecursionError):
            raise HistoryError("Invalid prompt copy") from None
        # Explicit import creates a fresh independent record, never executes text.
        return self.add(account,data["title"],data["body"])

    @staticmethod
    def _organization(collection,tags,favorite):
        def label(value,maximum):
            if (not isinstance(value,str) or not 1<=len(value)<=maximum
                    or not value.isprintable() or value!=value.strip()):
                raise HistoryError("Invalid prompt organization label")
            try:
                value.encode("utf-8")
            except UnicodeError:
                raise HistoryError("Invalid prompt organization encoding") from None
            return value
        if collection!="":
            label(collection,80)
        if not isinstance(collection,str) or not isinstance(tags,(list,tuple)) or len(tags)>12 or type(favorite) is not bool:
            raise HistoryError("Invalid prompt organization")
        values=[label(tag,40) for tag in tags]
        if len({tag.casefold() for tag in values})!=len(values):
            raise HistoryError("Duplicate prompt tags")
        return {"collection":collection,"tags":values,"favorite":favorite}

    def organize(self,account,identifier,revision,*,collection="",tags=(),favorite=False):
        account,identifier=self.history._account(account),self.history._id(identifier)
        self._revision(revision)
        metadata=self._organization(collection,tags,favorite)
        with self.history._db() as db:
            db.execute("BEGIN IMMEDIATE")
            self._table(db)
            if db.execute("UPDATE saved_prompts SET revision=revision+1 WHERE account=? AND id=? AND revision=?",(account,identifier,revision)).rowcount!=1:
                raise HistoryError("Prompt unavailable or changed; no organization saved")
            db.execute("INSERT INTO prompt_organization(account,id,collection,tags,favorite) VALUES(?,?,?,?,?) ON CONFLICT(account,id) DO UPDATE SET collection=excluded.collection,tags=excluded.tags,favorite=excluded.favorite",(account,identifier,metadata["collection"],json.dumps(metadata["tags"],ensure_ascii=True),int(metadata["favorite"])))

    def browse(self,account,*,query="",collection=None,tag=None,favorites_only=False):
        account=self.history._account(account)
        if not isinstance(query,str) or len(query)>256 or (query and (not query.isprintable() or not query.strip())) or type(favorites_only) is not bool:
            raise HistoryError("Invalid prompt search options")
        if collection is not None:
            self._organization(collection,(),False)
        if tag is not None:
            self._organization("",(tag,),False)
        with self.history._db() as db:
            self._table(db)
            rows=db.execute("SELECT p.id,p.title,p.body,p.revision,COALESCE(o.collection,''),COALESCE(o.tags,'[]'),COALESCE(o.favorite,0) FROM saved_prompts p LEFT JOIN prompt_organization o ON p.account=o.account AND p.id=o.id WHERE p.account=? ORDER BY p.title,p.id",(account,)).fetchall()
        results=[]
        for identifier,title,body,revision,group,raw_tags,favorite in rows:
            self._validate(title,body)
            if favorite not in (0,1):
                raise HistoryError("Invalid saved prompt organization")
            try:
                tags=json.loads(raw_tags)
            except (ValueError,TypeError,RecursionError):
                raise HistoryError("Invalid saved prompt organization") from None
            meta=self._organization(group,tags,bool(favorite))
            if favorites_only and not meta["favorite"]:
                continue
            if collection is not None and group.casefold()!=collection.casefold():
                continue
            if tag is not None and tag.casefold() not in {t.casefold() for t in tags}:
                continue
            if query and not any(query.casefold() in value.casefold() for value in (title,body,group,*tags)):
                continue
            results.append({"id":identifier,"title":title,"revision":revision,**meta})
        return results
