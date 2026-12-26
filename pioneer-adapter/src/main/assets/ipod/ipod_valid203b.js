function log(t){ try{ var f=new File('/data/local/tmp/valid203b.log','a'); f.write(''+t+'\n'); f.flush(); f.close(); }catch(e){} }
function sleep(ms){ var t=Date.now(); while(Date.now()-t<ms){} }
function mark(n){ try{ var f=new File('/data/local/tmp/diplay-ipod/'+n,'w'); f.write('ready'); f.flush(); f.close(); }catch(e){} }
function mod(name){ try{ return Process.getModuleByName(name); }catch(e){ try{ var ms=Process.enumerateModules(); for(var i=0;i<ms.length;i++){ if(ms[i].name===name) return ms[i]; } }catch(e2){} return null; } }
function sym(name,moduleName){ var names=moduleName?[moduleName]:['libipod.so','libiosmgr.so','libmedia.so','libutils.so','libc.so','libmediamanager.so','libsysdIF.so']; for(var i=0;i<names.length;i++){ try{ var m=mod(names[i]); if(m){ var p=m.findExportByName(name); if(p) return p; } }catch(e){} } return null; }
try{
  mod('libipod.so');
  mod('libmediamanager.so');
  var g=function(n){ return sym(n, 'libipod.so'); };
  log('=== valid203b '+new Date());
  var sms=sym('_ZN7android6Source14setMediaStatusEii', 'libmediamanager.so');
  if(sms) Interceptor.attach(sms, { onEnter: function(a){ log('setMediaStatus id='+a[1].toInt32()+' st='+a[2].toInt32()); }, onLeave: function(r){ log('setMediaStatus ret='+r.toInt32()); } });
  var nse=g('_ZN14media_lib_ipod17IpodDeviceManager18notifySourceEnableEib');
  var mgr=new NativeFunction(g('_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv'),'pointer',[])();
  log('mgr='+mgr+' nse='+nse);
  var f=new NativeFunction(nse,'void',['pointer','int','int']);
  f(mgr,1,1); log('notifySourceEnable(1,1) #1');
  sleep(800);
  f(mgr,1,1); log('notifySourceEnable(1,1) #2');
  mark('valid.ready');
}catch(e){ log('ERR '+e); }
