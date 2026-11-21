"""Validate a fine-tuned checkpoint and atomically register it for the inference service."""
import argparse
import json
import os
import shutil
import sys
import tempfile
from pathlib import Path
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import CLASSES, load, sha256


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--evaluation',type=Path,required=True);p.add_argument('--weights',type=Path,required=True)
    p.add_argument('--model-dir',type=Path,required=True)
    args=p.parse_args();e=json.loads(args.evaluation.read_text())['evaluation'];w=e['weight']
    if e['metadata']['provenance']!='real':p.error('Only full real training/evaluation can register production weights')
    if sha256(args.weights)!=w['sha256']:p.error('checkpoint SHA256 mismatch')
    model=load(e['model_id'],args.weights)
    if list(model.names.values())!=list(CLASSES):p.error('COCO initialization cannot be registered as underwater model')
    root=args.model_dir.resolve();root.mkdir(parents=True,exist_ok=True)
    target=root/(w['id']+'.pt')
    if target.exists() and sha256(target)!=w['sha256']:p.error('refuse to overwrite another artifact version')
    if not target.exists():
        with tempfile.NamedTemporaryFile(dir=root,delete=False) as tmp:
            tmp_path=Path(tmp.name)
        shutil.copyfile(args.weights,tmp_path);os.replace(tmp_path,target)
    registry=root/'registry.json';doc=json.loads(registry.read_text()) if registry.exists() else {'schema_version':1,'models':[]}
    entry={'model_id':e['model_id'],'weight_version':w['version'],'artifact':target.name,'sha256':w['sha256'],'classes':list(CLASSES),'provenance':'ruod-finetuned'}
    # Single CLI operator. Stop concurrent registration/import jobs during replacement.
    doc['models']=[item for item in doc['models'] if item['model_id']!=e['model_id']]+[entry]
    with tempfile.NamedTemporaryFile(mode='w',encoding='utf-8',dir=root,delete=False) as tmp:
        json.dump(doc,tmp,ensure_ascii=False,indent=2);tmp.write('\n');tmp_path=Path(tmp.name)
    os.replace(tmp_path,registry);print(registry)


if __name__=='__main__':main()
