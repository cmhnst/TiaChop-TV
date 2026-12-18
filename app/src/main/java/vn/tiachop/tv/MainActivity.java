package vn.tiachop.tv;

import android.app.*;
import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import android.os.*;
import android.content.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import android.text.InputType;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    WebView screen;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile JSONObject state = new JSONObject();
    volatile ServerSocket server;
    volatile boolean running = true;
    final ExecutorService workers = Executors.newFixedThreadPool(4);
    final ScheduledExecutorService cloud = Executors.newSingleThreadScheduledExecutor();
    final ScheduledExecutorService ota = Executors.newSingleThreadScheduledExecutor();
    volatile int uiVersion=1, latestApk=4;
    volatile String updateStatus="Đang kiểm tra cập nhật", apkUrl=UiUpdater.SITE;
    UiUpdater.Bundle pendingUi=null, goodUi=null;
    boolean loadingUi=false, notifiedApk=false;
    android.content.SharedPreferences prefs;
    String pin;
    static final String DEFAULT_DB="https://ai-tool-df544-default-rtdb.asia-southeast1.firebasedatabase.app";
    static final String DEFAULT_KEY="AIzaSyCnvOsd-5KLCyQAa-kpw1-wRlMdwHIo7xA";
    volatile long lastHeartbeat=0;
    String qrCacheId="", qrCache="";
    String tvId(){String saved=prefs.getString("autoUid","");return saved.isEmpty()?"Đang tạo mã TV":"TVA_"+saved;}
    Bitmap qrBitmap(String device) throws Exception {
        String url="https://cmhnst.github.io/TiaChop-TV/?tv="+device;
        BitMatrix bits=new MultiFormatWriter().encode(url,BarcodeFormat.QR_CODE,320,320);
        Bitmap bmp=Bitmap.createBitmap(320,320,Bitmap.Config.ARGB_8888);
        int[] pixels=new int[320*320];
        for(int y=0;y<320;y++)for(int x=0;x<320;x++)pixels[y*320+x]=bits.get(x,y)?0xff000000:0xffffffff;
        bmp.setPixels(pixels,0,320,0,0,320,320);
        return bmp;
    }
    String qrData(){
        String device=tvId();
        if(!device.startsWith("TVA_"))return "";
        if(device.equals(qrCacheId))return qrCache;
        try{Bitmap b=qrBitmap(device);ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.PNG,100,out);b.recycle();qrCache="data:image/png;base64,"+android.util.Base64.encodeToString(out.toByteArray(),android.util.Base64.NO_WRAP);qrCacheId=device;return qrCache;}catch(Exception e){return "";}
    }
    void setCloudStatus(String value){if(!value.equals(cloudStatus)){cloudStatus=value;render();}}
    
    volatile String idToken="", refreshToken="", uid="";
    volatile long expiry=0;
    volatile int cloudGeneration=0;
    volatile String cloudStatus="Đang tự kết nối";
    volatile String lastCloud="";
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs=getSharedPreferences("display",MODE_PRIVATE);
        pin=prefs.getString("pin","");
        if(!prefs.contains("device")){
            byte[] random=new byte[3];new SecureRandom().nextBytes(random);
            String id=String.format(Locale.ROOT,"TV_%02X%02X%02X",random[0]&255,random[1]&255,random[2]&255);
            prefs.edit().putString("device",id).apply();
        }
        if(pin.isEmpty()){byte[] bytes=new byte[16];new SecureRandom().nextBytes(bytes);pin=android.util.Base64.encodeToString(bytes,android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);prefs.edit().putString("pin",pin).apply();}
        try {state=new JSONObject(prefs.getString("state","{}"));}catch(Exception ignored){}
        screen=new WebView(this);
        screen.getSettings().setJavaScriptEnabled(true);
        screen.getSettings().setBlockNetworkLoads(true);
        screen.getSettings().setAllowFileAccess(false);
        screen.getSettings().setAllowContentAccess(false);
        screen.getSettings().setAllowFileAccessFromFileURLs(false);
        screen.getSettings().setAllowUniversalAccessFromFileURLs(false);
        screen.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r){return true;}
            @Override public void onPageFinished(WebView v,String url){
                UiUpdater.Bundle candidate=pendingUi;
                v.evaluateJavascript("typeof window.showState === 'function'", result->{
                    if(candidate!=pendingUi)return;
                    if(!"true".equals(result)&&candidate!=null){
                        pendingUi=null; loadingUi=false;updateStatus="Giao diện lỗi • dùng bản dự phòng";
                        if(goodUi!=null){pendingUi=goodUi;goodUi=null;loadingUi=true;v.loadDataWithBaseURL(null,pendingUi.html,"text/html","UTF-8",null);}
                        else {prefs.edit().remove("otaManifest").remove("otaHtml").apply();uiVersion=1;v.loadUrl("file:///android_asset/display.html");}
                        return;
                    }
                    if(candidate!=null){goodUi=candidate;uiVersion=candidate.version;updateStatus="Giao diện v"+uiVersion+" đã cập nhật";ota.execute(()->UiUpdater.persist(prefs,candidate));}
                    pendingUi=null;loadingUi=false;render();
                });
            }
        });
        setContentView(screen); immersive();
        UiUpdater.Bundle cached=UiUpdater.cached(prefs);
        if(cached!=null){pendingUi=cached;loadingUi=true;screen.loadDataWithBaseURL(null,cached.html,"text/html","UTF-8",null);}
        else screen.loadUrl("file:///android_asset/display.html");
        ota.scheduleWithFixedDelay(this::checkUpdates,1,60,TimeUnit.SECONDS);
        new Thread(this::serve,"lan-http").start();
        cloud.scheduleWithFixedDelay(this::pollCloud,0,3,TimeUnit.SECONDS);
    }
    void checkUpdates(){
        if(!running)return;
        try{
            UiUpdater.Bundle b=UiUpdater.download();
            if(!running)return;
            latestApk=b.apkVersion;apkUrl=b.apkUrl;
            ui.post(()->{
                if(!running)return;
                if(b.apkVersion>UiUpdater.NATIVE_VERSION&&!notifiedApk){
                    notifiedApk=true;Toast.makeText(this,"Có bản APK mới • nhấn OK để xem",Toast.LENGTH_LONG).show();
                }
                if(b.version>uiVersion&&!loadingUi){pendingUi=b;loadingUi=true;updateStatus="Đang áp dụng giao diện v"+b.version;screen.loadDataWithBaseURL(null,b.html,"text/html","UTF-8",null);}
                else if(!loadingUi)updateStatus="Giao diện v"+uiVersion+" • đã kiểm tra";
            });
        }catch(Exception e){updateStatus="Giữ giao diện hiện tại • thử lại sau";}
    }
    void immersive(){getWindow().getDecorView().setSystemUiVisibility(5894);}
    @Override public boolean onKeyDown(int key,KeyEvent e){
        if(key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_MENU){settings();return true;}
        return super.onKeyDown(key,e);
    }
    String localAddress(){
        try{for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces()))for(InetAddress a:Collections.list(n.getInetAddresses()))if(a instanceof Inet4Address && !a.isLoopbackAddress() && a.isSiteLocalAddress())return a.getHostAddress();}catch(Exception ignored){}
        return "Không có Wi-Fi";
    }
    void render(){ui.post(()->{if(screen!=null&&running&&!loadingUi)screen.evaluateJavascript("window.showState("+state.toString()+","+JSONObject.quote(localAddress())+","+JSONObject.quote(qrData())+","+JSONObject.quote(tvId())+","+JSONObject.quote(cloudStatus)+")",null);});}
    synchronized void update(JSONObject j){state=j;prefs.edit().putString("state",j.toString()).apply();render();}
    void settings(){
        LinearLayout p=new LinearLayout(this);p.setOrientation(1);p.setPadding(32,12,32,12);
        TextView info=new TextView(this);info.setText("ID TV: "+tvId()+"\nCloud: "+cloudStatus+"\nAPK 4.0 • Giao diện v"+uiVersion+"\n"+updateStatus+"\nQuét QR trên website đã đăng nhập để điều khiển.");p.addView(info);
        if(tvId().startsWith("TVA_")){ImageView qr=new ImageView(this);try{qr.setImageBitmap(qrBitmap(tvId()));}catch(Exception ignored){}
        LinearLayout.LayoutParams q=new LinearLayout.LayoutParams(240,240);q.gravity=Gravity.CENTER_HORIZONTAL;p.addView(qr,q);}
        TextView lanInfo=new TextView(this);lanInfo.setText("Cùng Wi-Fi: http://"+localAddress()+":8765\nMã ghép nối LAN: "+pin);p.addView(lanInfo);
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("Tia Chớp TV – Ghép nối").setView(p).setPositiveButton("Đóng",null).setNeutralButton("Kiểm tra cập nhật",(d,w)->{ota.execute(this::checkUpdates);cloud.execute(()->{lastHeartbeat=0;pollCloud();});Toast.makeText(this,"Đang kiểm tra bản cập nhật",Toast.LENGTH_SHORT).show();});
        if(latestApk>UiUpdater.NATIVE_VERSION)dialog.setNegativeButton("Tải APK mới",(d,w)->{try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(apkUrl)));}catch(Exception e){Toast.makeText(this,"Mở website điều khiển trên điện thoại để tải APK",Toast.LENGTH_LONG).show();}});
        dialog.show();
    }
    javax.crypto.SecretKey sessionKey() throws Exception {
        java.security.KeyStore ks=java.security.KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(!ks.containsAlias("tiachop-device-session")){
            javax.crypto.KeyGenerator kg=javax.crypto.KeyGenerator.getInstance("AES","AndroidKeyStore");
            kg.init(new android.security.keystore.KeyGenParameterSpec.Builder("tiachop-device-session",android.security.keystore.KeyProperties.PURPOSE_ENCRYPT|android.security.keystore.KeyProperties.PURPOSE_DECRYPT).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build());kg.generateKey();
        }
        return (javax.crypto.SecretKey)ks.getKey("tiachop-device-session",null);
    }
    void saveSession(String token,String deviceUid)throws Exception{
        javax.crypto.Cipher c=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");c.init(javax.crypto.Cipher.ENCRYPT_MODE,sessionKey());
        byte[] iv=c.getIV(), b=c.doFinal(token.getBytes(StandardCharsets.UTF_8));
        String value=android.util.Base64.encodeToString(iv,android.util.Base64.NO_WRAP)+":"+android.util.Base64.encodeToString(b,android.util.Base64.NO_WRAP);
        if(!prefs.edit().putString("autoSession",value).putString("autoUid",deviceUid).commit())throw new IOException("Không lưu được phiên thiết bị");
    }
    String restoreSession()throws Exception{
        String value=prefs.getString("autoSession","");if(value.isEmpty())return "";
        String[] pair=value.split(":",2);javax.crypto.Cipher c=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(javax.crypto.Cipher.DECRYPT_MODE,sessionKey(),new javax.crypto.spec.GCMParameterSpec(128,android.util.Base64.decode(pair[0],android.util.Base64.DEFAULT)));
        return new String(c.doFinal(android.util.Base64.decode(pair[1],android.util.Base64.DEFAULT)),StandardCharsets.UTF_8);
    }
    void authenticate()throws Exception{
        if(!idToken.isEmpty()&&System.currentTimeMillis()<expiry)return;
        if(refreshToken.isEmpty()){try{refreshToken=restoreSession();}catch(Exception e){prefs.edit().remove("autoSession").remove("autoUid").apply();}}
        JSONObject r;
        String newToken,newRefresh,newUid;
        if(refreshToken.isEmpty()){
            r=request("POST","https://identitytoolkit.googleapis.com/v1/accounts:signUp?key="+URLEncoder.encode(DEFAULT_KEY,"UTF-8"),new JSONObject().put("returnSecureToken",true).toString(),"application/json");
            newToken=r.getString("idToken");newRefresh=r.getString("refreshToken");newUid=r.getString("localId");
        }else{
            r=request("POST","https://securetoken.googleapis.com/v1/token?key="+URLEncoder.encode(DEFAULT_KEY,"UTF-8"),"grant_type=refresh_token&refresh_token="+URLEncoder.encode(refreshToken,"UTF-8"),"application/x-www-form-urlencoded");
            newToken=r.getString("id_token");newRefresh=r.getString("refresh_token");newUid=r.getString("user_id");
        }
        if(!newUid.matches("[A-Za-z0-9_-]{10,36}"))throw new IOException("ID thiết bị không hợp lệ");
        refreshToken=newRefresh;saveSession(newRefresh,newUid);uid=newUid;idToken=newToken;expiry=System.currentTimeMillis()+3500000;render();
    }
    JSONObject request(String method,String url,String body,String type)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setConnectTimeout(8000);c.setReadTimeout(8000);c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false);
        try{if(body!=null){c.setDoOutput(true);c.setRequestProperty("Content-Type",type);try(OutputStream o=c.getOutputStream()){o.write(body.getBytes(StandardCharsets.UTF_8));}}
        if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode());try(InputStream in=c.getInputStream()){String str=new String(readLimited(in,4*1024*1024),StandardCharsets.UTF_8);return str.equals("null")?null:new JSONObject(str);}}finally{c.disconnect();}
    }
    void pollCloud(){
        if(!running)return;
        try{
            authenticate();
            String root=DEFAULT_DB+"/pairedDevices/"+uid;
            String auth="?auth="+URLEncoder.encode(idToken,"UTF-8");
            if(System.currentTimeMillis()-lastHeartbeat>10000){
                JSONObject heartbeat=new JSONObject().put("at",new JSONObject().put(".sv","timestamp")).put("version","4.0");
                request("PUT",root+"/presence.json"+auth,heartbeat.toString(),"application/json");lastHeartbeat=System.currentTimeMillis();
            }
            JSONObject j=request("GET",root+".json"+auth,null,null);
            if(j!=null){j.remove("presence");if(j.has("mode")&&!j.toString().equals(lastCloud)){lastCloud=j.toString();update(j);}}
            setCloudStatus("Đã kết nối • Quét QR để điều khiển");
        }catch(Exception e){if(e.getMessage()!=null&&e.getMessage().contains("HTTP 401")){expiry=0;}
          setCloudStatus("Đang thử lại • "+(e.getMessage()!=null&&e.getMessage().matches("HTTP [0-9]+")?e.getMessage():"Kiểm tra Internet"));}
    }
    void serve(){
        try{server=new ServerSocket(8765);while(running){Socket s=server.accept();workers.execute(()->handle(s));}}catch(Exception ignored){}
    }
    static byte[] readLimited(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("too large");out.write(b,0,n);}return out.toByteArray();}
    String line(InputStream in)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();int c;while((c=in.read())!=-1&&c!=10){if(c!=13)b.write(c);if(b.size()>8192)throw new IOException("header");}return b.toString("UTF-8");}
    void handle(Socket s){
        try(Socket socket=s){socket.setSoTimeout(10000);InputStream in=socket.getInputStream();OutputStream out=socket.getOutputStream();String first=line(in);String[] parts=first.split(" ");if(parts.length<2)return;Map<String,String> headers=new HashMap<>();String l;int count=0;while(!(l=line(in)).isEmpty()){if(++count>50)return;int split=l.indexOf(':');if(split>0)headers.put(l.substring(0,split).toLowerCase(Locale.ROOT),l.substring(split+1).trim());}
        String path=parts[1];String method=parts[0];
        if(method.equals("GET")&&path.equals("/")){try(InputStream asset=getAssets().open("controller.html")){reply(out,200,"text/html; charset=utf-8",readLimited(asset,1024*1024));}return;}
        if(!pin.equals(headers.get("x-tv-pin"))){reply(out,403,"text/plain","Mã ghép nối không đúng".getBytes(StandardCharsets.UTF_8));return;}
        if(method.equals("GET")&&path.equals("/state")){reply(out,200,"application/json",state.toString().getBytes(StandardCharsets.UTF_8));return;}
        if(method.equals("POST")&&path.equals("/state")){
            int len=Integer.parseInt(headers.getOrDefault("content-length","0"));if(len<1||len>3500000){reply(out,413,"text/plain",new byte[0]);return;}
            byte[] b=new byte[len];int pos=0,n;while(pos<len&&(n=in.read(b,pos,len-pos))>0)pos+=n;if(pos!=len)return;
            JSONObject j=new JSONObject(new String(b,StandardCharsets.UTF_8));update(j);reply(out,200,"application/json","{\"ok\":true}".getBytes(StandardCharsets.UTF_8));return;
        }
        reply(out,404,"text/plain",new byte[0]);}catch(Exception ignored){}
    }
    void reply(OutputStream out,int code,String mime,byte[] b)throws IOException{String header="HTTP/1.1 "+code+" "+(code==200?"OK":"Error")+"\r\nContent-Type: "+mime+"\r\nContent-Length: "+b.length+"\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\r\n";out.write(header.getBytes(StandardCharsets.US_ASCII));out.write(b);out.flush();}
    @Override protected void onDestroy(){running=false;try{if(server!=null)server.close();}catch(Exception ignored){}workers.shutdownNow();cloud.shutdownNow();ota.shutdownNow();super.onDestroy();}
}
