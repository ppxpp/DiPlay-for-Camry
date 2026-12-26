function log(t){ try{ var f=new File('/data/local/tmp/rebuild.log','a'); f.write(''+t+'\n'); f.flush(); f.close(); }catch(e){} }
function sleep(ms){ var t=Date.now(); while(Date.now()-t<ms){} }
function mark(n){ try{ var f=new File('/data/local/tmp/diplay-ipod/'+n,'w'); f.write('ready'); f.flush(); f.close(); }catch(e){} }
function mod(name){ try{ return Process.getModuleByName(name); }catch(e){ try{ var ms=Process.enumerateModules(); for(var i=0;i<ms.length;i++){ if(ms[i].name===name) return ms[i]; } }catch(e2){} return null; } }
function sym(name,moduleName){ var names=moduleName?[moduleName]:['libipod.so','libiosmgr.so','libmedia.so','libutils.so','libc.so','libmediamanager.so','libsysdIF.so']; for(var i=0;i<names.length;i++){ try{ var m=mod(names[i]); if(m){ var p=m.findExportByName(name); if(p) return p; } }catch(e){} } return null; }
try{
  mod('libipod.so');
  mod('libsysdIF.so');
  var g=function(n){ return sym(n, 'libipod.so'); };
  log('=== rebuild '+new Date());
  var getMgr=g('_ZN14media_lib_ipod17IpodDeviceManager11getInstanceEv');
  var onAuth=g('_ZN14media_lib_ipod17IpodDeviceManager17onNotifyAuthStateEhh');
  var addDev=g('_ZN14media_lib_ipod17IpodDeviceManager3addEi');
  var getData=g('_ZN14media_lib_ipod7IpodLib11getIpodDataEi');
  var getInst=g('_ZN14media_lib_ipod7IpodLib11getInstanceEv');
  var setdb=g('_ZN14media_lib_ipod8IpodData14setIpodDBReadyEb');
  var sof=g('_ZN14media_lib_ipod7IpodLib11sourceOnOffERKibNS_20LIB_IPOD_SCREEN_TypeE');
  var mgr=new NativeFunction(getMgr,'pointer',[])();
  var inst=new NativeFunction(getInst,'pointer',[])();
  log('mgr='+mgr+' inst='+inst+' auth1='+mgr.add(0x3c).readS32());
  new NativeFunction(onAuth,'void',['pointer','int','int'])(mgr,1,1);
  new NativeFunction(addDev,'pointer',['pointer','int'])(mgr,1);
  new NativeFunction(onAuth,'void',['pointer','int','int'])(mgr,1,2);
  var data=new NativeFunction(getData,'pointer',['pointer','int'])(inst,1);
  log('data='+data+' auth1='+mgr.add(0x3c).readS32());
  if(!data.isNull()){
    new NativeFunction(setdb,'void',['pointer','int'])(data,1);
    data.add(0xc).writeU32(1);
    data.add(0x160).writeU32(1);
    log('flags 0x147='+data.add(0x147).readU8()+' 0x160='+data.add(0x160).readU32()+' 0xc='+data.add(0xc).readU32());
  }
  var scr=Memory.alloc(4); scr.writeS32(1);
  var r=new NativeFunction(sof,'int',['pointer','pointer','int','int'])(inst, scr, 1, 0);
  log('sourceOnOff(1,true,0)='+r+' data160='+(data.isNull()?-1:data.add(0x160).readU32()));
  var f49=sym('_ZN12MediaLibrary10SysdSender22sendSourceStatusByByteE32NP_UCOM_SOC_SRC_STATUS_CHANGE_IDhb', 'libsysdIF.so');
  var f50=sym('_ZN12MediaLibrary10SysdSender17sendDirectCommandEhh', 'libsysdIF.so');
  new NativeFunction(f49,'void',['pointer','int','int','int'])(NULL,1,2,0);
  log('sent TP49 1 2');
  sleep(1200);
  new NativeFunction(f50,'void',['pointer','int','int'])(NULL,0,0x1F);
  log('sent TP50 00 1F');
  mark('rebuild.ready');
}catch(e){ log('ERR '+e); }
