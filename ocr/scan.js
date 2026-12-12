// Reads text from a photo on the device (no upload): window.TB_SCAN(file) -> text
(function(){
const base=new URL('.',document.currentScript.src).href;
let worker=null;
const load=()=>new Promise((ok,no)=>{if(window.Tesseract)return ok();const s=document.createElement('script');s.src=base+'tesseract.min.js';s.onload=ok;s.onerror=no;document.head.append(s)});
window.TB_SCAN=async function(file){
  await load();
  if(!worker)worker=await Tesseract.createWorker('eng',1,{workerPath:base+'worker.min.js',corePath:base.replace(/\/$/,''),langPath:base.replace(/\/$/,''),gzip:false});
  const img=await createImageBitmap(file),k=Math.min(1,1600/img.width),c=document.createElement('canvas');
  c.width=Math.round(img.width*k);c.height=Math.round(img.height*k);
  const g=c.getContext('2d');g.filter='grayscale(1) contrast(1.25)';g.imageSmoothingQuality='high';g.drawImage(img,0,0,c.width,c.height);
  const{data}=await worker.recognize(c);
  return data.text||'';
};
})();
