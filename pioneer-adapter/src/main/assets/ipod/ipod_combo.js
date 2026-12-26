// ipod_combo (DiPlay) — 203 channel hooks: FIFO PCM, dynamic metadata/artwork, control events.
var WORK = '/data/local/tmp/diplay-ipod';
function log(t){ try{ var f=new File(WORK+'/combo.log','a'); f.write(''+t+'\n'); f.flush(); f.close(); }catch(e){} }
function evt(t){ try{ var f=new File(WORK+'/events.log','a'); f.write(''+Date.now()+' '+t+'\n'); f.flush(); f.close(); }catch(e){} }
function mark(n){ try{ var f=new File(WORK+'/'+n,'w'); f.write('ready'); f.flush(); f.close(); }catch(e){} }
function mod(name){ try{ return Process.getModuleByName(name); }catch(e){ try{ var ms=Process.enumerateModules(); for(var i=0;i<ms.length;i++){ if(ms[i].name===name) return ms[i]; } }catch(e2){} return null; } }
function sym(name,moduleName){ var names=moduleName?[moduleName]:['libipod.so','libiosmgr.so','libmedia.so','libutils.so','libc.so','libmediamanager.so','libsysdIF.so']; for(var i=0;i<names.length;i++){ try{ var m=mod(names[i]); if(m){ var p=m.findExportByName(name); if(p) return p; } }catch(e){} } return null; }

