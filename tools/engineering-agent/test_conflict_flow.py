import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from conflict_git import inspect
from conflict_resolver import propose
from conflict_apply import apply

class ConflictFlow(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name)
        self.repo=self.root/"source"
        self.repo.mkdir()
        self.git(self.repo,"init","-q")
        self.git(self.repo,"config","user.name","Test")
        self.git(self.repo,"config","user.email","test@example.invalid")
        self.write("value = 0\n")
        self.git(self.repo,"add",".")
        self.git(self.repo,"commit","-qm","base")
        self.base=self.git(self.repo,"rev-parse","HEAD").strip()
        self.git(self.repo,"checkout","-qb","feature")
        self.write("value = 1\n")
        self.git(self.repo,"commit","-qam","feature")
        self.head=self.git(self.repo,"rev-parse","HEAD").strip()
        self.git(self.repo,"checkout","-qb","target",self.base)
        self.write("value = 2\n")
        self.git(self.repo,"commit","-qam","target")
        self.target=self.git(self.repo,"rev-parse","HEAD").strip()

    def git(self,repo,*args,check=True):
        return subprocess.run(["git","-C",str(repo),*args],check=check,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True).stdout

    def write(self,content):
        (self.repo/"example.py").write_text(content,encoding="utf-8")

    def propose(self,system,context):
        return json.dumps({"decision":"resolve","files":{"example.py":"value = 1 + 2\n"}})

    def prepare(self):
        found=inspect(self.repo,self.head,self.target)
        self.assertEqual(found["state"],"CONFLICTS_DETECTED")
        self.assertEqual(found["files"]["example.py"],{"base":"value = 0\n","head":"value = 1\n","target":"value = 2\n"})
        proposal=propose(self,self.base,self.head,self.target,found["files"])
        workspace=self.root/"candidate"
        self.git(self.root,"clone","-q",str(self.repo),str(workspace))
        self.git(workspace,"checkout","--detach",self.head)
        self.git(workspace,"-c","user.name=Test","-c","user.email=test@example.invalid","merge","--no-commit","--no-ff",self.target,check=False)
        return workspace,proposal

    def test_resolved_tree(self):
        workspace,proposal=self.prepare()
        result=apply(workspace,proposal,proposal["sha256"],enabled=True)
        self.assertEqual(result["state"],"CANDIDATE_TREE_ONLY")
        self.assertEqual(self.git(workspace,"show",result["tree"]+":example.py"),"value = 1 + 2\n")
        self.assertEqual(self.git(workspace,"ls-files","-u"),"")
        self.assertEqual(self.git(self.repo,"status","--porcelain"),"")
        self.assertEqual(self.git(self.repo,"rev-parse","HEAD").strip(),self.target)

    def test_stale_approval(self):
        workspace,proposal=self.prepare()
        with self.assertRaises(ValueError):
            apply(workspace,proposal,"0"*64,enabled=True)
        self.assertTrue(self.git(workspace,"ls-files","-u"))

    def test_clean_merge(self):
        self.assertEqual(inspect(self.repo,self.head,self.base)["state"],"NO_CONFLICTS")
