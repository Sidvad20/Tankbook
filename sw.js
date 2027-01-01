const V='tankbook-v45';
const SHELL=['index.html','gdrive.js','places.js','ocr/scan.js','manifest.webmanifest','icon-192.png'];
self.addEventListener('install',e=>{self.skipWaiting();e.waitUntil(caches.open(V).then(c=>Promise.all(SHELL.map(u=>fetch(new Request(u,{cache:'reload'})).then(r=>r.ok&&c.put(u,r)).catch(()=>{})))))});
self.addEventListener('activate',e=>e.waitUntil(caches.keys().then(ks=>Promise.all(ks.filter(k=>k!==V).map(k=>caches.delete(k)))).then(()=>clients.claim())));
self.addEventListener('fetch',e=>{
  const q=e.request,u=new URL(q.url);
  if(q.method!=='GET'||u.origin!==location.origin)return;
  const key=q.mode==='navigate'?'index.html':q;
  e.respondWith(caches.match(key,{ignoreSearch:true}).then(hit=>{
    const net=fetch(q).then(r=>{if(r.ok){const c=r.clone();caches.open(V).then(x=>x.put(q.mode==='navigate'?'index.html':q,c))}return r}).catch(()=>hit);
    return hit||net;
  }));
});
