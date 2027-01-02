// 온라인이면 새 버전, 오프라인이면 저장해 둔 버전을 보여준다
var C='shift-app-v36', F=['./','manifest.webmanifest','icon-192.png','icon-512.png','round-r.woff2','round-b.woff2','round-e.woff2'];
self.addEventListener('install',function(e){e.waitUntil(caches.open(C).then(function(c){return c.addAll(F)}).then(function(){return self.skipWaiting()}))});
self.addEventListener('activate',function(e){e.waitUntil(caches.keys().then(function(k){return Promise.all(k.filter(function(x){return x.indexOf('shift-app-')===0&&x!==C}).map(function(x){return caches.delete(x)}))}).then(function(){return self.clients.claim()}))});
self.addEventListener('fetch',function(e){
  if(e.request.method!=='GET'||new URL(e.request.url).origin!==location.origin) return;
  /* 글꼴은 바뀌지 않으니 저장해 둔 것을 먼저 쓴다 */
  if(/\.woff2$/.test(e.request.url)){e.respondWith(caches.match(e.request).then(function(r){return r||fetch(e.request)}));return}
  e.respondWith(fetch(e.request).then(function(r){
    if(r.ok){var k=r.clone();e.waitUntil(caches.open(C).then(function(c){return c.put(e.request,k)}))}
    return r;
  }).catch(function(){return caches.match(e.request,{ignoreSearch:true}).then(function(r){return r||(e.request.mode==='navigate'?caches.match('./'):Response.error())})}));
});
