from pathlib import Path
import csv, json, statistics, sys
root=Path(sys.argv[1]); target=Path(sys.argv[2])
runs=json.loads((root/'completed.json').read_text())
summary={}
for run in runs:
 label=run['label']; run['metrics']={}
 for metric in ('frame','cpu-submit','platform-gap'):
  with (root/(label+'-'+metric+'.csv')).open() as f:
   data=[float(row['milliseconds']) for row in csv.DictReader(f)]
  ordered=sorted(data)
  run['metrics'][metric]=dict(count=len(data),mean_ms=statistics.mean(data),median_ms=statistics.median(data),p95_ms=ordered[int(.95*(len(data)-1))],p99_ms=ordered[int(.99*(len(data)-1))])
 run['fps']=1000/run['metrics']['frame']['mean_ms']
 log=(root/(label+'.out.log')).read_text(errors='replace')
 run['counters']=[line for line in log.splitlines() if line.startswith(('WORKLOAD','SHADOW_BATCH','GPU_SCENE','PREPARED_DRAWS','NATIVE_PASS'))]
 key=run['backend']+'-'+run['variant']; summary.setdefault(key,[]).append(run)
for key, group in list(summary.items()):
 mean=statistics.mean(row['metrics']['frame']['mean_ms'] for row in group)
 summary[key]=dict(frame_ms=mean,fps=1000/mean,individual_fps=[r['fps'] for r in group],cpu_submit_ms=statistics.mean(r['metrics']['cpu-submit']['mean_ms'] for r in group))
pixels=[]
for run in runs:
 if run['variant']!='current': continue
 ref=run['backend']+'-'+('reference' if run['backend']=='opengl' else 'baseline')+'-a'
 for suffix in ['.rgba']+['-check-'+str(i)+'.rgba' for i in range(1,30,4)]:
  a=(root/(run['label']+suffix)).read_bytes(); b=(root/(ref+suffix)).read_bytes()
  assert a==b,(run['label'],suffix)
 pixels.append(dict(label=run['label'],captures=9,exact_to=ref))
result=dict(source_directory=root.as_posix(),config=dict(scene='TestScene6.j3o',width=640,height=360,camera_amplitude=.125,warmup=8000,samples=10000,RGIBypass=True,gpuTiming=False,workers=2,parallelPasses=True,reusePassCommands=True,reusePassDispatch=True,submitOnWorker=True),summary=summary,runs=runs,pixels=pixels,limits=['Offscreen CPU/frame throughput; no GPU duration or window presentation acceptance.','Existing GL/VK image mismatches remain; only own-backend equality is established.'])
target.parent.mkdir(parents=True,exist_ok=True);target.write_text(json.dumps(result,indent=2)+'\n')
print(json.dumps(summary,indent=2))