try{
  mod('libmedia.so');
  mod('libiosmgr.so');
  mod('libipod.so');
  mod('libutils.so');

  var openFn=new NativeFunction(sym('open','libc.so'),'int',['pointer','int','int']);
  var readFn=new NativeFunction(sym('read','libc.so'),'int',['int','pointer','uint']);
  var closeFn=new NativeFunction(sym('close','libc.so'),'int',['int']);
  var usleepFn=new NativeFunction(sym('usleep','libc.so'),'int',['int']);
  var memsetFn=new NativeFunction(sym('memset','libc.so'),'pointer',['pointer','int','uint']);

  var FIFO=WORK+'/pcm.fifo';
  var NOWPLAYING=WORK+'/nowplaying.json';
  var COVER=WORK+'/cover.565';
  var fifoFd=-1;
  function fifo(){ if (fifoFd>=0) return fifoFd; try{ fifoFd=openFn(Memory.allocUtf8String(FIFO), 0x800 /*O_RDONLY|O_NONBLOCK*/, 0); }catch(e){} return fifoFd; }

  var g=function(n){ return sym(n, 'libipod.so'); };
  var inst=new NativeFunction(g('_ZN14media_lib_ipod7IpodLib11getInstanceEv'),'pointer',[])();
  var data=new NativeFunction(g('_ZN14media_lib_ipod7IpodLib11getIpodDataEi'),'pointer',['pointer','int'])(inst,1);
  var notifyFn=new NativeFunction(g('_ZN14media_lib_ipod11IpodLibBase6notifyENS_12IpodNotifyIDEii'),'void',['int','int','int']);
  var setTo=new NativeFunction(sym('_ZN7android7String85setToEPKc','libutils.so'),'void',['pointer','pointer']);
  var artObj=null;
  try { artObj=new NativeFunction(g('_ZN14media_lib_ipod8IpodData14getIpodArtworkEv'),'pointer',['pointer'])(data); } catch(e) { log('artObj ERR '+e); }

  var st={paused:false,n:0,reads:0,empty:0};
  var src={on:true};
  var amObj=null, ourStart=false, sysChan=1;

  function srcOff(why){ if(!src.on) return; src.on=false; log('SRC OFF ('+why+')'); evt('SRC_OFF '+why); }
  function resync(why){
    setTimeout(function(){ try{
      st.paused=st.paused;
      notifyFn(1,1,st.paused?2:1); notifyFn(8,1,0); notifyFn(0x20,1,2); notifyFn(0x1f,1,meta.durSec||0); notifyFn(9,1,positionSec());
      log('resync after '+why+' paused='+st.paused+' pos='+positionSec());
    }catch(e){ log('resync ERR '+e); } }, 1200);
  }
  function srcOn(why){
    var was=src.on; src.on=true;
    if(!was){ log('SRC ON ('+why+')'); evt('SRC_ON '+why); resync(why); }
  }

  // ---------------------------------------------------------------- metadata / artwork
  var textBuf=Memory.alloc(8192);
  var artBuf=Memory.alloc(600000);
  var meta={text:'', title:null, artist:null, album:null, durSec:-1, elapsedMs:0, baseAt:0, jElapsed:-1, playing:false, coverRev:-1, posSec:-1};
  function readText(pathBuf,max){
    try{ var fd=openFn(pathBuf,0,0); if(fd<0) return null; var n=readFn(fd,textBuf,max); closeFn(fd); if(n<=0) return null; return textBuf.readUtf8String(n); }catch(e){ return null; }
  }
  var nowplayingPath=Memory.allocUtf8String(NOWPLAYING);
  var coverPath=Memory.allocUtf8String(COVER);
  function setText(off,val){ try{ if(val===null||val===undefined) val=''; setTo(data.add(off),Memory.allocUtf8String(''+val)); }catch(e){ log('setText ERR '+off+' '+e); } }
  function readCover(rev,w,h){
    if(!artObj || artObj.isNull()) return;
    try{
      if(rev>0 && w>0 && h>0){
        var fd=openFn(coverPath,0,0); if(fd<0) return;
        var n=readFn(fd,artBuf,600000); closeFn(fd);
        if(n<=0) return;
        artObj.add(0xb0).writeU32(n); artObj.add(0xa2).writeU16(w); artObj.add(0xa4).writeU16(h); artObj.add(0xb8).writePointer(artBuf);
        log('artwork rev='+rev+' n='+n+' '+w+'x'+h);
        notifyFn(8,1,0);
      } else {
        artObj.add(0xb0).writeU32(0); artObj.add(0xa2).writeU16(0); artObj.add(0xa4).writeU16(0);
        notifyFn(8,1,0);
      }
    }catch(e){ log('artwork ERR '+e); }
  }
  function positionSec(){
    if(!meta.playing || st.paused) return Math.max(0, Math.floor(meta.elapsedMs/1000));
    return Math.max(0, Math.floor((meta.elapsedMs + (Date.now()-meta.baseAt))/1000));
  }
  function applyMeta(){
    var text=readText(nowplayingPath,8191);
    if(!text || text===meta.text) return;
    var j; try{ j=JSON.parse(text); }catch(e){ return; }
    if(!j || typeof j!=='object') return;
    meta.text=text;
    var title=''+(j.title||''), artist=''+(j.artist||''), album=''+(j.album||'');
    var dur=Math.max(0,Math.floor((+j.durationMs||0)/1000));
    var elapsed=Math.max(0,+j.elapsedMs||0);
    var playing=!!j.playing;
    var changed=false;
    if(title!==meta.title){ meta.title=title; setText(0x20,title); changed=true; }
    if(artist!==meta.artist){ meta.artist=artist; setText(0x24,artist); changed=true; }
    if(album!==meta.album){ meta.album=album; setText(0x1c,album); changed=true; }
    if(dur!==meta.durSec){ meta.durSec=dur; data.add(0x44).writeU32(dur); changed=true; }
    var playChanged=(playing!==meta.playing);
    if(playChanged){
      meta.playing=playing;
      if(st.paused===playing){ st.paused=!playing; data.add(0xc).writeU32(st.paused?2:1); notifyFn(1,1,st.paused?2:1); }
      else { data.add(0xc).writeU32(st.paused?2:1); }
      meta.baseAt=Date.now(); meta.elapsedMs=elapsed; meta.jElapsed=elapsed;
    } else if(elapsed!==meta.jElapsed){
      meta.elapsedMs=elapsed; meta.jElapsed=elapsed; meta.baseAt=Date.now();
    }
    data.add(0x2c).writeU32(2); data.add(0x30).writeU32(0);
    if(changed){
      notifyFn(0x20,1,2); notifyFn(0x1f,1,dur);
      log('meta title="'+title+'" artist="'+artist+'" dur='+dur+' playing='+playing);
    }
    var rev=Math.max(0,+j.coverRev||0), cw=Math.max(0,+j.coverW||0), ch=Math.max(0,+j.coverH||0);
    if(rev!==meta.coverRev){
      meta.coverRev=rev;
      readCover(rev,cw,ch);
    }
  }
  function updatePosition(){
    if(!data || data.isNull()) return;
    var sec=positionSec();
    if(sec!==meta.posSec){ meta.posSec=sec; data.add(0x40).writeU32(sec); notifyFn(9,1,sec); }
  }

  // ---------------------------------------------------------------- source / audio hooks
  var actFn=g('_ZN7android17IPODPlayerService6activeEiNS_10ScreenTypeE');
  if (actFn) Interceptor.attach(actFn,{onEnter:function(){ srcOn('active'); }});
  var deActFn=g('_ZN7android17IPODPlayerService8deActiveEiNS_10ScreenTypeE');
  if (deActFn) Interceptor.attach(deActFn,{onEnter:function(){ srcOff('deActive'); }});
  var stopChFn=sym('_ZN7android16iPodAudioManager15stopAudioChanelEii','libiosmgr.so');
  if (stopChFn) Interceptor.attach(stopChFn,{onEnter:function(){ srcOff('stopAudioChanel'); }});
  var startFn=sym('_ZN7android16iPodAudioManager5startEiibb','libiosmgr.so');
  if (startFn) Interceptor.attach(startFn,{onEnter:function(a){
    if(!ourStart){ sysChan=a[1].toInt32(); log('AM.start chan='+sysChan+' rate='+a[2].toInt32()); srcOn('am.start'); }
  }});

  // PCM injection + backpressure. The app writes complete 4800-byte chunks into the FIFO.
  var bufOfTid={};
  var rtRead=sym('_ZN7android19iPodAudioReadThread4readEv','libiosmgr.so');
  if (rtRead) Interceptor.attach(rtRead,{onEnter:function(a){ try{ bufOfTid[Process.getCurrentThreadId()]=a[0].add(0x28).readPointer(); }catch(e){} }});
  function occOf(b){ try{ return (b.add(0x1c).readS32()*20+b.add(0x10).readS32())-(b.add(0x20).readS32()*20+b.add(0x14).readS32()); }catch(e){ return -999; } }
  var HIGH=14;
  var cb=new NativeCallback(function(ar,buf,size,blocking){
    var b=bufOfTid[Process.getCurrentThreadId()];
    if (size===4800 && b){ var o=occOf(b),k=0; while(o>=HIGH && k<200){ usleepFn(2000); k++; o=occOf(b); } }
    if (st.paused || !src.on){ memsetFn(buf,0,size); return size; }
    var fd=fifo();
    if (fd<0){ memsetFn(buf,0,size); return size; }
    var total=0, tries=0;
    while (total<size && tries<50){
      var n=readFn(fd, buf.add(total), size-total);
      if (n>0){ total+=n; tries=0; }
      else { if (tries===0) usleepFn(2000); tries++; }
    }
    if (total<size){ memsetFn(buf.add(total),0,size-total); st.empty++; }
    st.reads++;
    if (st.reads<=2 || st.reads%1000===0) log('read#'+st.reads+' got='+total+' empty='+st.empty+' tid='+Process.getCurrentThreadId()+' occ='+(b?occOf(b):'NULL'));
    return size;
  },'int',['pointer','pointer','uint','int']);
  var mediaRead=sym('_ZN7android11AudioRecord4readEPvjb','libmedia.so');
  if (mediaRead) Interceptor.replace(mediaRead,cb);

  // No real ALSA input card: AudioRecord should initialize, but start/stop/destructor are inert.
  var setCard=sym('_ZN7android11AudioRecord14setALSACardNumEi','libmedia.so');
  if (setCard) Interceptor.attach(setCard,{onEnter:function(a){ this.ar=a[0]; },onLeave:function(){ try{ this.ar.add(0x44).writeS32(0); }catch(e){} }});
  var arStart=sym('_ZN7android11AudioRecord5startENS_11AudioSystem12sync_event_tE15audio_session_t','libmedia.so');
  var arStop=sym('_ZN7android11AudioRecord4stopEv','libmedia.so');
  var arDtor=sym('_ZN7android11AudioRecordD2Ev','libmedia.so');
  if (arStart) Interceptor.replace(arStart,new NativeCallback(function(){ return 0; },'int',['pointer']));
  if (arStop) Interceptor.replace(arStop,new NativeCallback(function(){ return 0; },'int',['pointer']));
  if (arDtor) Interceptor.replace(arDtor,new NativeCallback(function(p){ return p; },'pointer',['pointer']));

  // Steering-wheel / AV controls: send to DiPlay; the CarPlay engine performs the actual action.
  var tu=g('_ZN7android17IPODPlayerService10IPODPlayer11trackUpDownEii');
  if (tu) Interceptor.attach(tu,{onEnter:function(a){
    var dev=a[1].toInt32(), dir=a[2].toInt32();
    log('trackUpDown dev='+dev+' dir='+dir);
    evt('TRACK '+(dir===0?'PREV':'NEXT')+' dev='+dev);
  }});
  var pp=g('_ZN7android17IPODPlayerService10IPODPlayer9playPauseEi');
  if (pp) Interceptor.attach(pp,{onEnter:function(){
    st.paused=!st.paused; data.add(0xc).writeU32(st.paused?2:1); notifyFn(1,1,st.paused?2:1);
    evt('PAUSED '+(st.paused?1:0)); log('playPause paused='+st.paused);
  }});
  var pz=g('_ZN7android17IPODPlayerService10IPODPlayer5pauseEi');
  if (pz) Interceptor.attach(pz,{onEnter:function(){
    if(!st.paused){ st.paused=true; data.add(0xc).writeU32(2); notifyFn(1,1,2); evt('PAUSED 1'); log('pause'); }
  }});
  var pl=g('_ZN7android17IPODPlayerService10IPODPlayer4playEi');
  if (pl) Interceptor.attach(pl,{onEnter:function(){
    if(st.paused){ st.paused=false; data.add(0xc).writeU32(1); notifyFn(1,1,1); evt('PAUSED 0'); log('play'); }
  }});

  // Startup: if the native channel has no reader yet, start channel 1 at 44.1kHz.
  var selfFn=sym('_ZN7android16iPodAudioManager4selfEv','libiosmgr.so');
  amObj=new NativeFunction(selfFn,'pointer',[])().readPointer();
  function chanReady(t){ try{
    var th=amObj.add(4+t*4).readPointer(); if(th.isNull()) return false;
    var wr=th.add(0x34).readPointer(), rd=th.add(0x30).readPointer();
    if(wr.isNull()||rd.isNull()) return false;
    return !wr.add(0x28).readPointer().isNull() && !rd.add(0x24).readPointer().isNull();
  }catch(e){ return false; } }

  log('=== ipod_combo '+new Date()+' amObj='+amObj+' data='+data+' art='+artObj);
  applyMeta();
  setInterval(applyMeta,500);
  setInterval(updatePosition,1000);
  if (!chanReady(1)){ ourStart=true; new NativeFunction(startFn,'void',['pointer','int','int','int','int'])(amObj,1,44100,1,0); ourStart=false; log('start chan=1 issued'); }
  else log('chan=1 ready');
  if(rtRead && data && !data.isNull()) mark('combo.ready');
  else log('combo did not become ready');
}catch(e){ log('ERR '+e); }
