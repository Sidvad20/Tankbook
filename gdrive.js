/* Tankbook: Google sign-in and a second backup in the user's own Google Drive (hidden app folder). Web app only. */
(function(){
  var CID='283744290913-npehet1rs64kjr8o82q0ektgvb58tk0s.apps.googleusercontent.com';
  var SCOPE='https://www.googleapis.com/auth/drive.appdata https://www.googleapis.com/auth/userinfo.email';
  var KEY='tankbook.g',FILE='tankbook-backup.json',DAY=864e5;
  var st=read(),tok=null,tokExp=0,busy='',msg='',msgBad=false;
  function read(){try{return JSON.parse(localStorage.getItem(KEY)||'null')||{}}catch(e){return {}}}
  function save(){try{localStorage.setItem(KEY,JSON.stringify(st))}catch(e){}}
  function esc(s){return String(s==null?'':s).replace(/[&<>"']/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]})}
  function ago(t){var m=Math.round((Date.now()-t)/60000);return m<1?'just now':m<60?m+' min ago':m<1440?Math.round(m/60)+' h ago':Math.round(m/1440)+' days ago'}
  function gis(){return new Promise(function(res,rej){
    if(window.google&&google.accounts&&google.accounts.oauth2)return res();
    var s=document.createElement('script');s.src='https://accounts.google.com/gsi/client';s.async=true;
    s.onload=function(){res()};s.onerror=function(){rej(new Error('Could not load Google sign-in. Check your connection.'))};document.head.appendChild(s);
  })}
  function token(){
    return gis().then(function(){return new Promise(function(res,rej){
      if(tok&&Date.now()<tokExp-60000)return res(tok);
      var c=google.accounts.oauth2.initTokenClient({client_id:CID,scope:SCOPE,
        callback:function(r){if(r.error)return rej(new Error(r.error_description||r.error));tok=r.access_token;tokExp=Date.now()+(r.expires_in||3600)*1000;res(tok)},
        error_callback:function(e){var t=e&&e.type;rej(new Error(t==='popup_closed'?'Sign-in was cancelled.':t==='popup_failed_to_open'?'The sign-in window was blocked. Tap the button again.':'Google sign-in failed.'))}});
      var o={};if(st.email)o.login_hint=st.email;else o.prompt='select_account';
      c.requestAccessToken(o);
    })});
  }
  function api(url,o){
    o=o||{};o.headers=Object.assign({Authorization:'Bearer '+tok},o.headers||{});
    return fetch(url,o).then(function(r){
      if(r.status===401){tok=null;throw new Error('Google sign-in expired. Tap again.')}
      if(r.status===403){throw new Error('Google refused. Check that the Drive API is enabled and your account is a test user.')}
      if(!r.ok)throw new Error('Google Drive error '+r.status);return r;
    });
  }
  function findFile(){
    var q=encodeURIComponent("name='"+FILE+"'");
    return api('https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q='+q+'&fields=files(id,modifiedTime)&pageSize=5').then(function(r){return r.json()}).then(function(j){return (j.files||[])[0]||null});
  }
  function snapshot(){
    var S=JSON.parse(localStorage.getItem('tankbook.v1')||'null');
    if(!S||!S.meta)throw new Error('Nothing to back up yet.');
    return JSON.stringify({app:'tankbook',savedAt:Date.now(),active:S.meta.active,vehicles:S.meta.vehicles,fills:S.fills,expenses:S.expenses,odos:S.odos,trips:S.trips});
  }
  function upload(id,text){
    if(id)return api('https://www.googleapis.com/upload/drive/v3/files/'+id+'?uploadType=media',{method:'PATCH',headers:{'Content-Type':'application/json'},body:text}).then(function(r){return r.json()});
    var b='tankbookboundary',meta=JSON.stringify({name:FILE,parents:['appDataFolder']});
    var body='--'+b+'\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n'+meta+'\r\n--'+b+'\r\nContent-Type: application/json\r\n\r\n'+text+'\r\n--'+b+'--';
    return api('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id',{method:'POST',headers:{'Content-Type':'multipart/related; boundary='+b},body:body}).then(function(r){return r.json()});
  }
  function download(id){return api('https://www.googleapis.com/drive/v3/files/'+id+'?alt=media').then(function(r){return r.text()})}
  function who(){return api('https://www.googleapis.com/oauth2/v3/userinfo').then(function(r){return r.json()}).then(function(j){if(!j.email)throw new Error('Could not read your Google account.');return j.email})}
  function inner(){
    var h='<div class="sec-title">Google Drive</div><div class="card">';
    if(!st.email){
      h+='<p class="hint" style="margin:0 0 12px">Sign in with Google to keep a second backup in your own Drive. Tankbook can only see its own hidden app folder, never your other files.</p><button class="btn pri" data-gd="connect" type="button" style="width:100%"'+(busy?' disabled':'')+'>'+(busy==='connect'?'Signing in…':'Sign in with Google')+'</button>';
    }else{
      var fresh=st.last&&Date.now()-st.last<7*DAY;
      h+='<div class="health '+(fresh?'ok':'warn')+'"><span class="hd"></span><div class="ht"><b>'+esc(st.email)+'</b><small>'+(st.last?'Drive backup '+ago(st.last)+(fresh?' ✓':' · due'):'No Drive backup yet')+'</small></div></div>'+
        '<div class="btns-row" style="margin-top:12px"><button class="btn pri" data-gd="backup" type="button"'+(busy?' disabled':'')+'>'+(busy==='backup'?'Backing up…':'Back up now')+'</button><button class="btn" data-gd="restore" type="button"'+(busy?' disabled':'')+'>'+(busy==='restore'?'Opening…':'Restore')+'</button></div>'+
        '<button class="btn ghost" data-gd="off" type="button" style="margin-top:8px;width:100%">Sign out of Google</button>';
    }
    if(msg)h+='<p class="hint" role="status" style="margin:10px 0 0'+(msgBad?';color:var(--bad)':'')+'">'+esc(msg)+'</p>';
    return h+'</div>';
  }
  function paint(){var w=document.getElementById('gdwrap');if(w)w.innerHTML=inner()}
  function run(kind,fn){
    if(busy)return;busy=kind;msg='';msgBad=false;paint();
    Promise.resolve().then(fn).then(function(m){if(m)msg=m},function(e){msg=(e&&e.message)||'Something went wrong.';msgBad=true}).then(function(){busy='';paint()});
  }
  var api_={
    card:function(){return '<div id="gdwrap">'+inner()+'</div>'},
    _state:function(){return st}
  };
  window.TB_GD=api_;
  document.addEventListener('click',function(e){
    var b=e.target.closest&&e.target.closest('[data-gd]');if(!b)return;
    var a=b.dataset.gd;
    if(a==='connect')run('connect',function(){return token().then(function(){return who()}).then(function(em){st.email=em;save();return 'Signed in as '+em+'. Tap Back up now.'})});
    else if(a==='backup')run('backup',function(){
      return token().then(function(){return who()}).then(function(em){if(st.email&&em!==st.email)throw new Error('That is a different Google account ('+em+'). Sign out first to switch.');st.email=em})
        .then(findFile).then(function(f){var text=snapshot();return upload(f&&f.id,text).then(function(r){return download((f&&f.id)||r.id).then(function(back){
          if(back!==text)throw new Error('Drive did not return the same data. Try again.');
          st.last=Date.now();save();return 'Backed up to your Drive ✓'})})});
    });
    else if(a==='restore')run('restore',function(){
      return token().then(findFile).then(function(f){
        if(!f)throw new Error('No Drive backup found for this account yet.');
        return download(f.id).then(function(text){
          var imp=document.querySelector('[data-act="import"]');if(!imp)throw new Error('Open More and try again.');
          imp.click();
          return new Promise(function(res){setTimeout(function(){
            var ta=document.getElementById('imp-text'),pv=document.querySelector('[data-act="imp-preview"]');
            if(!ta||!pv){res('Could not open the import screen.');return}
            ta.value=text;ta.dispatchEvent(new Event('input',{bubbles:true}));pv.click();
            res('Review the backup in the window that opened, then tap Restore. You can undo it afterwards.');
          },350)});
        });
      });
    });
    else if(a==='off'){
      try{if(tok&&window.google&&google.accounts&&google.accounts.oauth2)google.accounts.oauth2.revoke(tok,function(){})}catch(x){}
      tok=null;tokExp=0;st={};save();msg='Signed out. Your Drive backup file stays in your Drive.';msgBad=false;paint();
    }
  });
})();
